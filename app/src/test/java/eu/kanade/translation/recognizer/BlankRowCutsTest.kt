package eu.kanade.translation.recognizer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BlankRowCutsTest {

    /** A strip of [height] rows, blank only in the given bands. */
    private fun strip(height: Int, vararg bands: IntRange) = BooleanArray(height) { y -> bands.any { y in it } }

    @Test
    fun `uniform rows are found from pixels`() {
        val rows = BlankRowCuts.uniformRows(width = 4, height = 3) { y, row ->
            for (x in row.indices) row[x] = if (y == 1 && x == 2) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        }
        assertTrue(rows[0])
        assertTrue(!rows[1])
        assertTrue(rows[2])
    }

    @Test
    fun `nearest cut picks the band closest to the target and ignores thin bands`() {
        val rows = strip(1000, 300..320, 595..597, 700..760)
        assertEquals(730, BlankRowCuts.nearestCut(rows, target = 650, lo = 0, hi = 999))
        // the 3-row band at 595 is too thin to be a gutter
        assertEquals(310, BlankRowCuts.nearestCut(rows, target = 500, lo = 0, hi = 650))
        assertNull(BlankRowCuts.nearestCut(rows, target = 500, lo = 400, hi = 650))
    }

    @Test
    fun `a band crossing the search window is cut inside the window`() {
        val rows = strip(1000, 0..300)
        assertEquals(250, BlankRowCuts.nearestCut(rows, target = 250, lo = 200, hi = 999))
    }

    @Test
    fun `analysis slices end at blank bands and fall back to fixed cuts`() {
        val width = 1000
        val height = 20000
        val fixed = WebtoonBubbleAnalysisPlanner.planSlices(width, height)
        val maxH = fixed.first().height
        // a gutter a little before the fixed cut of the first slice
        val gutter = (maxH - 400)..(maxH - 350)
        val snapped = WebtoonBubbleAnalysisPlanner.planSlices(width, height, blankRows = strip(height, gutter))
        assertTrue(snapped.first().bottom in gutter)
        // the next slice starts at the cut (nothing crosses a blank band)
        assertEquals(snapped[0].bottom, snapped[1].top)
        assertEquals(height, snapped.last().bottom)
        snapped.forEach { assertTrue(it.height <= maxH) }
        // no blank rows: same plan as before
        assertEquals(fixed, WebtoonBubbleAnalysisPlanner.planSlices(width, height, blankRows = BooleanArray(height)))
    }

    @Test
    fun `ocr tiles end at blank bands`() {
        val width = 720
        val height = 6000
        val fixed = PaddleWebtoonTiler.planTiles(width, height)
        assertTrue(fixed.size > 1)
        val tileH = fixed.first().height
        val gutter = (tileH - 200)..(tileH - 180)
        val snapped = PaddleWebtoonTiler.planTiles(width, height, blankRows = strip(height, gutter))
        assertTrue(snapped.first().bottom in gutter)
        assertEquals(snapped[0].bottom, snapped[1].top)
        assertEquals(height, snapped.last().bottom)
    }
}
