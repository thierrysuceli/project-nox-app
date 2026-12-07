package eu.kanade.translation.memory

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AniListGlossarySeederTest {

    @Test
    fun `title is retried without bracketed parts`() {
        assertEquals(
            listOf("Kimetsu no Yaiba (Official) [Colored]", "Kimetsu no Yaiba"),
            AniListGlossarySeeder.titleVariants("  Kimetsu no Yaiba (Official) [Colored] "),
        )
        assertEquals(listOf("Berserk"), AniListGlossarySeeder.titleVariants("Berserk"))
    }

    @Test
    fun `parses character names from the GraphQL reply`() {
        val raw = """
            {"data":{"Media":{"id":87216,"characters":{"nodes":[
              {"name":{"full":"Tanjirou Kamado","native":"竈門 炭治郎","first":"Tanjirou","last":"Kamado"}},
              {"name":{"full":"Nezuko Kamado","native":null,"first":"Nezuko","last":"Kamado"}},
              {"name":{"full":"","native":"謎"}}
            ]}}}}
        """.trimIndent()
        val names = AniListGlossarySeeder.parseAniListCharacters(raw)
        assertEquals(2, names.size)
        assertEquals("竈門 炭治郎", names[0].native)
        assertEquals("", names[1].native)
        assertTrue(AniListGlossarySeeder.parseAniListCharacters("""{"errors":[{"status":404}],"data":{"Media":null}}""").isEmpty())
    }

    @Test
    fun `japanese names map native forms and parts to romaji`() {
        val terms = AniListGlossarySeeder.aniListTerms(
            listOf(
                AniListCharacterName("Tanjirou Kamado", "竈門 炭治郎", "Tanjirou", "Kamado"),
                AniListCharacterName("Roronoa Zoro", "ロロノア・ゾロ", "Zoro", "Roronoa"),
                AniListCharacterName("Hinata Shōyō", "日向翔陽", "Shōyō", "Hinata"),
                AniListCharacterName("Nobody", ""),
            ),
            latinSource = false,
        ).map { it.src to it.dst }

        assertTrue("竈門 炭治郎" to "Tanjirou Kamado" in terms)
        assertTrue("竈門炭治郎" to "Tanjirou Kamado" in terms)
        assertTrue("竈門" to "Kamado" in terms)
        assertTrue("炭治郎" to "Tanjirou" in terms)
        assertTrue("ロロノア" to "Roronoa" in terms)
        assertTrue("ゾロ" to "Zoro" in terms)
        assertTrue("日向翔陽" to "Hinata Shoyo" in terms)
        assertFalse(terms.any { it.second == "Nobody" })
    }

    @Test
    fun `english sources keep the full name as is`() {
        val terms = AniListGlossarySeeder.aniListTerms(
            listOf(AniListCharacterName("Jinwoo Sung", "성진우", "Jinwoo", "Sung")),
            latinSource = true,
        )
        assertEquals(listOf("Jinwoo Sung" to "Jinwoo Sung"), terms.map { it.src to it.dst })
        assertTrue(terms.all { it.origin == LearnedGlossaryTerm.ORIGIN_ANILIST })
    }

    @Test
    fun `seeding is retried only after the back-off`() {
        val day = 24L * 60 * 60 * 1000
        val now = 100L * day
        assertTrue(AniListGlossarySeeder.isDue(null, now))
        assertFalse(AniListGlossarySeeder.isDue(LearnedGlossaryFile(aniListAttemptAtMs = now - 30 * day, aniListSucceeded = true), now))
        assertFalse(AniListGlossarySeeder.isDue(LearnedGlossaryFile(aniListAttemptAtMs = now - 6 * day), now))
        assertTrue(AniListGlossarySeeder.isDue(LearnedGlossaryFile(aniListAttemptAtMs = now - 7 * day), now))
        assertFalse(
            AniListGlossarySeeder.isDue(LearnedGlossaryFile(aniListAttemptAtMs = now - day / 2, aniListNetworkFailure = true), now),
        )
        assertTrue(
            AniListGlossarySeeder.isDue(LearnedGlossaryFile(aniListAttemptAtMs = now - 2 * day, aniListNetworkFailure = true), now),
        )
    }
}
