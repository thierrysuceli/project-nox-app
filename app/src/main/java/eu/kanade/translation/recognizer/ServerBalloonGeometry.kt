package eu.kanade.translation.recognizer

import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.sourceRegion

/**
 * Turns balloon outlines from a segmentation model (PC OCR server) into the layout format the
 * renderer already understands: an interior box plus per-slice left/right contour fractions,
 * the same shape [SpeechBubbleAnalyzer] produces from colors.
 */
object ServerBalloonGeometry {

    data class Layout(
        val region: TranslationRegion,
        val leftFractions: List<Float>,
        val rightFractions: List<Float>,
    )

    /** Index of the balloon holding most of the block's source lines, or null (text outside balloons). */
    fun balloonOf(block: TranslationBlock, balloons: List<OcrBalloon>): Int? {
        if (balloons.isEmpty()) return null
        // Fork: the server's own line -> balloon index wins over the geometric vote.
        block.serverBalloon?.takeIf { it in balloons.indices }?.let { return it }
        val sources = block.sourceRegions.ifEmpty { listOf(block.sourceRegion()) }
        val votes = IntArray(balloons.size)
        for (s in sources) {
            val cx = s.x + s.width / 2f
            val cy = s.y + s.height / 2f
            val hit = balloons.indexOfFirst { contains(it.polygon, cx, cy) }
            if (hit >= 0) votes[hit]++
        }
        val best = votes.indices.maxByOrNull { votes[it] } ?: return null
        return best.takeIf { votes[it] * 2 > sources.size }
    }

    /**
     * Grouping rule: lines inside the same balloon belong together, lines in different balloons
     * (or one inside and one outside) never do. Null = no opinion (both outside balloons).
     */
    fun sameBalloon(a: TranslationBlock, b: TranslationBlock, balloons: List<OcrBalloon>): Boolean? {
        val ia = balloonOf(a, balloons)
        val ib = balloonOf(b, balloons)
        if (ia == null && ib == null) {
            // Fork: loose text in two different server panels never joins either
            val pa = a.serverPanel
            val pb = b.serverPanel
            return if (pa != null && pb != null && pa != pb) false else null
        }
        return ia == ib
    }

    /**
     * Fork: two touching balloons that the segmentation model returned as ONE outline. When the outline has a
     * narrow waist and the lines inside fall into two groups on either side of it (with a gap between them),
     * the outline is cut at the waist into two balloons. The second half is appended to the list and its lines
     * get the new index, so every other index stays valid.
     */
    fun splitPinched(
        balloons: List<OcrBalloon>,
        lines: List<OcrTextBlock>,
    ): Pair<List<OcrBalloon>, List<OcrTextBlock>> {
        if (balloons.isEmpty() || lines.size < 2) return balloons to lines
        val outBalloons = balloons.toMutableList()
        val outLines = lines.toMutableList()
        for (i in balloons.indices) {
            val poly = balloons[i].polygon
            if (poly.size < 4) continue
            val members = lines.indices.filter { k ->
                val l = lines[k]
                l.balloonIndex == i || (l.balloonIndex == null && contains(poly, l.x + l.width / 2f, l.y + l.height / 2f))
            }
            if (members.size < 2) continue
            val boxes = members.map { k -> lines[k].let { floatArrayOf(it.x, it.y, it.x + it.width, it.y + it.height) } }
            if (balloons[i].kind == "caixa") continue // a text box is one text, however ragged its mask
            val cut = findPinchCut(poly, boxes, vertical = true) ?: findPinchCut(poly, boxes, vertical = false) ?: continue
            // Fork: a spiky burst or a textured box has false "waists"; a cut there split one sentence into pieces
            // ("ALL OF THE HOLY" / "KINGDOM'S EXPEDITION" / ...). Two balloons end a sentence before the cut.
            if (sentenceContinuesAcross(members.map { lines[it] }, cut)) continue
            val (first, second) = clip(poly, cut.at, cut.vertical)
            if (first.size < 3 || second.size < 3) continue
            outBalloons[i] = balloons[i].copy(polygon = first)
            val newIndex = outBalloons.size
            outBalloons += balloons[i].copy(polygon = second)
            for (k in members) {
                val l = outLines[k]
                val center = if (cut.vertical) l.y + l.height / 2f else l.x + l.width / 2f
                outLines[k] = l.copy(balloonIndex = if (center > cut.at) newIndex else i)
            }
        }
        return outBalloons to outLines
    }

    /** True when the last Latin line before [cut] has no sentence-ending mark (the text runs on past the cut). */
    internal fun sentenceContinuesAcross(members: List<OcrTextBlock>, cut: PinchCut): Boolean {
        fun center(l: OcrTextBlock) = if (cut.vertical) l.y + l.height / 2f else l.x + l.width / 2f
        val before = members.filter { center(it) <= cut.at }
        // stacked: the lowest line before the cut; side by side: the rightmost one (left-to-right reading)
        val last = before.maxByOrNull { if (cut.vertical) it.y else it.x } ?: return false
        val text = last.text.trim()
        if (text.none { it in 'A'..'Z' || it in 'a'..'z' }) return false // CJK etc.: no opinion
        val end = text.trimEnd('"', '\'', ')', '」', '』', '”', '’', ' ')
        return end.isNotEmpty() && end.last() !in SENTENCE_END
    }

    private const val SENTENCE_END = ".!?…-—–~♪♥"

    /** Where to cut: a row ([vertical] = stacked balloons) or a column (side by side) at page coordinate [at]. */
    data class PinchCut(val at: Float, val vertical: Boolean, val waistRatio: Float)

    /**
     * Narrowest place of [poly] lying in a gap between two groups of [boxes] (x1, y1, x2, y2), measured across
     * the rows ([vertical]) or columns. Null when the outline has no clear waist there.
     */
    fun findPinchCut(poly: List<OcrPoint>, boxes: List<FloatArray>, vertical: Boolean): PinchCut? {
        if (boxes.size < 2) return null
        // work in "rows": for side-by-side balloons the axes are swapped
        val p = if (vertical) poly else poly.map { OcrPoint(it.y, it.x) }
        val b = if (vertical) boxes else boxes.map { floatArrayOf(it[1], it[0], it[3], it[2]) }
        val minY = p.minOf { it.y }
        val maxY = p.maxOf { it.y }
        if (maxY - minY < 24f) return null
        // text line height (always measured vertically, whichever way the cut goes)
        val lineH = boxes.map { it[3] - it[1] }.sorted()[boxes.size / 2].coerceAtLeast(4f)
        val n = PINCH_SAMPLES
        val ys = FloatArray(n) { minY + (maxY - minY) * (it + 0.5f) / n }
        val widths = FloatArray(n) { k -> rowSpan(p, ys[k])?.let { it.second - it.first } ?: 0f }
        val sorted = b.sortedBy { (it[1] + it[3]) / 2f }
        var best: PinchCut? = null
        for (split in 1 until sorted.size) {
            val upper = sorted.subList(0, split)
            val lower = sorted.subList(split, sorted.size)
            val upperBottom = upper.maxOf { it[3] }
            val lowerTop = lower.minOf { it[1] }
            val gap = lowerTop - upperBottom
            if (gap < STRONG_GAP * lineH) continue
            val lo = minOf(upperBottom, lowerTop)
            val hi = maxOf(upperBottom, lowerTop)
            for (k in 0 until n) {
                val y = ys[k]
                if (y < lo - 1f || y > hi + 1f) continue
                if (y - minY < 1.2f * lineH || maxY - y < 1.2f * lineH) continue
                val above = (0 until k).maxOfOrNull { widths[it] } ?: 0f
                val below = (k + 1 until n).maxOfOrNull { widths[it] } ?: 0f
                val lobe = minOf(above, below)
                if (lobe <= 0f) continue
                val ratio = widths[k] / lobe
                // a deep waist needs a small gap between the two groups, a shallow one a clear blank line
                val clear = (ratio <= STRONG_WAIST && gap >= STRONG_GAP * lineH) ||
                    (ratio <= MILD_WAIST && gap >= MILD_GAP * lineH)
                if (clear && (best == null || ratio < best.waistRatio)) {
                    best = PinchCut(y, vertical, ratio)
                }
            }
        }
        return best
    }

    /** [poly] cut by the line at [at] (a row when [vertical], else a column): the part before and after it. */
    fun clip(poly: List<OcrPoint>, at: Float, vertical: Boolean): Pair<List<OcrPoint>, List<OcrPoint>> {
        fun coord(p: OcrPoint) = if (vertical) p.y else p.x
        fun half(keepBefore: Boolean): List<OcrPoint> {
            val out = ArrayList<OcrPoint>()
            fun inside(p: OcrPoint) = if (keepBefore) coord(p) <= at else coord(p) >= at
            for (i in poly.indices) {
                val cur = poly[i]
                val prev = poly[(i + poly.size - 1) % poly.size]
                val curIn = inside(cur)
                val prevIn = inside(prev)
                if (curIn != prevIn) {
                    val t = (at - coord(prev)) / (coord(cur) - coord(prev))
                    out += OcrPoint(prev.x + (cur.x - prev.x) * t, prev.y + (cur.y - prev.y) * t)
                }
                if (curIn) out += cur
            }
            return out
        }
        return half(true) to half(false)
    }

    /**
     * [anchorX] (EXP "wall"): x of the original text's centre. On rows where the outline has more than one stretch
     * (two lobes, a notch, a diagonal cut), the wall is the stretch the original text was in, not the outermost one.
     */
    fun layout(balloon: OcrBalloon, pageWidth: Float, pageHeight: Float, anchorX: Float? = null): Layout? {
        val poly = balloon.polygon
        if (poly.size < 3) return null
        var minX = poly.minOf { it.x }.coerceAtLeast(0f)
        var maxX = poly.maxOf { it.x }.coerceAtMost(pageWidth)
        var minY = poly.minOf { it.y }.coerceAtLeast(0f)
        var maxY = poly.maxOf { it.y }.coerceAtMost(pageHeight)
        // Fork: the balloon's tail (a narrow spike) is part of the mask; the text belongs in the body only.
        bodyRows(poly, minY, maxY)?.let { (top, bottom, left, right) ->
            minY = top
            maxY = bottom
            minX = maxOf(minX, left)
            maxX = minOf(maxX, right)
        }
        // Fork: speech balloons are roughly round. Where the mask leaks into dark artwork around a dark
        // balloon, the ellipse keeps the text from following the leak out of the balloon.
        val round = balloon.kind != "caixa"
        val ecx = (minX + maxX) / 2f
        val ecy = (minY + maxY) / 2f
        val ea = (maxX - minX) / 2f * ELLIPSE_SLACK
        val eb = (maxY - minY) / 2f * ELLIPSE_SLACK
        fun span(y: Float): Pair<Float, Float>? {
            val raw = (if (anchorX != null) rowSpanAt(poly, y, anchorX) else rowSpan(poly, y)) ?: return null
            if (!round || ea <= 0f || eb <= 0f) return raw
            val t = (y - ecy) / eb
            val half = ea * kotlin.math.sqrt((1f - t * t).coerceAtLeast(0f))
            val lo = maxOf(raw.first, ecx - half)
            val hi = minOf(raw.second, ecx + half)
            return if (lo < hi) lo to hi else null
        }
        val w = maxX - minX
        val h = maxY - minY
        if (w < 12f || h < 12f) return null
        // The model's mask includes the balloon's ink outline: keep text a little inside it.
        val insetX = maxOf(4f, w * INSET_RATIO)
        val insetY = maxOf(4f, h * INSET_RATIO)
        val box = TranslationRegion(minX + insetX, minY + insetY, w - 2 * insetX, h - 2 * insetY)
        if (box.width < 8f || box.height < 8f) return null

        val left = MutableList(SLICES) { 0.05f }
        val right = MutableList(SLICES) { 0.95f }
        val valid = BooleanArray(SLICES)
        for (i in 0 until SLICES) {
            val top = box.y + box.height * i / SLICES
            val bottom = box.y + box.height * (i + 1) / SLICES
            var maxLeft = Float.NEGATIVE_INFINITY
            var minRight = Float.POSITIVE_INFINITY
            for (k in 0..ROWS_PER_SLICE) {
                val y = top + (bottom - top) * k / ROWS_PER_SLICE
                val span = span(y) ?: continue
                maxLeft = maxOf(maxLeft, span.first + insetX)
                minRight = minOf(minRight, span.second - insetX)
            }
            if (maxLeft.isFinite() && minRight.isFinite() && minRight > maxLeft) {
                val lf = ((maxLeft - box.x) / box.width + MARGIN).coerceIn(0.02f, 0.84f)
                val rf = ((minRight - box.x) / box.width - MARGIN).coerceIn((lf + 0.14f).coerceAtMost(0.98f), 0.98f)
                left[i] = lf
                right[i] = rf
                valid[i] = true
            } else if (i > 0) {
                left[i] = left[i - 1]
                right[i] = right[i - 1]
            }
        }
        val first = valid.indexOfFirst { it }
        if (first < 0) return null
        for (i in 0 until first) {
            left[i] = left[first]
            right[i] = right[first]
        }
        return Layout(box, left, right)
    }

    private data class Body(val top: Float, val bottom: Float, val left: Float, val right: Float)

    /**
     * Rows of the balloon wide enough to be its body: rows narrower than [TAIL_WIDTH_RATIO] of the widest
     * row at the top or bottom are a tail. Null when nothing needs trimming.
     */
    private fun bodyRows(poly: List<OcrPoint>, minY: Float, maxY: Float): Body? {
        val n = 48
        val ys = List(n) { minY + (maxY - minY) * (it + 0.5f) / n }
        val spans = ys.map { rowSpan(poly, it) }
        val widths = spans.map { s -> s?.let { it.second - it.first } ?: 0f }
        val widest = widths.maxOrNull()?.takeIf { it > 0f } ?: return null
        val first = widths.indexOfFirst { it >= widest * TAIL_WIDTH_RATIO }
        val last = widths.indexOfLast { it >= widest * TAIL_WIDTH_RATIO }
        if (first < 0 || (first == 0 && last == n - 1)) return null
        val kept = spans.subList(first, last + 1).filterNotNull()
        val top = if (first == 0) minY else ys[first] - (maxY - minY) / n / 2f
        val bottom = if (last == n - 1) maxY else ys[last] + (maxY - minY) / n / 2f
        return Body(top, bottom, kept.minOf { it.first }, kept.maxOf { it.second })
    }

    /** Point-in-polygon (ray casting). */
    fun contains(poly: List<OcrPoint>, x: Float, y: Float): Boolean {
        var inside = false
        var j = poly.lastIndex
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[j]
            if ((a.y > y) != (b.y > y) && x < (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x) inside = !inside
            j = i
        }
        return inside
    }

    /** The stretch of the row at [y] that is inside the polygon and contains [x] (or is the nearest to it). */
    private fun rowSpanAt(poly: List<OcrPoint>, y: Float, x: Float): Pair<Float, Float>? {
        val xs = ArrayList<Float>()
        var j = poly.lastIndex
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[j]
            if ((a.y > y) != (b.y > y)) xs += (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x
            j = i
        }
        if (xs.size < 2) return null
        xs.sort()
        var best: Pair<Float, Float>? = null
        var bestDist = Float.POSITIVE_INFINITY
        var k = 0
        while (k + 1 < xs.size) {
            val lo = xs[k]
            val hi = xs[k + 1]
            val dist = if (x < lo) lo - x else if (x > hi) x - hi else 0f
            if (hi > lo && dist < bestDist) {
                bestDist = dist
                best = lo to hi
            }
            k += 2
        }
        return best
    }

    /** Leftmost and rightmost polygon crossing of the horizontal line at [y]. */
    private fun rowSpan(poly: List<OcrPoint>, y: Float): Pair<Float, Float>? {
        var lo = Float.POSITIVE_INFINITY
        var hi = Float.NEGATIVE_INFINITY
        var j = poly.lastIndex
        for (i in poly.indices) {
            val a = poly[i]
            val b = poly[j]
            if ((a.y > y) != (b.y > y)) {
                val x = (b.x - a.x) * (y - a.y) / (b.y - a.y) + a.x
                lo = minOf(lo, x)
                hi = maxOf(hi, x)
            }
            j = i
        }
        return if (lo < hi) lo to hi else null
    }

    private const val PINCH_SAMPLES = 64
    private const val STRONG_GAP = 0.2f
    private const val MILD_GAP = 0.6f
    private const val STRONG_WAIST = 0.62f
    private const val MILD_WAIST = 0.78f
    private const val SLICES = 24 // same as SpeechBubbleAnalyzer.CONTOUR_SLICE_COUNT
    private const val ROWS_PER_SLICE = 4
    private const val INSET_RATIO = 0.04f
    private const val MARGIN = 0.012f
    private const val TAIL_WIDTH_RATIO = 0.5f
    private const val ELLIPSE_SLACK = 1.18f
}
