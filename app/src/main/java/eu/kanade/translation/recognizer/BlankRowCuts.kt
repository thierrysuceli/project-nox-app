package eu.kanade.translation.recognizer

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.InputStream

/**
 * Fork: long webtoon strips are cut into slices for OCR and balloon analysis. A cut at a fixed height can go
 * through a balloon; here each cut moves to the nearest band of blank (one flat color) rows before it, where
 * nothing can be cut. Without such a band nearby the fixed cut is kept.
 */
internal object BlankRowCuts {

    /** True for each row whose luma range (sampled every [step] pixels) stays within [tolerance]. */
    fun uniformRows(width: Int, height: Int, step: Int = 1, tolerance: Int = ROW_TOLERANCE, row: (Int, IntArray) -> Unit): BooleanArray {
        val pixels = IntArray(width)
        return BooleanArray(height) { y ->
            row(y, pixels)
            var lo = 255
            var hi = 0
            var x = 0
            while (x < width) {
                val c = pixels[x]
                val luma = (299 * ((c shr 16) and 0xFF) + 587 * ((c shr 8) and 0xFF) + 114 * (c and 0xFF)) / 1000
                if (luma < lo) lo = luma
                if (luma > hi) hi = luma
                x += step
            }
            hi - lo <= tolerance
        }
    }

    /** Rows measured on a scaled-down image, stretched to [height] page rows. */
    fun expand(uniform: BooleanArray, height: Int): BooleanArray {
        if (uniform.isEmpty() || height <= 0) return BooleanArray(height.coerceAtLeast(0))
        return BooleanArray(height) { y -> uniform[(y.toLong() * uniform.size / height).toInt().coerceIn(0, uniform.size - 1)] }
    }

    /**
     * Middle row of the blank band (at least [minBand] rows) closest to [target] among rows [lo, hi], or null.
     */
    fun nearestCut(uniform: BooleanArray, target: Int, lo: Int, hi: Int, minBand: Int = MIN_BAND_ROWS): Int? {
        val from = lo.coerceAtLeast(0)
        val to = hi.coerceAtMost(uniform.size - 1)
        if (from > to) return null
        var best: Int? = null
        var y = from
        while (y <= to) {
            if (!uniform[y]) {
                y++
                continue
            }
            var end = y
            while (end + 1 < uniform.size && uniform[end + 1]) end++
            var start = y
            while (start - 1 >= 0 && uniform[start - 1]) start--
            val a = maxOf(start, from)
            val b = minOf(end, to)
            if (end - start + 1 >= minBand && a <= b) {
                // the middle of the part of the band inside [from, to]
                val mid = (a + b) / 2
                if (best == null || kotlin.math.abs(mid - target) < kotlin.math.abs(best - target)) best = mid
            }
            y = end + 1
        }
        return best
    }

    /**
     * Bottom of a slice starting at [top] and at most [maxHeight] tall, moved up to a blank band within [window]
     * rows above the fixed cut (never below half the slice). Null = no band: keep the fixed cut. Nothing crosses
     * a blank band, so the next slice can start right at a snapped cut, with no overlap.
     */
    fun snapBottom(uniform: BooleanArray?, top: Int, maxHeight: Int, window: Int): Int? {
        if (uniform == null) return null
        val target = top + maxHeight
        val lo = maxOf(top + maxHeight - window, top + maxHeight / 2)
        return nearestCut(uniform, target, lo, target - 1)
    }

    private const val ROW_TOLERANCE = 24
    const val MIN_BAND_ROWS = 8
}

/** Fork: measures [BlankRowCuts.uniformRows] on a small decode of the page (cheap even for 20000 px strips). */
internal object BlankRowSampler {
    fun measure(open: () -> InputStream, width: Int, height: Int): BooleanArray? = runCatching {
        if (width <= 0 || height <= 0) return null
        var sample = 1
        while (width / (sample * 2) >= MIN_SAMPLED_WIDTH) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bitmap = open().use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        try {
            val scaled = BlankRowCuts.uniformRows(bitmap.width, bitmap.height) { y, row ->
                bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            }
            BlankRowCuts.expand(scaled, height)
        } finally {
            bitmap.recycle()
        }
    }.getOrNull()

    private const val MIN_SAMPLED_WIDTH = 160
}
