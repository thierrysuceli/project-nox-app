package eu.kanade.translation.translator

import eu.kanade.translation.recognizer.TextRecognizerLanguage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ComicTranslationTermsTest {

    @Test
    fun `terms key is extracted and stripped from the page map`() {
        val response = """
            ```json
            {"001.jpg": ["Oi, Tanjiro!", "Vamos."], "__terms__": [{"src": "炭治郎", "dst": "Tanjiro"}]}
            ```
        """.trimIndent()
        val parsed = parseComicTranslationResponseWithTerms(response)

        assertFalse(parsed.pages.has(LEARNED_TERMS_KEY))
        assertEquals(1, parsed.pages.length())
        assertEquals(listOf("炭治郎" to "Tanjiro"), parsed.terms.map { it.src to it.dst })
        assertEquals(
            listOf("Oi, Tanjiro!", "Vamos."),
            extractAlignedPageTranslations(parsed.pages, "001.jpg", 2, hasSubsequentReturnedPages = false),
        )
    }

    @Test
    fun `plain parser never exposes the terms key as a page`() {
        val parsed = parseComicTranslationResponse(
            """{"__terms__": [{"src": "A", "dst": "B"}], "001.jpg": ["x"]}""",
        )
        assertFalse(parsed.has(LEARNED_TERMS_KEY))
        assertTrue(parsed.has("001.jpg"))
    }

    @Test
    fun `truncated reply keeps pages and complete terms but no fake page`() {
        val truncated = """{"__terms__": [{"src": "Sung Jinwoo", "dst": "Sung Jinwoo"}], "001.jpg": ["Oi", "Tchau"], "002.jpg": ["Que"""
        val parsed = parseComicTranslationResponseWithTerms(truncated)

        assertFalse(parsed.pages.has(LEARNED_TERMS_KEY))
        assertEquals(2, parsed.pages.getJSONArray("001.jpg").length())
        assertEquals(listOf("Sung Jinwoo" to "Sung Jinwoo"), parsed.terms.map { it.src to it.dst })
    }

    @Test
    fun `terms given as an object map are tolerated`() {
        val parsed = parseComicTranslationResponseWithTerms(
            """{"001.jpg": ["Oi"], "__terms__": {"禰豆子": "Nezuko"}}""",
        )
        assertEquals(listOf("禰豆子" to "Nezuko"), parsed.terms.map { it.src to it.dst })
    }

    @Test
    fun `reply without terms has none`() {
        val parsed = parseComicTranslationResponseWithTerms("""{"001.jpg": ["Oi"]}""")
        assertTrue(parsed.terms.isEmpty())
        assertEquals(1, parsed.pages.length())
    }

    @Test
    fun `prompt explains furigana and the optional terms key`() {
        val prompt = buildComicTranslationPrompt(TextRecognizerLanguage.JAPANESE, TextTranslatorLanguage.PORTUGUESE)
        assertTrue(prompt.contains("宇宙(そら)"))
        assertTrue(prompt.contains("never output the parentheses or the reading itself"))
        assertTrue(prompt.contains("\"__terms__\""))
        assertTrue(prompt.contains("Hepburn without macrons"))
        assertTrue(prompt.contains("NEVER output bare \"\" or {}"))
    }
}
