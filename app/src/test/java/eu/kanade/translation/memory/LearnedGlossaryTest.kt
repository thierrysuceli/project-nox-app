package eu.kanade.translation.memory

import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.TextTranslatorLanguage
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class LearnedGlossaryTest {

    @AfterEach
    fun tearDown() {
        LearnedGlossaryStore.directoryOverride = null
        LearnedGlossaryStore.clearCacheForTests()
    }

    @Test
    fun `sanitize drops honorifics and furigana readings`() {
        val term = LearnedGlossary.sanitize(LearnedGlossaryTerm("炭治郎(たんじろう)さん", "Tanjiro-san"))
        assertEquals("炭治郎", term?.src)
        assertEquals("Tanjiro", term?.dst)
    }

    @Test
    fun `sanitize rejects lowercase latin common words but keeps proper nouns`() {
        assertNull(LearnedGlossary.sanitize(LearnedGlossaryTerm("sword", "espada")))
        assertEquals("Excalibur", LearnedGlossary.sanitize(LearnedGlossaryTerm("Excalibur", "Excalibur"))?.src)
        assertNull(LearnedGlossary.sanitize(LearnedGlossaryTerm("NOXTERM0001ZXQ", "Tanjiro")))
        assertNull(LearnedGlossary.sanitize(LearnedGlossaryTerm("!!", "Ah")))
    }

    @Test
    fun `first seen translation wins and user glossary sources are skipped`() {
        val existing = listOf(LearnedGlossaryTerm("炭治郎", "Tanjiro"))
        val merged = LearnedGlossary.merge(
            existing = existing,
            incoming = listOf(
                LearnedGlossaryTerm("炭治郎", "Tanjirou"),
                LearnedGlossaryTerm("禰豆子", "Nezuko"),
                LearnedGlossaryTerm("鬼殺隊", "Demon Slayer Corps"),
            ),
            userSourceKeys = setOf("鬼殺隊"),
        )
        assertEquals(listOf("炭治郎" to "Tanjiro", "禰豆子" to "Nezuko"), merged.map { it.src to it.dst })
    }

    @Test
    fun `store never grows past the cap`() {
        val existing = (1..299).map { LearnedGlossaryTerm("Name$it", "Name$it") }
        val merged = LearnedGlossary.merge(
            existing = existing,
            incoming = (1..5).map { LearnedGlossaryTerm("Other$it", "Other$it") },
        )
        assertEquals(LearnedGlossary.MAX_TERMS_PER_MANGA, merged.size)
        assertEquals("Other1", merged.last().src)
    }

    @Test
    fun `only terms present in the text reach the prompt`() {
        val terms = listOf(
            LearnedGlossaryTerm("竈門 炭治郎", "Tanjirou Kamado"),
            LearnedGlossaryTerm("禰豆子", "Nezuko"),
            LearnedGlossaryTerm("Shadow Monarch", "Monarca das Sombras"),
        )
        val relevant = LearnedGlossary.relevant(terms, "炭治郎！ 逃げろ！")
        assertEquals(listOf("竈門 炭治郎"), relevant.map { it.src })
        assertEquals(listOf("竈門 炭治郎"), LearnedGlossary.relevant(terms, "竈門炭治郎です").map { it.src })
        assertTrue(LearnedGlossary.relevant(terms, "The MONARCH rises", userSourceKeys = setOf("shadow monarch")).isEmpty())
    }

    @Test
    fun `glossary instructions add learned terms after the user glossary and never shadow it`() {
        val user = listOf(
            TranslationMemoryEntry("禰豆子", "Nezuko-chan", TranslationMemoryEntryType.NAME, isProtected = true),
        )
        val learned = listOf(
            LearnedGlossaryTerm("禰豆子", "Nezuko"),
            LearnedGlossaryTerm("炭治郎", "Tanjiro"),
        )
        val instructions = TranslationGlossary.instructions(user, "炭治郎と禰豆子", learned)
        assertTrue(instructions.contains("禰豆子 => Nezuko-chan"))
        assertTrue(instructions.contains("炭治郎 => Tanjiro"))
        assertFalse(instructions.contains("禰豆子 => Nezuko\n"))

        val learnedOnly = TranslationGlossary.instructions(emptyList(), "炭治郎", learned)
        assertTrue(learnedOnly.startsWith("Known names and terms"))
        assertEquals("", TranslationGlossary.instructions(emptyList(), "nothing here", learned))
    }

    @Test
    fun `learned terms persist per manga and language pair`(@TempDir dir: File) {
        LearnedGlossaryStore.directoryOverride = dir
        val context = ComicTranslationContext(mangaTitle = "Kimetsu no Yaiba", chapterName = "1")
        LearnedGlossaryStore.learn(
            context,
            TextRecognizerLanguage.JAPANESE,
            TextTranslatorLanguage.PORTUGUESE,
            listOf(LearnedGlossaryTerm("炭治郎", "Tanjiro")),
        )
        LearnedGlossaryStore.learn(
            context,
            TextRecognizerLanguage.JAPANESE,
            TextTranslatorLanguage.PORTUGUESE,
            listOf(LearnedGlossaryTerm("炭治郎", "Tanjirou"), LearnedGlossaryTerm("善逸", "Zenitsu")),
        )
        LearnedGlossaryStore.clearCacheForTests()

        val terms = LearnedGlossaryStore.terms("Kimetsu no Yaiba", TextRecognizerLanguage.JAPANESE, TextTranslatorLanguage.PORTUGUESE)
        assertEquals(listOf("炭治郎" to "Tanjiro", "善逸" to "Zenitsu"), terms.map { it.src to it.dst })
        assertTrue(
            LearnedGlossaryStore.terms("Kimetsu no Yaiba", TextRecognizerLanguage.KOREAN, TextTranslatorLanguage.PORTUGUESE)
                .isEmpty(),
        )
    }
}
