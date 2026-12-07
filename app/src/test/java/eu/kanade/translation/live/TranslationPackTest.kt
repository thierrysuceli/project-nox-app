package eu.kanade.translation.live

import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TranslationPackTest {

    private fun block(text: String, patch: String? = "iVBORw0KGgo=") = TranslationBlock(
        text = text,
        translation = "tradução de $text",
        width = 120f,
        height = 40f,
        x = 10f,
        y = 20f,
        symHeight = 12f,
        symWidth = 8f,
        angle = 0f,
        aotPatchBase64 = patch,
        aotPatchRegion = patch?.let { TranslationRegion(10f, 20f, 120f, 40f) },
        fontStyle = "grito",
        serverBalloon = 2,
    )

    private val pages = mapOf(
        "0" to PageTranslation(mutableListOf(block("HELLO")), 800f, 1200f),
        "1" to PageTranslation(),
        "3" to PageTranslation(mutableListOf(block("WHERE ARE YOU GOING?"), block("...", patch = null)), 800f, 1200f),
    )

    @Test
    fun `a pack comes back as the same pages`() {
        val bytes = TranslationPack.encode(pages, pageCount = 5)
        assertEquals(pages, TranslationPack.decode(bytes, pageCount = 5))
    }

    @Test
    fun `the file always says what it is`() {
        val text = java.util.zip.GZIPInputStream(TranslationPack.encode(pages, pageCount = 5).inputStream())
            .use { it.readBytes() }.decodeToString()
        assertTrue(text.contains("\"formato\":\"cronos-pacote\""))
        assertTrue(text.contains("\"versao\":1"))
    }

    @Test
    fun `a pack made for another page count does not fit`() {
        val bytes = TranslationPack.encode(pages, pageCount = 5)
        assertNull(TranslationPack.decode(bytes, pageCount = 6))
    }

    @Test
    fun `garbage is not a pack`() {
        assertNull(TranslationPack.decode("not a pack".toByteArray(), pageCount = 5))
    }

    @Test
    fun `the light pack keeps the text and the style but no images`() {
        val lite = TranslationPack.decode(TranslationPack.encode(pages, pageCount = 5, lite = true), pageCount = 5)!!
        val block = lite.getValue("3").blocks.first()
        assertEquals("tradução de WHERE ARE YOU GOING?", block.translation)
        assertEquals("grito", block.fontStyle)
        assertEquals(2, block.serverBalloon)
        assertTrue(lite.values.flatMap { it.blocks }.all { it.aotPatchBase64 == null && it.aotPatchRegion == null })
    }

    @Test
    fun `the key depends on the chapter and on the languages`() {
        val key = TranslationPack.key(123L, "/chapter/1", "ENGLISH", "PORTUGUESE")
        assertEquals(64, key.length)
        assertEquals(key, TranslationPack.key(123L, "/chapter/1", "ENGLISH", "PORTUGUESE"))
        assertNotEquals(key, TranslationPack.key(123L, "/chapter/2", "ENGLISH", "PORTUGUESE"))
        assertNotEquals(key, TranslationPack.key(123L, "/chapter/1", "ENGLISH", "SPANISH"))
        assertNotEquals(key, TranslationPack.key(124L, "/chapter/1", "ENGLISH", "PORTUGUESE"))
    }
}
