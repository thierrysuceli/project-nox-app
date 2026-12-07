package eu.kanade.translation.recognizer.online

import eu.kanade.translation.recognizer.OcrPoint
import eu.kanade.translation.recognizer.ServerBalloonGeometry
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PcServerResponseParserTest {

    private fun line(text: String, x1: Int, y1: Int, x2: Int, y2: Int, extra: JSONObject.() -> Unit = {}) = JSONObject()
        .put("texto", text)
        .put("confianca", 0.99)
        .put("caixa", JSONArray("[[$x1,$y1],[$x2,$y1],[$x2,$y2],[$x1,$y2]]"))
        .apply(extra)

    private fun page(lines: List<JSONObject>, balloons: List<List<Pair<Int, Int>>> = emptyList(), extra: JSONObject.() -> Unit = {}) =
        JSONObject()
            .put("largura", 800)
            .put("altura", 1200)
            .put("linhas", JSONArray(lines))
            .put(
                "baloes",
                JSONArray(
                    balloons.map { poly ->
                        JSONObject().put("contorno", JSONArray(poly.map { JSONArray(listOf(it.first, it.second)) }))
                    },
                ),
            )
            .apply(extra)

    @Test
    fun `old server answer without the new fields still parses`() {
        val parsed = PcServerResponseParser.parse(page(listOf(line("HELLO THERE", 100, 100, 260, 124))), TextRecognizerLanguage.ENGLISH)
        val block = parsed.blocks.single()
        assertNull(block.balloonIndex)
        assertNull(block.readingOrder)
        assertNull(block.panel)
        assertFalse(block.soundEffect)
        assertNull(block.fontStyle)
        assertNull(block.gradientTop)
        assertNull(parsed.layout)
        assertNull(parsed.refineId)
        assertTrue(parsed.panels.isEmpty())
    }

    @Test
    fun `new layout fields are read per line and per page`() {
        val json = page(
            listOf(
                line("HELLO THERE", 100, 100, 260, 124) {
                    put("balao", 0)
                    put("quadro", 1)
                    put("ordem", 3)
                    put("fonte_estilo", "Grito")
                    put("cor_topo", "#ff0000")
                    put("cor_base", "#0000ff")
                },
                line("BOOM", 400, 600, 520, 680) { put("tipo", "sfx") },
            ),
        ) {
            put("layout", "pendente")
            put("refino_id", "abc123")
            put("quadros", JSONArray("[[0,0,800,600],[0,600,800,1200]]"))
        }
        val parsed = PcServerResponseParser.parse(json, TextRecognizerLanguage.ENGLISH)
        val first = parsed.blocks.first { it.text == "HELLO THERE" }
        assertEquals(0, first.balloonIndex)
        assertEquals(1, first.panel)
        assertEquals(3, first.readingOrder)
        assertEquals("grito", first.fontStyle)
        assertEquals(0xFFFF0000.toInt(), first.gradientTop)
        assertEquals(0xFF0000FF.toInt(), first.gradientBottom)
        assertTrue(parsed.blocks.first { it.text == "BOOM" }.soundEffect)
        assertEquals("pendente", parsed.layout)
        assertEquals("abc123", parsed.refineId)
        assertEquals(2, parsed.panels.size)
        assertEquals(listOf(0f, 600f, 800f, 1200f), parsed.panels[1])
    }

    @Test
    fun `outline width is optional and read in page pixels`() {
        val json = page(
            listOf(
                line("HELLO THERE", 100, 100, 260, 124) {
                    put("contorno", "#ffffff")
                    put("contorno_px", 2.5)
                },
                line("NO OUTLINE", 100, 200, 260, 224),
                line("NULL", 100, 300, 260, 324) { put("contorno_px", JSONObject.NULL) },
                line("BAD", 100, 400, 260, 424) { put("contorno_px", "abc") },
                line("ZERO", 100, 500, 260, 524) { put("contorno_px", 0) },
                line("HUGE", 100, 600, 260, 624) { put("contorno_px", 500) },
                line("STRING", 100, 700, 260, 724) { put("contorno_px", "3") },
            ),
        )
        val parsed = PcServerResponseParser.parse(json, TextRecognizerLanguage.ENGLISH).blocks.associateBy { it.text }
        assertEquals(2.5f, parsed.getValue("HELLO THERE").outlineWidth!!, 1e-4f)
        assertNull(parsed.getValue("NO OUTLINE").outlineWidth)
        assertNull(parsed.getValue("NULL").outlineWidth)
        assertNull(parsed.getValue("BAD").outlineWidth)
        assertNull(parsed.getValue("ZERO").outlineWidth)
        assertNull(parsed.getValue("HUGE").outlineWidth)
        assertEquals(3f, parsed.getValue("STRING").outlineWidth!!, 1e-4f)
    }

    @Test
    fun `refine id is ignored once the layout is ready`() {
        val json = page(listOf(line("HELLO THERE", 100, 100, 260, 124))) {
            put("layout", "pronto")
            put("refino_id", "abc123")
        }
        assertNull(PcServerResponseParser.parse(json, TextRecognizerLanguage.ENGLISH).refineId)
    }

    @Test
    fun `vision model corrections are applied again to the refined lines`() {
        val json = page(listOf(line("HELL0 THERE", 100, 100, 260, 124)))
        val parsed = PcServerResponseParser.parse(json, TextRecognizerLanguage.ENGLISH, mapOf("HELL0 THERE" to "HELLO THERE"))
        assertEquals("HELLO THERE", parsed.blocks.single().text)
    }

    /** Two stacked balloons joined by a 60 px neck, as one outline. */
    private val figureEight = listOf(
        0 to 0, 200 to 0, 200 to 100, 130 to 100, 130 to 120, 200 to 120,
        200 to 220, 0 to 220, 0 to 120, 70 to 120, 70 to 100, 0 to 100,
    )

    private val stackedLines = listOf(
        line("HE JUMPED", 40, 30, 160, 50) { put("balao", 0) },
        line("IN MIDAIR.", 40, 55, 160, 75) { put("balao", 0) },
        line("IT DOESN'T", 40, 145, 160, 165) { put("balao", 0) },
        line("MATTER HOW.", 40, 170, 160, 190) { put("balao", 0) },
    )

    @Test
    fun `two touching balloons returned as one outline are split at the waist`() {
        val parsed = PcServerResponseParser.parse(page(stackedLines, listOf(figureEight)), TextRecognizerLanguage.ENGLISH)
        assertEquals(2, parsed.balloons.size)
        val top = parsed.blocks.filter { it.y < 100f }.map { it.balloonIndex }.toSet()
        val bottom = parsed.blocks.filter { it.y > 120f }.map { it.balloonIndex }.toSet()
        assertEquals(setOf(0), top)
        assertEquals(setOf(1), bottom)
        // each half holds only its own text
        assertTrue(parsed.balloons[0].polygon.all { it.y <= 121f })
        assertTrue(parsed.balloons[1].polygon.all { it.y >= 99f })
    }

    @Test
    fun `title lines the server left unerased are read as captions`() {
        val parsed = PcServerResponseParser.parse(
            page(listOf(line("THE LAZY LORD", 40, 30, 600, 110) { put("legenda", true) }, line("HELLO", 40, 300, 160, 320))),
            TextRecognizerLanguage.ENGLISH,
        )
        assertTrue(parsed.blocks.first { it.text == "THE LAZY LORD" }.caption)
        assertFalse(parsed.blocks.first { it.text == "HELLO" }.caption)
    }

    @Test
    fun `a sentence running on past the waist is not split`() {
        val runOn = listOf(
            line("ALL OF THE HOLY", 40, 30, 160, 50) { put("balao", 0) },
            line("KINGDOM'S", 40, 55, 160, 75) { put("balao", 0) },
            line("FORCES SPREAD", 40, 145, 160, 165) { put("balao", 0) },
            line("THROUGHOUT THE LAND...", 40, 170, 160, 190) { put("balao", 0) },
        )
        val parsed = PcServerResponseParser.parse(page(runOn, listOf(figureEight)), TextRecognizerLanguage.ENGLISH)
        assertEquals(1, parsed.balloons.size)
        assertTrue(parsed.blocks.all { it.balloonIndex == 0 })
    }

    @Test
    fun `a round balloon with two paragraphs is not split`() {
        val box = listOf(0 to 0, 200 to 0, 200 to 220, 0 to 220)
        val parsed = PcServerResponseParser.parse(page(stackedLines, listOf(box)), TextRecognizerLanguage.ENGLISH)
        assertEquals(1, parsed.balloons.size)
        assertTrue(parsed.blocks.all { it.balloonIndex == 0 })
    }

    @Test
    fun `a waist with lines running through it is not a split`() {
        // one paragraph running down through the neck with no gap: the narrowing is the balloon's shape
        val tight = (0 until 9).map { i ->
            line("LINE $i", 75, 2 + i * 24, 125, 26 + i * 24) { put("balao", 0) }
        }
        val parsed = PcServerResponseParser.parse(page(tight, listOf(figureEight)), TextRecognizerLanguage.ENGLISH)
        assertEquals(1, parsed.balloons.size)
    }

    @Test
    fun `side by side balloons are split at a vertical waist`() {
        val poly = listOf(
            0 to 0, 100 to 0, 100 to 70, 120 to 70, 120 to 0, 220 to 0,
            220 to 200, 120 to 200, 120 to 130, 100 to 130, 100 to 200, 0 to 200,
        ).map { OcrPoint(it.first.toFloat(), it.second.toFloat()) }
        val boxes = listOf(
            floatArrayOf(15f, 60f, 85f, 80f),
            floatArrayOf(15f, 85f, 85f, 105f),
            floatArrayOf(135f, 60f, 205f, 80f),
            floatArrayOf(135f, 85f, 205f, 105f),
        )
        val cut = ServerBalloonGeometry.findPinchCut(poly, boxes, vertical = false)
        assertNotNull(cut)
        assertFalse(cut!!.vertical)
        assertTrue(cut.at in 85f..135f)
        assertNull(ServerBalloonGeometry.findPinchCut(poly, boxes, vertical = true))
        val (left, right) = ServerBalloonGeometry.clip(poly, cut.at, vertical = false)
        assertNotEquals(0, left.size)
        assertNotEquals(0, right.size)
        assertTrue(left.all { it.x <= cut.at + 0.01f })
        assertTrue(right.all { it.x >= cut.at - 0.01f })
    }
}
