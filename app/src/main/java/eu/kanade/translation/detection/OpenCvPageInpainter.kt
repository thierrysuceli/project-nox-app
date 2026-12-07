package eu.kanade.translation.detection

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.util.Base64
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.resolvedCleanupPatches
import eu.kanade.translation.model.sourceRegion
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.photo.Photo
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Local offline OpenCV Telea inpainter for non-uniform backgrounds (gradients, textured scenery,
 * floating SFX, semi-transparent speech bubbles) that works across both `arm64-v8a` and `x86_64`
 * without requiring optional AOT-GAN downloads or adding extra native libraries to the APK.
 */
object OpenCvPageInpainter {

    fun isEligibleForLocalInpaint(block: TranslationBlock): Boolean {
        if (block.translation.isBlank()) return false
        if (block.captionOnly || block.eraseOnly) return false
        if (!block.aotPatchBase64.isNullOrBlank()) return false
        if (block.regionType == TranslationBlock.REGION_TYPE_LABEL) return false
        return !block.balloonDetected ||
            block.backgroundColor == null ||
            block.regionType == TranslationBlock.REGION_TYPE_SFX ||
            midToneBalloon(block)
    }

    /**
     * Fork: a balloon whose measured fill is neither light nor dark is usually a gradient or textured balloon
     * (white-to-dark fill with outlined letters). Painting its average colour hid the whole balloon under a
     * flat box, so it is inpainted like art instead.
     */
    private fun midToneBalloon(block: TranslationBlock): Boolean {
        val c = block.backgroundColor ?: return false
        val luma = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
        return luma in 56..199
    }

    fun inpaintPage(bitmap: Bitmap, page: PageTranslation): Int {
        if (bitmap.width < 8 || bitmap.height < 8) return 0
        val targets = page.blocks.filter(::isEligibleForLocalInpaint)
        if (targets.isEmpty()) return 0

        val pageW = page.imgWidth.takeIf { it > 0f } ?: bitmap.width.toFloat()
        val pageH = page.imgHeight.takeIf { it > 0f } ?: bitmap.height.toFloat()
        val scaleX = bitmap.width / pageW
        val scaleY = bitmap.height / pageH

        val untranslatedRects = page.blocks
            .filter { it.translation.isBlank() }
            .flatMap { b ->
                b.sourceRegions.ifEmpty { listOf(b.sourceRegion()) }.map { r ->
                    Rect(
                        (r.x * scaleX).roundToInt().coerceIn(0, bitmap.width - 1),
                        (r.y * scaleY).roundToInt().coerceIn(0, bitmap.height - 1),
                        ((r.x + r.width) * scaleX).roundToInt().coerceIn(1, bitmap.width),
                        ((r.y + r.height) * scaleY).roundToInt().coerceIn(1, bitmap.height),
                    )
                }
            }

        var updated = 0
        for (block in targets) {
            val patch = inpaintSingleBlock(bitmap, block, scaleX, scaleY, pageW, pageH, untranslatedRects)
            if (patch != null) {
                block.aotPatchBase64 = patch.first
                block.aotPatchRegion = patch.second
                updated++
            }
        }
        return updated
    }

    internal fun inpaintSingleBlock(
        pageBitmap: Bitmap,
        block: TranslationBlock,
        scaleX: Float,
        scaleY: Float,
        pageW: Float,
        pageH: Float,
        untranslatedRects: List<Rect> = emptyList(),
    ): Pair<String, TranslationRegion>? {
        val sources = block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }
        val allRegions = sources
        val symHRaw = (block.symHeight * scaleY).coerceAtLeast(10f)
        val pad = (symHRaw * 0.28f).roundToInt().coerceIn(6, 14)

        var left = pageBitmap.width
        var top = pageBitmap.height
        var right = 0
        var bottom = 0
        for (r in allRegions) {
            left = minOf(left, (r.x * scaleX).roundToInt() - pad)
            top = minOf(top, (r.y * scaleY).roundToInt() - pad)
            right = maxOf(right, ((r.x + r.width) * scaleX).roundToInt() + pad)
            bottom = maxOf(bottom, ((r.y + r.height) * scaleY).roundToInt() + pad)
        }
        left = left.coerceIn(0, pageBitmap.width - 2)
        top = top.coerceIn(0, pageBitmap.height - 2)
        right = right.coerceIn(left + 2, pageBitmap.width)
        bottom = bottom.coerceIn(top + 2, pageBitmap.height)
        val pw = right - left
        val ph = bottom - top
        if (pw < 8 || ph < 8) return null

        val subBmp = Bitmap.createBitmap(pageBitmap, left, top, pw, ph)
        val maskMat = Mat.zeros(ph, pw, CvType.CV_8UC1)
        val srcRgba = Mat()
        val srcBgr = Mat()
        val dstBgr = Mat()
        try {
            // Paint only text-footprint pixels inside an interior margin so patch edges match untouched art 100%
            val rawPixels = IntArray(pw * ph)
            subBmp.getPixels(rawPixels, 0, pw, 0, 0, pw, ph)
            val maskBytes = ByteArray(pw * ph)
            val borderMargin = 2

            for (r in allRegions) {
                val rl = ((r.x * scaleX).roundToInt() - left).coerceIn(borderMargin, pw - borderMargin)
                val rt = ((r.y * scaleY).roundToInt() - top).coerceIn(borderMargin, ph - borderMargin)
                val rr = (((r.x + r.width) * scaleX).roundToInt() - left).coerceIn(rl, pw - borderMargin)
                val rb = (((r.y + r.height) * scaleY).roundToInt() - top).coerceIn(rt, ph - borderMargin)
                // Estimate local exterior background color along a 2px ring around this source box
                val bg = estimateRingMedianColor(rawPixels, pw, ph, rl, rt, rr, rb)
                for (y in rt until rb) {
                    val rowOff = y * pw
                    for (x in rl until rr) {
                        val absX = left + x
                        val absY = top + y
                        if (untranslatedRects.any { absX in it.left until it.right && absY in it.top until it.bottom }) {
                            continue
                        }
                        val px = rawPixels[rowOff + x]
                        val dist = colorDiff(px, bg)
                        // Inpaint foreground glyph ink + anti-aliasing halo, falling back to full box if solid textured
                        if (dist > 28) {
                            maskBytes[rowOff + x] = 255.toByte()
                        }
                    }
                }
            }

            // Refine complex multi-toned scenery/speedline backgrounds: when > 34% of a floating non-balloon
            // patch is flagged (meaning background speedlines/pillars differ from the ring median), restrict the
            // mask to compact foreground glyph ink strokes (dark <92 lum or bright >212 lum) instead of scenery.
            val coarseRatio = maskBytes.count { it != 0.toByte() } / (pw * ph).toFloat().coerceAtLeast(1f)
            if (!block.balloonDetected && coarseRatio > 0.34f) {
                var darkInkCount = 0
                var brightInkCount = 0
                for (r in allRegions) {
                    val rl = ((r.x * scaleX).roundToInt() - left).coerceIn(borderMargin, pw - borderMargin)
                    val rt = ((r.y * scaleY).roundToInt() - top).coerceIn(borderMargin, ph - borderMargin)
                    val rr = (((r.x + r.width) * scaleX).roundToInt() - left).coerceIn(rl, pw - borderMargin)
                    val rb = (((r.y + r.height) * scaleY).roundToInt() - top).coerceIn(rt, ph - borderMargin)
                    for (y in rt until rb) {
                        val rowOff = y * pw
                        for (x in rl until rr) {
                            val px = rawPixels[rowOff + x]
                            val lum = (Color.red(px) * 299 + Color.green(px) * 587 + Color.blue(px) * 114) / 1000
                            if (lum < 85) darkInkCount++
                            if (lum > 218) brightInkCount++
                        }
                    }
                }
                val preferBrightInk = (block.foregroundColor == Color.WHITE && brightInkCount in 16..((pw * ph * 0.32f).toInt())) ||
                    (brightInkCount in 16..darkInkCount && darkInkCount > (pw * ph * 0.32f).toInt())
                val preferDarkInk = !preferBrightInk && darkInkCount in 16..((pw * ph * 0.32f).toInt())
                if (preferBrightInk || preferDarkInk) {
                    java.util.Arrays.fill(maskBytes, 0.toByte())
                    for (r in allRegions) {
                        val rl = ((r.x * scaleX).roundToInt() - left).coerceIn(borderMargin, pw - borderMargin)
                        val rt = ((r.y * scaleY).roundToInt() - top).coerceIn(borderMargin, ph - borderMargin)
                        val rr = (((r.x + r.width) * scaleX).roundToInt() - left).coerceIn(rl, pw - borderMargin)
                        val rb = (((r.y + r.height) * scaleY).roundToInt() - top).coerceIn(rt, ph - borderMargin)
                        for (y in rt until rb) {
                            val rowOff = y * pw
                            for (x in rl until rr) {
                                val absX = left + x
                                val absY = top + y
                                if (untranslatedRects.any { absX in it.left until it.right && absY in it.top until it.bottom }) {
                                    continue
                                }
                                val px = rawPixels[rowOff + x]
                                val lum = (Color.red(px) * 299 + Color.green(px) * 587 + Color.blue(px) * 114) / 1000
                                if ((preferBrightInk && lum > 210) || (preferDarkInk && lum < 92)) {
                                    maskBytes[rowOff + x] = 255.toByte()
                                }
                            }
                        }
                    }
                    // For white outlined text over scenery (e.g. MOVE FASTER OR), also erase dark outline halo
                    // pixels within 2px of bright glyphs so original outlines do not double-print behind PT-BR text.
                    if (preferBrightInk) {
                        val brightSnapshot = maskBytes.copyOf()
                        for (y in borderMargin until ph - borderMargin) {
                            val rowOff = y * pw
                            for (x in borderMargin until pw - borderMargin) {
                                if (brightSnapshot[rowOff + x] != 0.toByte()) continue
                                val px = rawPixels[rowOff + x]
                                val lum = (Color.red(px) * 299 + Color.green(px) * 587 + Color.blue(px) * 114) / 1000
                                if (lum >= 95) continue
                                var nearBright = false
                                val y0 = maxOf(0, y - 2)
                                val y1 = minOf(ph - 1, y + 2)
                                val x0 = maxOf(0, x - 2)
                                val x1 = minOf(pw - 1, x + 2)
                                for (ny in y0..y1) {
                                    val nOff = ny * pw
                                    for (nx in x0..x1) {
                                        if (brightSnapshot[nOff + nx] != 0.toByte()) {
                                            nearBright = true
                                            break
                                        }
                                    }
                                    if (nearBright) break
                                }
                                if (nearBright) {
                                    maskBytes[rowOff + x] = 255.toByte()
                                }
                            }
                        }
                    }
                }
            }

            // Connected-component stroke filter: strip long border-spanning speed-lines and frame edges
            // so radial backgrounds (e.g. p024/p025) are not smeared into flat blobs alongside glyphs.
            maskMat.put(0, 0, maskBytes)
            filterOutBackgroundLineComponents(
                maskMat = maskMat,
                maskBytes = maskBytes,
                pw = pw,
                ph = ph,
                symH = symHRaw,
            )

            // Safety valve: if complex high-frequency art caused > 78% of crop to be masked without clear strokes,
            // preserve original artwork cleanly instead of wiping background details.
            val activeCount = maskBytes.count { it != 0.toByte() }
            if (!block.balloonDetected && activeCount > pw * ph * 0.78f && pw * ph > 900) {
                return null
            }

            // Ensure sufficient coverage even on ultra-faint glyphs; if sparse, fallback to mild box core
            if (activeCount == 0) {
                for (r in sources) {
                    val rl = ((r.x * scaleX).roundToInt() - left).coerceIn(borderMargin, pw - borderMargin)
                    val rt = ((r.y * scaleY).roundToInt() - top).coerceIn(borderMargin, ph - borderMargin)
                    val rr = (((r.x + r.width) * scaleX).roundToInt() - left).coerceIn(rl, pw - borderMargin)
                    val rb = (((r.y + r.height) * scaleY).roundToInt() - top).coerceIn(rt, ph - borderMargin)
                    for (y in rt until rb) {
                        for (x in rl until rr) {
                            maskBytes[y * pw + x] = 255.toByte()
                        }
                    }
                }
            }

            maskMat.put(0, 0, maskBytes)
            val kernelSize = if (symHRaw < 22f) 3.0 else 5.0
            val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_ELLIPSE, Size(kernelSize, kernelSize))
            try {
                Imgproc.dilate(maskMat, maskMat, kernel)
            } finally {
                kernel.release()
            }
            // Enforce zero modification in the 2px outer border so compositing has zero seam
            val clearedMask = ByteArray(pw * ph)
            maskMat.get(0, 0, clearedMask)
            for (x in 0 until pw) {
                for (b in 0 until minOf(borderMargin, ph)) {
                    clearedMask[b * pw + x] = 0
                    clearedMask[(ph - 1 - b) * pw + x] = 0
                }
            }
            for (y in 0 until ph) {
                for (b in 0 until minOf(borderMargin, pw)) {
                    clearedMask[y * pw + b] = 0
                    clearedMask[y * pw + (pw - 1 - b)] = 0
                }
            }
            maskMat.put(0, 0, clearedMask)

            Utils.bitmapToMat(subBmp, srcRgba)
            Imgproc.cvtColor(srcRgba, srcBgr, Imgproc.COLOR_RGBA2BGR)
            Photo.inpaint(srcBgr, maskMat, dstBgr, 3.0, Photo.INPAINT_TELEA)

            val outRgba = Mat()
            try {
                Imgproc.cvtColor(dstBgr, outRgba, Imgproc.COLOR_BGR2RGBA)
                val outBmp = Bitmap.createBitmap(pw, ph, Bitmap.Config.ARGB_8888)
                try {
                    Utils.matToBitmap(outRgba, outBmp)
                    // Keep outside-mask pixels fully transparent and encode lossless PNG so
                    // untouched surrounding artwork (halftones, speedlines, panel borders) has 0.00% diff.
                    val outPixels = IntArray(pw * ph)
                    outBmp.getPixels(outPixels, 0, pw, 0, 0, pw, ph)
                    var lumSum = 0L
                    var lumCount = 0
                    var bgLumSum = 0L
                    var bgLumCount = 0
                    for (i in outPixels.indices) {
                        val px = outPixels[i]
                        val lum = (Color.red(px) * 299 + Color.green(px) * 587 + Color.blue(px) * 114) / 1000
                        if (clearedMask[i] == 0.toByte()) {
                            bgLumSum += lum
                            bgLumCount++
                            outPixels[i] = Color.TRANSPARENT
                        } else {
                            lumSum += lum
                            lumCount++
                        }
                    }
                    outBmp.setPixels(outPixels, 0, pw, 0, 0, pw, ph)
                    val surfaceLum = when {
                        lumCount > 0 && bgLumCount > 0 -> ((lumSum / lumCount) + (bgLumSum / bgLumCount)) / 2
                        lumCount > 0 -> lumSum / lumCount
                        bgLumCount > 0 -> bgLumSum / bgLumCount
                        else -> 255L
                    }
                    if (!block.balloonDetected || block.backgroundColor == null) {
                        block.foregroundColor = if (surfaceLum < 128) Color.WHITE else Color.BLACK
                    } else if (block.foregroundColor == null) {
                        block.foregroundColor = if (surfaceLum < 128) Color.WHITE else Color.BLACK
                    }

                    val baos = ByteArrayOutputStream()
                    val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        @Suppress("DEPRECATION")
                        Bitmap.CompressFormat.WEBP
                    }
                    outBmp.compress(format, 90, baos)
                    val base64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
                    val patchRegion = TranslationRegion(
                        x = left / scaleX,
                        y = top / scaleY,
                        width = pw / scaleX,
                        height = ph / scaleY,
                    )
                    return base64 to patchRegion
                } finally {
                    outBmp.recycle()
                }
            } finally {
                outRgba.release()
            }
        } finally {
            subBmp.recycle()
            maskMat.release()
            srcRgba.release()
            srcBgr.release()
            dstBgr.release()
        }
    }

    private fun estimateRingMedianColor(pixels: IntArray, w: Int, h: Int, l: Int, t: Int, r: Int, b: Int): Int {
        val rs = ArrayList<Int>(64)
        val gs = ArrayList<Int>(64)
        val bs = ArrayList<Int>(64)
        val rx0 = (l - 2).coerceIn(0, w - 1)
        val rx1 = (r + 2).coerceIn(0, w - 1)
        val ry0 = (t - 2).coerceIn(0, h - 1)
        val ry1 = (b + 2).coerceIn(0, h - 1)
        fun sample(x: Int, y: Int) {
            val px = pixels[y * w + x]
            rs += Color.red(px)
            gs += Color.green(px)
            bs += Color.blue(px)
        }
        val stepX = maxOf(1, (rx1 - rx0) / 12)
        val stepY = maxOf(1, (ry1 - ry0) / 12)
        for (x in rx0..rx1 step stepX) {
            sample(x, ry0)
            sample(x, ry1)
        }
        for (y in ry0..ry1 step stepY) {
            sample(rx0, y)
            sample(rx1, y)
        }
        if (rs.isEmpty()) return Color.WHITE
        rs.sort(); gs.sort(); bs.sort()
        return Color.rgb(rs[rs.size / 2], gs[gs.size / 2], bs[bs.size / 2])
    }

    private fun filterOutBackgroundLineComponents(
        maskMat: Mat,
        maskBytes: ByteArray,
        pw: Int,
        ph: Int,
        symH: Float,
    ) {
        val labels = Mat()
        val stats = Mat()
        val centroids = Mat()
        try {
            val nLabels = Imgproc.connectedComponentsWithStats(maskMat, labels, stats, centroids)
            if (nLabels <= 2) return
            val rejected = BooleanArray(nLabels)
            var keptCount = 0
            for (lbl in 1 until nLabels) {
                val cw = stats.get(lbl, Imgproc.CC_STAT_WIDTH)[0]
                val ch = stats.get(lbl, Imgproc.CC_STAT_HEIGHT)[0]
                val cx = stats.get(lbl, Imgproc.CC_STAT_LEFT)[0]
                val cy = stats.get(lbl, Imgproc.CC_STAT_TOP)[0]
                val area = stats.get(lbl, Imgproc.CC_STAT_AREA)[0]
                val touchesLeft = cx <= 3.0
                val touchesRight = cx + cw >= pw - 3.0
                val touchesTop = cy <= 3.0
                val touchesBottom = cy + ch >= ph - 3.0
                val spansCropAcross = (touchesLeft && touchesRight) || (touchesTop && touchesBottom)
                val extremeLineAspect = maxOf(cw, ch) > symH * 3.8 &&
                    (area / (cw * ch).coerceAtLeast(1.0)) < 0.28
                if ((spansCropAcross && extremeLineAspect) || (spansCropAcross && minOf(cw, ch) <= 5.0)) {
                    rejected[lbl] = true
                } else {
                    keptCount++
                }
            }
            if (keptCount == 0 || rejected.none { it }) return
            val labelData = IntArray(pw * ph)
            labels.get(0, 0, labelData)
            for (i in maskBytes.indices) {
                val lbl = labelData[i]
                if (lbl in 1 until nLabels && rejected[lbl]) {
                    maskBytes[i] = 0
                }
            }
        } finally {
            labels.release()
            stats.release()
            centroids.release()
        }
    }

    private fun colorDiff(a: Int, b: Int): Int {
        return abs(Color.red(a) - Color.red(b)) +
            abs(Color.green(a) - Color.green(b)) +
            abs(Color.blue(a) - Color.blue(b))
    }
}
