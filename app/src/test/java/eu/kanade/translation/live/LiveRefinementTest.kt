package eu.kanade.translation.live

import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LiveRefinementTest {

    private fun block(text: String, translation: String, x: Float, y: Float, w: Float = 100f, h: Float = 40f) =
        TranslationBlock(
            text = text, translation = translation, width = w, height = h, x = x, y = y,
            symHeight = 20f, symWidth = 10f, angle = 0f,
            layoutRegion = TranslationRegion(x - 10f, y - 10f, w + 20f, h + 20f),
        )

    private fun page(vararg blocks: TranslationBlock) = PageTranslation(blocks.toMutableList(), 800f, 1200f)

    @Test
    fun `reuse key ignores case spacing and line breaks`() {
        assertEquals(LiveRefinement.key("HELLO\n  THERE "), LiveRefinement.key("hello there"))
    }

    @Test
    fun `identical or slightly moved pages are not a change`() {
        val old = page(block("HI", "OI", 100f, 100f), block("BYE", "TCHAU", 100f, 400f))
        val same = page(block("BYE", "TCHAU", 102f, 401f), block("hi", "OI", 99f, 100f))
        assertFalse(LiveRefinement.meaningfullyChanged(old, same))
    }

    @Test
    fun `added blocks, new text or moved boxes are a change`() {
        val old = page(block("HI", "OI", 100f, 100f))
        assertTrue(LiveRefinement.meaningfullyChanged(old, page(block("HI", "OI", 100f, 100f), block("YO", "E AI", 300f, 500f))))
        assertTrue(LiveRefinement.meaningfullyChanged(old, page(block("HI", "OLA", 100f, 100f))))
        assertTrue(LiveRefinement.meaningfullyChanged(old, page(block("HI", "OI", 100f, 130f))))
        assertTrue(LiveRefinement.meaningfullyChanged(old, page()))
        val restyled = block("HI", "OI", 100f, 100f).apply { fontStyle = "grito" }
        assertTrue(LiveRefinement.meaningfullyChanged(old, page(restyled)))
    }

    @Test
    fun `a split balloon counts as a change`() {
        val merged = page(block("HE JUMPED. IT DOESN'T MATTER.", "ELE PULOU. NAO IMPORTA.", 100f, 100f, h = 200f))
        val split = page(
            block("HE JUMPED.", "ELE PULOU.", 100f, 100f, h = 80f),
            block("IT DOESN'T MATTER.", "NAO IMPORTA.", 100f, 220f, h = 80f),
        )
        assertTrue(LiveRefinement.meaningfullyChanged(merged, split))
    }
}
