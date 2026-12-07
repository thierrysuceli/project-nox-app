package eu.kanade.translation.live

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Build
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.translation.recognizer.BlankRowCuts
import java.io.File
import java.io.InputStream

/**
 * Fork: many webtoon sites cut a chapter into fixed slices (e.g. 800x1000), so speech balloons often sit
 * on the cut. Reading each slice alone leaves the cut line unread (the original text stays) and splits one
 * balloon into two texts. Here the page is sent to OCR with a strip of the previous and next slices
 * glued above and below it; the caller then keeps only what belongs to the page itself.
 */
object LivePageStitcher {

    /**
     * Rows [top, top + height) of the written image are the page itself. [width] and the neighbours' full
     * heights let a balloon cut by the slice line be copied onto the neighbouring slice.
     */
    data class Stitch(val top: Int, val height: Int, val width: Int, val previousHeight: Int?, val nextHeight: Int?)

    private class Strip(val bitmap: Bitmap, val pageHeight: Int)

    /** Context glued on each side, as a share of the page width (balloons are rarely taller than this). */
    private const val CONTEXT_WIDTH_RATIO = 0.5f

    /** Long strips (thousands of pixels) are left alone: few cuts, and decoding them twice costs memory. */
    private const val MAX_STITCH_PAGE_HEIGHT = 6000

    /**
     * Writes [page] (with neighbour strips when possible) to [out]. Returns where the page sits in the
     * written image, or null when the page was written alone.
     */
    fun write(page: ReaderPage, previous: ReaderPage?, next: ReaderPage?, out: File): Stitch? {
        val stream = page.stream ?: return null
        val bytes = stream().use { it.readBytes() }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0 || height > MAX_STITCH_PAGE_HEIGHT || (previous == null && next == null)) {
            out.writeBytes(bytes)
            return null
        }
        val main = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        if (main == null) {
            out.writeBytes(bytes)
            return null
        }
        // Only a slice cut through the artwork needs its neighbour. A page with a plain margin at the edge
        // (manga/4koma pages, or a webtoon cut in a gutter) is read alone, so other pages' text stays out.
        val context = (width * CONTEXT_WIDTH_RATIO).toInt().coerceAtLeast(64)
        val aboveStrip = previous?.takeUnless { edgeIsPlain(main, top = true) }
            ?.let { strip(it, width, context, fromBottom = true) }
        val belowStrip = next?.takeUnless { edgeIsPlain(main, top = false) }
            ?.let { strip(it, width, context, fromBottom = false) }
        val above = aboveStrip?.bitmap
        val below = belowStrip?.bitmap
        if (above == null && below == null) {
            main.recycle()
            out.writeBytes(bytes)
            return null
        }
        val top = above?.height ?: 0
        val total = top + main.height + (below?.height ?: 0)
        val joined = Bitmap.createBitmap(width, total, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(joined)
            canvas.drawColor(android.graphics.Color.WHITE)
            above?.let { canvas.drawBitmap(it, 0f, 0f, null) }
            canvas.drawBitmap(main, 0f, top.toFloat(), null)
            below?.let { canvas.drawBitmap(it, 0f, (top + main.height).toFloat(), null) }
            out.outputStream().use { joined.compress(Bitmap.CompressFormat.JPEG, 93, it) }
            return Stitch(top, main.height, width, aboveStrip?.pageHeight, belowStrip?.pageHeight)
        } finally {
            joined.recycle()
            main.recycle()
            above?.recycle()
            below?.recycle()
        }
    }

    /** The first (or last) rows of [page] are one flat color: a margin, nothing is cut there. */
    private fun edgeIsPlain(page: Bitmap, top: Boolean): Boolean {
        val rows = minOf(EDGE_ROWS, page.height)
        val pixels = IntArray(page.width * rows)
        page.getPixels(pixels, 0, page.width, 0, if (top) 0 else page.height - rows, page.width, rows)
        var lo = 255
        var hi = 0
        for (c in pixels) {
            val luma = (299 * ((c shr 16) and 0xFF) + 587 * ((c shr 8) and 0xFF) + 114 * (c and 0xFF)) / 1000
            if (luma < lo) lo = luma
            if (luma > hi) hi = luma
        }
        return hi - lo <= PLAIN_EDGE_RANGE
    }

    private const val EDGE_ROWS = 4
    private const val PLAIN_EDGE_RANGE = 30

    /**
     * The bottom (or top) rows of a neighbour page, only if it has the same width (same strip). About [size]
     * rows, but ending at the blank band nearest to that (Fork): the cut balloon comes in whole and the next
     * panel's text stays out. Without a blank band, exactly [size] rows.
     */
    private fun strip(page: ReaderPage, width: Int, size: Int, fromBottom: Boolean): Strip? = runCatching {
        val stream = page.stream ?: return null
        stream().use { input ->
            val decoder = newDecoder(input) ?: return null
            try {
                if (decoder.width != width) return null
                val reach = minOf(maxOf(size, (width * MAX_CONTEXT_WIDTH_RATIO).toInt()), decoder.height)
                val rect = if (fromBottom) {
                    Rect(0, decoder.height - reach, width, decoder.height)
                } else {
                    Rect(0, 0, width, reach)
                }
                val big = decoder.decodeRegion(rect, null) ?: return null
                val uniform = BlankRowCuts.uniformRows(big.width, big.height, step = 2) { y, row ->
                    big.getPixels(row, 0, big.width, 0, y, big.width, 1)
                }
                // rows counted from the edge shared with the page
                val fromEdge = BooleanArray(big.height) { d -> uniform[if (fromBottom) big.height - 1 - d else d] }
                val minRows = (width * MIN_CONTEXT_WIDTH_RATIO).toInt()
                val rows = (BlankRowCuts.nearestCut(fromEdge, size, lo = minRows, hi = big.height - 1) ?: size)
                    .coerceIn(1, big.height)
                if (rows == big.height) return Strip(big, decoder.height)
                val y0 = if (fromBottom) big.height - rows else 0
                val cropped = Bitmap.createBitmap(big, 0, y0, big.width, rows)
                if (cropped !== big) big.recycle()
                Strip(cropped, decoder.height)
            } finally {
                decoder.recycle()
            }
        }
    }.getOrNull()

    /** Fork: how far a blank band may be looked for, and the least context kept, as shares of the width. */
    private const val MAX_CONTEXT_WIDTH_RATIO = 0.9f
    private const val MIN_CONTEXT_WIDTH_RATIO = 0.2f

    @Suppress("DEPRECATION")
    private fun newDecoder(input: InputStream): BitmapRegionDecoder? = if (Build.VERSION.SDK_INT >= 31) {
        BitmapRegionDecoder.newInstance(input)
    } else {
        BitmapRegionDecoder.newInstance(input, false)
    }
}
