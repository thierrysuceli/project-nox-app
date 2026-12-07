package eu.kanade.translation.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TranslationPageFontNormalizerTest {

    @Test
    fun `balloons close to the page median share it and outliers keep their own size`() {
        val small = balloon(symHeight = 20f)
        val median = balloon(symHeight = 22f)
        val near = balloon(symHeight = 25f)
        val shout = balloon(symHeight = 34f)
        val blocks = listOf(small, median, near, shout)

        TranslationPageFontNormalizer.normalize(blocks)

        // median of 20, 22, 25, 34 = 23.5; 20/23.5 = 0.85 (in), 34/23.5 = 1.45 (out)
        assertEquals(23.5f, small.pageFontSymHeight)
        assertEquals(23.5f, median.pageFontSymHeight)
        assertEquals(23.5f, near.pageFontSymHeight)
        assertNull(shout.pageFontSymHeight)
        assertEquals(34f, shout.fontSourceSymHeight())
        assertEquals(23.5f, small.fontSourceSymHeight())
        // the OCR metrics used by cleanup, inpainting and the recovery policy are untouched
        assertEquals(20f, small.symHeight)
    }

    @Test
    fun `sfx, captions and blocks outside balloons are ignored`() {
        val a = balloon(symHeight = 20f)
        val sfx = balloon(symHeight = 21f).apply { regionType = TranslationBlock.REGION_TYPE_SFX }
        val caption = balloon(symHeight = 21f).apply { captionOnly = true }
        val art = balloon(symHeight = 21f).apply { balloonDetected = false }

        TranslationPageFontNormalizer.normalize(listOf(a, sfx, caption, art))

        // a single eligible balloon: nothing to align with
        listOf(a, sfx, caption, art).forEach { assertNull(it.pageFontSymHeight) }
    }

    @Test
    fun `stale values are cleared when the page is normalized again`() {
        val a = balloon(symHeight = 20f).apply { pageFontSymHeight = 99f }
        TranslationPageFontNormalizer.normalize(listOf(a))
        assertNull(a.pageFontSymHeight)
    }

    @Test
    fun `median of even and odd lists`() {
        assertEquals(2f, TranslationPageFontNormalizer.median(listOf(3f, 1f, 2f)))
        assertEquals(2.5f, TranslationPageFontNormalizer.median(listOf(4f, 1f, 2f, 3f)))
    }

    private fun balloon(symHeight: Float) = TranslationBlock(
        text = "Hello there",
        translation = "Olá",
        width = 200f,
        height = symHeight * 1.4f,
        x = 10f,
        y = 10f,
        symHeight = symHeight,
        symWidth = 10f,
        angle = 0f,
        balloonDetected = true,
    )
}
