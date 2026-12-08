package eu.kanade.translation.presentation

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * Pure contour-guided line wrapper and font-size solver that fits translated text inside
 * speech balloons (ovals, vertical tall bubbles, tailed/connected/asymmetric clouds) without
 * horizontal scaling distortion or ink-border overflow across the entire line vertical band.
 */
object BalloonTextShaper {

    data class SliceSpan(
        val leftFraction: Float,
        val rightFraction: Float,
    ) {
        val widthFraction: Float get() = (rightFraction - leftFraction).coerceIn(0.08f, 1f)
        val centerFraction: Float get() = ((leftFraction + rightFraction) * 0.5f).coerceIn(0.05f, 0.95f)
    }

    data class ShapedResult(
        val lines: List<String>,
        val fontSizePx: Float,
        val lineHeightPx: Float,
        val fitsInside: Boolean,
        val maxLineWidthUsedPx: Float,
        val overflowRequiresInspector: Boolean = false,
        val yOffsetPx: Float = 0f,
    )

    /**
     * Fork: largest rectangle that stays inside the contour slices, as fractions of the box
     * (left, right, top, bottom). Used when the line-by-line fit fails, so the plain-box fallback
     * still respects the balloon wall instead of using the whole bounding box.
     */
    fun inscribedRect(leftFractions: List<Float>, rightFractions: List<Float>): FloatArray? {
        val n = leftFractions.size
        if (n < 3 || n != rightFractions.size) return null
        var bestArea = 0f
        var best: FloatArray? = null
        for (top in 0 until n) {
            var left = 0f
            var right = 1f
            for (bottom in top until n) {
                left = maxOf(left, leftFractions[bottom])
                right = minOf(right, rightFractions[bottom])
                val width = right - left
                if (width <= 0f) break
                val area = width * (bottom - top + 1) / n
                if (area > bestArea) {
                    bestArea = area
                    best = floatArrayOf(left, right, top.toFloat() / n, (bottom + 1).toFloat() / n)
                }
            }
        }
        return best
    }

    fun interpolateSlice(
        contourLeftFractions: List<Float>,
        contourRightFractions: List<Float>,
        yFraction: Float,
    ): SliceSpan {
        if (contourLeftFractions.isEmpty() || contourRightFractions.isEmpty() ||
            contourLeftFractions.size != contourRightFractions.size
        ) {
            return SliceSpan(0f, 1f)
        }
        val n = contourLeftFractions.size
        if (n == 1) {
            val l = contourLeftFractions[0].coerceIn(0f, 0.90f)
            val r = contourRightFractions[0].coerceIn((l + 0.08f).coerceAtMost(1f), 1f)
            return SliceSpan(l, r)
        }
        // EXP "slice": slices are sampled at their centres ((i + 0.5) / n), so read them back the same way
        val pos = if (CronosExp.on("slice")) {
            (yFraction.coerceIn(0f, 1f) * n - 0.5f).coerceIn(0f, (n - 1).toFloat())
        } else {
            yFraction.coerceIn(0f, 1f) * (n - 1)
        }
        val lo = floor(pos).toInt().coerceIn(0, n - 1)
        val hi = (lo + 1).toInt().coerceIn(0, n - 1)
        val t = pos - lo
        val left = (contourLeftFractions[lo] * (1f - t) + contourLeftFractions[hi] * t).coerceIn(0f, 0.88f)
        val right = (contourRightFractions[lo] * (1f - t) + contourRightFractions[hi] * t)
            .coerceIn((left + 0.08f).coerceAtMost(1f), 1f)
        return SliceSpan(left, right)
    }

    /**
     * Computes the conservative intersected span covering `[yTopFrac, yBotFrac]` so ascenders,
     * uppercase Portuguese diacritics (`Á/Ã/Ç`), descenders (`g/p/q/y`), and strokes never touch borders.
     */
    fun bandSpan(
        contourLeftFractions: List<Float>,
        contourRightFractions: List<Float>,
        yTopFrac: Float,
        yBotFrac: Float,
    ): SliceSpan {
        val midFrac = (yTopFrac + yBotFrac) * 0.5f
        val sTop = interpolateSlice(contourLeftFractions, contourRightFractions, yTopFrac)
        val sMid = interpolateSlice(contourLeftFractions, contourRightFractions, midFrac)
        val sBot = interpolateSlice(contourLeftFractions, contourRightFractions, yBotFrac)
        val left = maxOf(sTop.leftFraction, sMid.leftFraction, sBot.leftFraction)
        val right = minOf(sTop.rightFraction, sMid.rightFraction, sBot.rightFraction)
        return if (right - left >= 0.08f) {
            SliceSpan(left, right)
        } else {
            sMid
        }
    }

    /**
     * Computes the area-weighted vertical center inside the balloon contour so text sits naturally
     * in the widest visual chamber instead of shifting toward narrow tails or pointed apexes.
     */
    fun computeVisualCenterYFraction(
        contourLeftFractions: List<Float>,
        contourRightFractions: List<Float>,
    ): Float {
        if (contourLeftFractions.size < 3 || contourLeftFractions.size != contourRightFractions.size) {
            return 0.5f
        }
        val n = contourLeftFractions.size
        var weightedY = 0f
        var weightSum = 0f
        for (i in 0 until n) {
            val l = contourLeftFractions[i].coerceIn(0f, 0.90f)
            val r = contourRightFractions[i].coerceIn(l, 1f)
            val w = (r - l).coerceAtLeast(0f)
            if (w <= 0.01f) continue
            val yFrac = i.toFloat() / (n - 1).coerceAtLeast(1)
            // Weight more strongly by squared span width so wide interior chambers anchor the text.
            val weight = w * w
            weightedY += yFrac * weight
            weightSum += weight
        }
        if (weightSum <= 0.0001f) return 0.5f
        return (weightedY / weightSum).coerceIn(0.28f, 0.72f)
    }

    /**
     * Finds the largest font size inside [minFontSizePx, maxFontSizePx] whose wrapped lines fit
     * inside each vertical band's chord width and total [boxHeightPx] without horizontal flattening.
     */
    fun solve(
        text: String,
        boxWidthPx: Float,
        boxHeightPx: Float,
        contourLeftFractions: List<Float>,
        contourRightFractions: List<Float>,
        minFontSizePx: Float,
        maxFontSizePx: Float,
        lineHeightMultiplier: Float = 1.14f,
        horizontalPaddingPx: Float = 4f,
        measureLineHeight: ((fontSizePx: Float, lineHeightPx: Float) -> Float)? = null,
        allowWordSplit: Boolean = true,
        // Experimental (cronos-exp): vertical centre of the ORIGINAL text as a fraction of the box height. The
        // original letterer already centred the text in the balloon's usable area; when given, it replaces the
        // contour-derived "visual centre". The contour stays the wall: every line still has to fit its band.
        anchorYFraction: Float? = null,
        measureWidth: (sample: String, fontSizePx: Float) -> Float,
    ): ShapedResult {
        val cleaned = text.replace(Regex("\\s+"), " ").trim()
        if (cleaned.isEmpty() || boxWidthPx <= 4f || boxHeightPx <= 4f) {
            val initLh = (minFontSizePx * lineHeightMultiplier.coerceAtLeast(1.12f))
                .let { candidate -> measureLineHeight?.invoke(minFontSizePx, candidate) ?: candidate }
            return ShapedResult(
                lines = listOf(cleaned),
                fontSizePx = minFontSizePx,
                lineHeightPx = initLh,
                fitsInside = true,
                maxLineWidthUsedPx = 0f,
                overflowRequiresInspector = false,
                yOffsetPx = 0f,
            )
        }

        val words = tokenizeWords(cleaned)
        val loBound = min(minFontSizePx, maxFontSizePx).coerceAtLeast(4f)
        val hiBound = max(minFontSizePx, maxFontSizePx).coerceAtLeast(loBound)

        // Stage 1: balanced editorial line height (>= 1.14x); Stage 2: slightly tighter (1.08x) without ever slicing ascenders/descenders
        val baseLeading = lineHeightMultiplier.coerceAtLeast(1.14f)
        val leadings = if (baseLeading > 1.09f) {
            listOf(baseLeading, 1.08f)
        } else {
            listOf(1.08f)
        }

        // Reserve vertical padding so ascenders and bottom descenders never extend past curved oval apexes or box edges.
        val hasContour = contourLeftFractions.size >= 3 && contourLeftFractions.size == contourRightFractions.size
        val baseVertPad = if (hasContour) {
            (boxHeightPx * 0.065f).coerceIn(3f, 15f)
        } else {
            (boxHeightPx * 0.03f).coerceIn(2f, 10f)
        }
        val descenderReserve = (loBound * 0.18f).coerceIn(1.5f, 6f)
        val vertPad = maxOf(baseVertPad, descenderReserve)
        val usableHeightPx = (boxHeightPx - 2f * vertPad).coerceAtLeast(1f)
        val visualCenterY = anchorYFraction?.takeIf { it.isFinite() }?.coerceIn(0.15f, 0.85f)
            ?: computeVisualCenterYFraction(contourLeftFractions, contourRightFractions)

        fun resolveLineHeight(fontPx: Float, leading: Float): Float {
            val nominal = fontPx * leading
            val measured = measureLineHeight?.invoke(fontPx, nominal) ?: nominal
            return max(nominal, measured)
        }

        for (leading in leadings) {
            var lo = loBound
            var hi = hiBound
            var bestLines: List<String>? = null
            var bestFontPx = loBound
            var bestLineH = resolveLineHeight(loBound, leading)
            var bestMaxLineW = 0f
            var bestYOffset = vertPad

            repeat(16) {
                val mid = (lo + hi) * 0.5f
                val lineHeight = resolveLineHeight(mid, leading)
                val maxRows = floor(usableHeightPx / lineHeight).toInt()
                val attempt = if (maxRows >= 1) {
                    tryWrapIntoSlices(
                        words = words,
                        fontSizePx = mid,
                        lineHeightPx = lineHeight,
                        maxRows = maxRows,
                        boxWidthPx = boxWidthPx,
                        boxHeightPx = boxHeightPx,
                        vertPadPx = vertPad,
                        visualCenterYFraction = visualCenterY,
                        horizontalPaddingPx = horizontalPaddingPx,
                        contourLeftFractions = contourLeftFractions,
                        contourRightFractions = contourRightFractions,
                        measureWidth = measureWidth,
                    )
                } else {
                    null
                }
                if (attempt != null) {
                    bestLines = attempt.lines
                    bestFontPx = mid
                    bestLineH = lineHeight
                    bestMaxLineW = attempt.maxWidthPx
                    bestYOffset = attempt.yOffsetPx
                    lo = mid
                } else {
                    hi = mid
                }
            }

            if (bestLines != null && bestLines.size * bestLineH <= boxHeightPx + 0.25f) {
                return ShapedResult(
                    lines = bestLines,
                    fontSizePx = bestFontPx,
                    lineHeightPx = bestLineH,
                    fitsInside = true,
                    maxLineWidthUsedPx = bestMaxLineW,
                    overflowRequiresInspector = false,
                    yOffsetPx = bestYOffset,
                )
            }
        }

        // Stage 3: safe minimum readable fallback with clean hyphenation inside tightest band chords
        // Fork: callers first try a smaller font with whole words; splitting words is the last resort.
        if (!allowWordSplit) {
            return ShapedResult(
                lines = listOf(cleaned),
                fontSizePx = loBound,
                lineHeightPx = resolveLineHeight(loBound, leadings.last()),
                fitsInside = false,
                maxLineWidthUsedPx = 0f,
                overflowRequiresInspector = true,
                yOffsetPx = vertPad,
            )
        }
        val fallbackLeading = leadings.last()
        val fallbackLineH = resolveLineHeight(loBound, fallbackLeading)
        val maxRows = floor(usableHeightPx / fallbackLineH).toInt().coerceAtLeast(1)
        val forceWrapped = forceWrapWords(
            words = words,
            fontSizePx = loBound,
            lineHeightPx = fallbackLineH,
            maxRows = maxRows,
            boxWidthPx = boxWidthPx,
            boxHeightPx = boxHeightPx,
            vertPadPx = vertPad,
            visualCenterYFraction = visualCenterY,
            horizontalPaddingPx = horizontalPaddingPx,
            contourLeftFractions = contourLeftFractions,
            contourRightFractions = contourRightFractions,
            measureWidth = measureWidth,
        )
        val fittedRows = forceWrapped.size <= maxRows && forceWrapped.size * fallbackLineH <= boxHeightPx + 0.25f
        val clippedRows = if (forceWrapped.size <= maxRows) forceWrapped else forceWrapped.take(maxRows)
        val usedH = clippedRows.size * fallbackLineH
        val maxTop = (boxHeightPx - vertPad - usedH).coerceAtLeast(0f)
        val minTop = vertPad.coerceAtMost(maxTop)
        val yOffset = (visualCenterY * boxHeightPx - usedH * 0.5f).coerceIn(minTop, maxTop)
        var maxUsed = 0f
        var allFitChords = fittedRows
        for ((idx, line) in clippedRows.withIndex()) {
            val w = measureWidth(line, loBound)
            if (w > maxUsed) maxUsed = w
            val yTopFrac = ((yOffset + idx * fallbackLineH) / boxHeightPx).coerceIn(0f, 1f)
            val yBotFrac = ((yOffset + (idx + 1) * fallbackLineH) / boxHeightPx).coerceIn(0f, 1f)
            val span = bandSpan(contourLeftFractions, contourRightFractions, yTopFrac, yBotFrac)
            val avail = (boxWidthPx * span.widthFraction - horizontalPaddingPx).coerceAtLeast(8f)
            if (w > avail + 0.5f) {
                allFitChords = false
            }
        }

        return ShapedResult(
            lines = clippedRows,
            fontSizePx = loBound,
            lineHeightPx = fallbackLineH,
            fitsInside = allFitChords,
            maxLineWidthUsedPx = maxUsed,
            overflowRequiresInspector = !allFitChords,
            yOffsetPx = yOffset,
        )
    }

    private data class WrapAttempt(
        val lines: List<String>,
        val maxWidthPx: Float,
        val yOffsetPx: Float,
    )

    private fun tryWrapIntoSlices(
        words: List<String>,
        fontSizePx: Float,
        lineHeightPx: Float,
        maxRows: Int,
        boxWidthPx: Float,
        boxHeightPx: Float,
        vertPadPx: Float,
        visualCenterYFraction: Float,
        horizontalPaddingPx: Float,
        contourLeftFractions: List<Float>,
        contourRightFractions: List<Float>,
        measureWidth: (String, Float) -> Float,
    ): WrapAttempt? {
        val rowLimit = maxRows.coerceAtMost(words.size.coerceAtLeast(1))
        for (targetLines in 1..rowLimit) {
            val occupiedH = targetLines * lineHeightPx
            if (occupiedH > boxHeightPx + 0.5f) break
            val maxTop = (boxHeightPx - vertPadPx - occupiedH).coerceAtLeast(0f)
            val minTop = vertPadPx.coerceAtMost(maxTop)
            val yOffset = (visualCenterYFraction * boxHeightPx - occupiedH * 0.5f).coerceIn(minTop, maxTop)
            val rowWidths = FloatArray(targetLines) { rowIdx ->
                val yTopFrac = ((yOffset + rowIdx * lineHeightPx) / boxHeightPx).coerceIn(0f, 1f)
                val yBotFrac = ((yOffset + (rowIdx + 1) * lineHeightPx) / boxHeightPx).coerceIn(0f, 1f)
                val slice = bandSpan(contourLeftFractions, contourRightFractions, yTopFrac, yBotFrac)
                (boxWidthPx * slice.widthFraction - horizontalPaddingPx).coerceAtLeast(8f)
            }
            val wrapped = wrapExactlyOrAtMost(words, rowWidths, fontSizePx, measureWidth)
            if (wrapped != null) {
                val maxUsed = wrapped.maxOfOrNull { measureWidth(it, fontSizePx) } ?: 0f
                return WrapAttempt(wrapped, maxUsed, yOffset)
            }
        }
        return null
    }

    private fun wrapExactlyOrAtMost(
        words: List<String>,
        rowWidths: FloatArray,
        fontSizePx: Float,
        measureWidth: (String, Float) -> Float,
    ): List<String>? {
        val n = words.size
        val k = rowWidths.size
        val wordWidths = FloatArray(n) { measureWidth(words[it], fontSizePx) }
        val spaceW = measureWidth(" ", fontSizePx)
        val totalWordWidth = wordWidths.sum() + (n - 1).coerceAtLeast(0) * spaceW
        val totalAvailWidth = rowWidths.sum().coerceAtLeast(1f)
        val targetAvgFill = (totalWordWidth / totalAvailWidth).coerceIn(0.25f, 0.95f)

        val inf = Float.POSITIVE_INFINITY
        val dp = Array(k + 1) { FloatArray(n + 1) { inf } }
        val prev = Array(k + 1) { IntArray(n + 1) { -1 } }
        dp[0][0] = 0f

        for (line in 1..k) {
            val avail = rowWidths[line - 1]
            for (endIdx in 1..n) {
                var lineW = 0f
                for (startIdx in endIdx - 1 downTo 0) {
                    val wLen = wordWidths[startIdx]
                    lineW = if (startIdx == endIdx - 1) wLen else lineW + spaceW + wLen
                    if (lineW > avail) break
                    val prevCost = dp[line - 1][startIdx]
                    if (prevCost.isInfinite()) continue
                    val safeAvail = avail.coerceAtLeast(1f)
                    val fillRatio = (lineW / safeAvail).coerceIn(0f, 1f)
                    val slack = 1f - fillRatio
                    val fillDiff = fillRatio - targetAvgFill
                    val orphanPenalty = if (
                        line == k &&
                        k >= 2 &&
                        n > k &&
                        ((endIdx - startIdx == 1 && words[startIdx].length <= 4) || fillRatio < 0.30f)
                    ) {
                        0.45f
                    } else {
                        0f
                    }
                    val cost = prevCost + (slack * slack) + (0.18f * fillDiff * fillDiff) + orphanPenalty
                    if (cost < dp[line][endIdx]) {
                        dp[line][endIdx] = cost
                        prev[line][endIdx] = startIdx
                    }
                }
            }
        }

        if (dp[k][n].isInfinite()) return null

        val result = ArrayList<String>(k)
        var curEnd = n
        for (line in k downTo 1) {
            val startIdx = prev[line][curEnd]
            if (startIdx < 0) return null
            result.add(words.subList(startIdx, curEnd).joinToString(" "))
            curEnd = startIdx
        }
        result.reverse()
        return result
    }

    private fun forceWrapWords(
        words: List<String>,
        fontSizePx: Float,
        lineHeightPx: Float,
        maxRows: Int,
        boxWidthPx: Float,
        boxHeightPx: Float,
        vertPadPx: Float,
        visualCenterYFraction: Float,
        horizontalPaddingPx: Float,
        contourLeftFractions: List<Float>,
        contourRightFractions: List<Float>,
        measureWidth: (String, Float) -> Float,
    ): List<String> {
        val lines = mutableListOf<String>()
        val estimatedOccupied = (maxRows * lineHeightPx).coerceAtMost(boxHeightPx)
        val maxTop = (boxHeightPx - vertPadPx - estimatedOccupied).coerceAtLeast(0f)
        val minTop = vertPadPx.coerceAtMost(maxTop)
        val yOffset = (visualCenterYFraction * boxHeightPx - estimatedOccupied * 0.5f).coerceIn(minTop, maxTop)

        fun availAt(lineIdx: Int): Float {
            val safeIdx = lineIdx.coerceIn(0, maxRows - 1)
            val yTopFrac = ((yOffset + safeIdx * lineHeightPx) / boxHeightPx).coerceIn(0f, 1f)
            val yBotFrac = ((yOffset + (safeIdx + 1) * lineHeightPx) / boxHeightPx).coerceIn(0f, 1f)
            val span = bandSpan(contourLeftFractions, contourRightFractions, yTopFrac, yBotFrac)
            return (boxWidthPx * span.widthFraction - horizontalPaddingPx).coerceAtLeast(8f)
        }

        val current = StringBuilder()
        for (word in words) {
            val avail = availAt(lines.size)
            val cand = if (current.isEmpty()) word else "$current $word"
            if (measureWidth(cand, fontSizePx) <= avail) {
                current.clear().append(cand)
            } else {
                if (current.isNotEmpty()) {
                    lines += current.toString()
                    current.clear()
                }
                var rem = word
                while (rem.isNotEmpty()) {
                    val rowAvail = availAt(lines.size)
                    if (measureWidth(rem, fontSizePx) <= rowAvail) {
                        current.append(rem)
                        break
                    }
                    // Fork: break between syllables with a hyphen ("tra-balho"); a cut in the middle of a
                    // syllable only when not even the first syllable fits the line.
                    val syllableCut = SyllableBreaker.breakPoints(rem).lastOrNull { p ->
                        val head = rem.substring(0, p)
                        measureWidth(if (head.endsWith('-')) head else "$head-", fontSizePx) <= rowAvail
                    }
                    if (syllableCut != null) {
                        val head = rem.substring(0, syllableCut)
                        lines += if (head.endsWith('-')) head else "$head-"
                        rem = rem.substring(syllableCut)
                        continue
                    }
                    var cut = rem.length - 1
                    while (cut > 1 && measureWidth(rem.substring(0, cut), fontSizePx) > rowAvail) {
                        cut--
                    }
                    val safeCut = cut.coerceAtLeast(1)
                    lines += rem.substring(0, safeCut)
                    rem = rem.substring(safeCut)
                }
            }
        }
        if (current.isNotEmpty()) lines += current.toString()
        return lines
    }

    private fun tokenizeWords(text: String): List<String> {
        val spaceTokens = text.split(' ').filter { it.isNotEmpty() }
        if (spaceTokens.size > 1) return spaceTokens
        val single = spaceTokens.firstOrNull().orEmpty()
        if (single.any { it.code > 0x2E00 } && single.length > 4) {
            return single.map { it.toString() }
        }
        return spaceTokens
    }
}
