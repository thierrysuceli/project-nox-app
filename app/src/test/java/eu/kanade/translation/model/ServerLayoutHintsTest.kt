package eu.kanade.translation.model

import eu.kanade.translation.recognizer.OcrBalloon
import eu.kanade.translation.recognizer.OcrPoint
import eu.kanade.translation.recognizer.ServerBalloonGeometry
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class ServerLayoutHintsTest {

    private fun line(text: String, x: Float, y: Float, order: Int? = null, balloon: Int? = null) = TranslationBlock(
        text = text, width = 120f, height = 20f, x = x, y = y, symHeight = 20f, symWidth = 10f, angle = 0f,
        readingOrder = order, serverBalloon = balloon,
    )

    @Test
    fun `server reading order wins over the geometric order in auto mode`() {
        // right panel first (RTL manga): the server says so even though it is to the right
        val blocks = listOf(line("LEFT", 50f, 100f, order = 1), line("RIGHT", 500f, 100f, order = 0))
        val sorted = blocks.sortedWith(TranslationBlockGrouper.resolveOrderComparator(blocks, 0))
        assertEquals(listOf("RIGHT", "LEFT"), sorted.map { it.text })
    }

    @Test
    fun `heuristic order is kept when some lines have no server order or the user forced a mode`() {
        val partial = listOf(line("LEFT", 50f, 100f, order = 1), line("RIGHT", 500f, 100f))
        assertEquals(listOf("LEFT", "RIGHT"), partial.sortedWith(TranslationBlockGrouper.resolveOrderComparator(partial, 0)).map { it.text })
        val forced = listOf(line("LEFT", 50f, 100f, order = 1), line("RIGHT", 500f, 100f, order = 0))
        assertEquals(listOf("LEFT", "RIGHT"), forced.sortedWith(TranslationBlockGrouper.resolveOrderComparator(forced, 2)).map { it.text })
    }

    @Test
    fun `lines of two server balloons never merge even when touching`() {
        // one outline covering both: only the server's per-line balloon index tells them apart
        val outline = OcrBalloon(
            polygon = listOf(OcrPoint(0f, 0f), OcrPoint(300f, 0f), OcrPoint(300f, 300f), OcrPoint(0f, 300f)),
            confidence = 1f,
        )
        val other = OcrBalloon(polygon = listOf(OcrPoint(400f, 0f), OcrPoint(500f, 0f), OcrPoint(500f, 50f)), confidence = 1f)
        val balloons = listOf(outline, other)
        val blocks = listOf(
            line("HE JUMPED", 50f, 100f, balloon = 0),
            line("IN MIDAIR.", 50f, 122f, balloon = 0),
            line("IT DOESN'T MATTER", 50f, 144f, balloon = 1),
        )
        val grouped = TranslationBlockGrouper.group(
            blocks,
            sameBalloon = { a, b -> ServerBalloonGeometry.sameBalloon(a, b, balloons) },
        )
        assertEquals(2, grouped.size)
        assertEquals("HE JUMPED IN MIDAIR.", grouped[0].text)
        assertEquals(0, grouped[0].serverBalloon)
        assertFalse(grouped.any { it.text.contains("MIDAIR") && it.text.contains("MATTER") })
    }

    @Test
    fun `merged blocks keep the earliest reading order and the style`() {
        val a = line("HE JUMPED", 50f, 100f, order = 4, balloon = 0).apply { fontStyle = "grito" }
        val b = line("IN MIDAIR.", 50f, 122f, order = 5, balloon = 0)
        val grouped = TranslationBlockGrouper.group(listOf(a, b), sameBalloon = { _, _ -> true })
        assertEquals(1, grouped.size)
        assertEquals(4, grouped[0].readingOrder)
        assertEquals("grito", grouped[0].fontStyle)
    }
}
