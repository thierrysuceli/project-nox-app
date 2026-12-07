package eu.kanade.translation.detection

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Base64
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.ServerPatch
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.sourceRegion
import java.io.ByteArrayOutputStream

/**
 * Fork: turns the text-free page pieces sent by the PC OCR server into per-block cleanup patches.
 *
 * The server erases only the lettering, inside the real balloon outline, so the balloon border and
 * the art around it stay intact (the phone's rounded-rectangle cleanup used to cut through them).
 * Pieces are drawn on a transparent canvas, so whatever is between them shows the original page.
 */
object ServerPatchComposer {

    /** Minimum share of each original text line that the server must have erased to trust its patch. */
    private const val MIN_COVERAGE = 0.6f

    /** Rows past its own text that a block crossing the page edge may still erase. */
    private const val EDGE_MARGIN = 16f

    /**
     * [clipTop]/[clipBottom]: rows of the page itself. A live page is OCR'd stitched to its neighbours, so a
     * patch can reach into the next page; drawn there it showed up as a white smear or a stray piece.
     */
    fun apply(page: PageTranslation, clipTop: Int = 0, clipBottom: Int = page.imgHeight.toInt()): Int {
        val patches = page.serverPatches
        if (patches.isEmpty()) return 0
        page.serverPatches = emptyList() // only needed until the final blocks exist; keep saved files small
        val decoded = HashMap<Int, Bitmap?>()
        var updated = 0
        try {
            for (block in page.blocks) {
                if ((block.translation.isBlank() && !block.eraseOnly) || block.captionOnly) continue
                if (!block.aotPatchBase64.isNullOrBlank()) continue
                val sources = block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }
                val hits = patches.indices.filter { i -> sources.any { overlapArea(patches[i], it) > 0f } }
                if (hits.isEmpty()) continue
                // Outside balloons the server erases letter by letter (many small pieces with gaps between
                // them), so measure each line against the box around the pieces that touch it.
                val covered = sources.all { src ->
                    val mine = hits.filter { overlapArea(patches[it], src) > 0f }
                    if (mine.isEmpty()) return@all false
                    val around = ServerPatch(
                        x = mine.minOf { patches[it].x },
                        y = mine.minOf { patches[it].y },
                        width = mine.maxOf { patches[it].x + patches[it].width } - mine.minOf { patches[it].x },
                        height = mine.maxOf { patches[it].y + patches[it].height } - mine.minOf { patches[it].y },
                        png = "",
                    )
                    overlapArea(around, src) / (src.width * src.height).coerceAtLeast(1f) >= MIN_COVERAGE
                }
                if (!covered) continue

                // A neighbour's text is erased only inside this page. This page's own text may cross the edge
                // (webtoon balloon cut between two images): it is erased down to its own end, not further.
                val extent = sources + listOfNotNull(block.layoutRegion)
                val lo = if (block.eraseOnly) clipTop else minOf(clipTop, (extent.minOf { it.y } - EDGE_MARGIN).toInt())
                val hi = if (block.eraseOnly) clipBottom else maxOf(clipBottom, (extent.maxOf { it.y + it.height } + EDGE_MARGIN).toInt())
                val left = hits.minOf { patches[it].x }
                val top = maxOf(hits.minOf { patches[it].y }, lo)
                val right = hits.maxOf { patches[it].x + patches[it].width }
                val bottom = minOf(hits.maxOf { patches[it].y + patches[it].height }, hi)
                val w = right - left
                val h = bottom - top
                if (w <= 0 || h <= 0) continue

                val canvasBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(canvasBitmap)
                    var drawn = 0
                    for (i in hits) {
                        val piece = decoded.getOrPut(i) { decode(patches[i].png) } ?: continue
                        canvas.drawBitmap(piece, (patches[i].x - left).toFloat(), (patches[i].y - top).toFloat(), null)
                        drawn++
                    }
                    if (drawn == 0) continue
                    keepTextReadable(block, canvasBitmap)
                    val out = ByteArrayOutputStream(16 * 1024)
                    canvasBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                    block.aotPatchBase64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                    block.aotPatchRegion = TranslationRegion(left.toFloat(), top.toFloat(), w.toFloat(), h.toFloat())
                    // "Label" (sign lettering) is never erased by the app; the server already erased it cleanly.
                    if (block.regionType == TranslationBlock.REGION_TYPE_LABEL) {
                        block.regionType = TranslationBlock.REGION_TYPE_CAPTION
                    }
                    updated++
                } finally {
                    canvasBitmap.recycle()
                }
            }
        } finally {
            decoded.values.forEach { it?.recycle() }
        }
        return updated
    }

    /**
     * The translation is drawn over this patch: if its colour barely contrasts with the cleaned background
     * (dark text on a black label the server filled black, light text on white), use black or white instead.
     */
    private fun keepTextReadable(block: TranslationBlock, patch: Bitmap) {
        if (block.outlineColor?.let { eu.kanade.translation.presentation.usefulOutline(block, it) } == true) return // the outline already gives contrast
        val step = maxOf(1, minOf(patch.width, patch.height) / 24)
        var sum = 0.0
        var n = 0
        var y = 0
        while (y < patch.height) {
            var x = 0
            while (x < patch.width) {
                val c = patch.getPixel(x, y)
                if ((c ushr 24) > 200) {
                    sum += luma(c)
                    n++
                }
                x += step
            }
            y += step
        }
        if (n < 16) return
        val background = sum / n
        val text = block.foregroundColor?.let { luma(it) } ?: 0.0
        if (kotlin.math.abs(background - text) >= 90.0) return
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()
        block.foregroundColor = if (background < 128.0) white else black
        block.backgroundColor = if (background < 128.0) black else white
    }

    private fun luma(c: Int): Double =
        0.299 * ((c shr 16) and 0xFF) + 0.587 * ((c shr 8) and 0xFF) + 0.114 * (c and 0xFF)

    private fun decode(png: String): Bitmap? = runCatching {
        val bytes = Base64.decode(png, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()

    private fun overlapArea(p: ServerPatch, r: TranslationRegion): Float {
        val w = minOf(p.x + p.width.toFloat(), r.x + r.width) - maxOf(p.x.toFloat(), r.x)
        val h = minOf(p.y + p.height.toFloat(), r.y + r.height) - maxOf(p.y.toFloat(), r.y)
        return if (w > 0f && h > 0f) w * h else 0f
    }
}
