package eu.kanade.translation.memory

import android.app.Application
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.TextTranslatorLanguage
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Fork: one name or recurring term learned automatically for a manga (from the LLM's `__terms__` output or
 * from AniList). Kept apart from the user's glossary ([TranslationMemory]): learning never changes a user
 * entry and never bumps the glossary revision that invalidates [TranslationCache].
 */
@Serializable
data class LearnedGlossaryTerm(
    val src: String,
    val dst: String,
    val origin: String = ORIGIN_LLM,
) {
    companion object {
        const val ORIGIN_LLM = "llm"
        const val ORIGIN_ANILIST = "anilist"
    }
}

@Serializable
internal data class LearnedGlossaryFile(
    val mangaTitle: String = "",
    val sourceLanguage: String = "",
    val targetLanguage: String = "",
    val terms: List<LearnedGlossaryTerm> = emptyList(),
    /** Last AniList seeding attempt (epoch ms); 0 = never tried. */
    val aniListAttemptAtMs: Long = 0L,
    val aniListSucceeded: Boolean = false,
    /** A network error (offline, timeout): retried sooner than a definite "not found". */
    val aniListNetworkFailure: Boolean = false,
)

/** Pure rules of the learned glossary (sanitizing, first-seen-wins merge, cap, prompt relevance). */
internal object LearnedGlossary {
    const val MAX_TERMS_PER_MANGA = 300
    const val MAX_NEW_TERMS_PER_RESPONSE = 20
    const val MAX_PROMPT_TERMS = 60
    private const val MAX_SRC_LENGTH = 40
    private const val MAX_DST_LENGTH = 60

    // A furigana reading the OCR appended after kanji: 宇宙(そら), 炭治郎（たんじろう）.
    private val FURIGANA_REGEX = Regex("""[(（][\u3040-\u30FF]+[)）]""")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val WORD_SPLIT_REGEX = Regex("[^\\p{L}\\p{N}]+")
    private val SRC_HONORIFIC_SUFFIXES = listOf("さん", "くん", "ちゃん", "さま", "様", "先輩", "殿", "せんぱい")
    private val DST_HONORIFIC_REGEX = Regex("""(?i)-(san|kun|chan|sama|senpai|sensei|dono|shi)$""")
    private val QUOTES = charArrayOf('"', '\'', '“', '”', '「', '」', '『', '』', '«', '»')

    /** Cleans one term, or returns null when it cannot be a useful glossary entry. */
    fun sanitize(term: LearnedGlossaryTerm): LearnedGlossaryTerm? {
        var src = cleanText(term.src.replace(FURIGANA_REGEX, ""))
        var dst = cleanText(term.dst)
        if (src.isEmpty() || dst.isEmpty()) return null

        // Honorifics are not part of a name ("炭治郎さん" / "Tanjiro-san" -> "炭治郎" / "Tanjiro").
        SRC_HONORIFIC_SUFFIXES.firstOrNull { src.endsWith(it) && src.length - it.length >= 2 }?.let {
            src = src.removeSuffix(it).trim()
        }
        dst = dst.replace(DST_HONORIFIC_REGEX, "").trim()

        if (src.isEmpty() || dst.isEmpty()) return null
        if (src.length > MAX_SRC_LENGTH || dst.length > MAX_DST_LENGTH) return null
        if (src.contains('\n') || dst.contains('\n')) return null
        if (src.contains("NOXTERM", ignoreCase = true) || dst.contains("NOXTERM", ignoreCase = true)) return null
        if (src.none(Char::isLetter) || dst.none(Char::isLetter)) return null
        // Latin-script terms must look like proper nouns: an all-lowercase word is a common word.
        if (src.all { !it.isLetter() || it.code < 0x0250 } && src.none(Char::isUpperCase)) return null
        return term.copy(src = src, dst = dst)
    }

    fun key(source: String): String = cleanText(source).lowercase()

    /**
     * Adds [incoming] to [existing]: the first translation seen for a source wins, sources the user already
     * has in their own glossary are skipped, and the list never grows past [cap].
     */
    fun merge(
        existing: List<LearnedGlossaryTerm>,
        incoming: List<LearnedGlossaryTerm>,
        userSourceKeys: Set<String> = emptySet(),
        cap: Int = MAX_TERMS_PER_MANGA,
        maxNew: Int = Int.MAX_VALUE,
    ): List<LearnedGlossaryTerm> {
        if (incoming.isEmpty() || existing.size >= cap) return existing
        val seen = existing.mapTo(HashSet()) { key(it.src) }
        val result = existing.toMutableList()
        var added = 0
        for (raw in incoming) {
            if (result.size >= cap || added >= maxNew) break
            val term = sanitize(raw) ?: continue
            val termKey = key(term.src)
            if (termKey in userSourceKeys || !seen.add(termKey)) continue
            result += term
            added++
        }
        return result
    }

    /** Terms that occur in [text] (or the first ones when [text] is null), excluding user glossary sources. */
    fun relevant(
        terms: List<LearnedGlossaryTerm>,
        text: String?,
        userSourceKeys: Set<String> = emptySet(),
        limit: Int = MAX_PROMPT_TERMS,
    ): List<LearnedGlossaryTerm> {
        val candidates = terms.asSequence().filter { key(it.src) !in userSourceKeys }
        if (text == null) return candidates.take(limit).toList()
        if (text.isBlank()) return emptyList()
        val compactText = text.replace(WHITESPACE_REGEX, "")
        return candidates.filter { isRelevant(it.src, text, compactText) }.take(limit).toList()
    }

    private fun isRelevant(source: String, text: String, compactText: String): Boolean {
        val clean = source.trim()
        if (clean.isEmpty()) return false
        if (text.contains(clean, ignoreCase = true)) return true
        val compact = clean.replace(WHITESPACE_REGEX, "")
        if (compact.length >= 2 && compactText.contains(compact, ignoreCase = true)) return true
        return WORD_SPLIT_REGEX.split(clean).any { token ->
            val minLength = if (token.any(::isCjkOrKana)) 2 else 3
            token.length >= minLength && text.contains(token, ignoreCase = true)
        }
    }

    internal fun isCjkOrKana(ch: Char): Boolean = ch in '\u3040'..'\u30FF' || ch in '\u3400'..'\u4DBF' ||
        ch in '\u4E00'..'\u9FFF' || ch in '\uF900'..'\uFAFF' || ch in '\uAC00'..'\uD7AF' ||
        ch in '\u1100'..'\u11FF'

    private fun cleanText(text: String): String = text
        .replace(WHITESPACE_REGEX, " ")
        .trim()
        .trim(*QUOTES)
        .trim()
}

/**
 * Fork: per-manga (and per language pair) store of [LearnedGlossaryTerm]s, one small JSON file each under
 * `files/translation_learned_glossary/`. Every call is best effort: storage errors never fail a translation.
 */
internal object LearnedGlossaryStore {
    private const val DIRECTORY_NAME = "translation_learned_glossary"
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val cache = ConcurrentHashMap<String, LearnedGlossaryFile>()
    private val lock = Any()

    /** Tests point this at a temporary folder. */
    @Volatile
    internal var directoryOverride: File? = null

    private fun directory(): File? = directoryOverride ?: runCatching {
        File(Injekt.get<Application>().filesDir, DIRECTORY_NAME)
    }.getOrNull()

    internal fun scopeKey(mangaTitle: String, sourceLanguage: String, targetLanguage: String): String? {
        val mangaKey = TranslationMemory.normalizeMangaKey(mangaTitle)
        if (mangaKey.isEmpty()) return null
        return sha256("$mangaKey|$sourceLanguage|$targetLanguage")
    }

    fun terms(
        mangaTitle: String,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
    ): List<LearnedGlossaryTerm> = runCatching {
        load(mangaTitle, fromLang.code, toLang.code)?.terms.orEmpty()
    }.getOrDefault(emptyList())

    /** Learns terms returned by the LLM (`__terms__`). Never overwrites earlier terms or user entries. */
    fun learn(
        context: ComicTranslationContext,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        incoming: List<LearnedGlossaryTerm>,
        maxNew: Int = LearnedGlossary.MAX_NEW_TERMS_PER_RESPONSE,
    ) {
        if (incoming.isEmpty()) return
        runCatching {
            val userKeys = userSourceKeys(context)
            update(context.mangaTitle, fromLang.code, toLang.code) { file ->
                val merged = LearnedGlossary.merge(file.terms, incoming, userKeys, maxNew = maxNew)
                if (merged.size == file.terms.size) file else file.copy(terms = merged)
            }
        }
    }

    internal fun state(mangaTitle: String, sourceLanguage: String, targetLanguage: String): LearnedGlossaryFile? =
        runCatching { load(mangaTitle, sourceLanguage, targetLanguage) }.getOrNull()

    internal fun update(
        mangaTitle: String,
        sourceLanguage: String,
        targetLanguage: String,
        mutation: (LearnedGlossaryFile) -> LearnedGlossaryFile,
    ) {
        val key = scopeKey(mangaTitle, sourceLanguage, targetLanguage) ?: return
        val dir = directory() ?: return
        synchronized(lock) {
            val current = loadLocked(key, dir) ?: LearnedGlossaryFile(
                mangaTitle = mangaTitle.trim(),
                sourceLanguage = sourceLanguage,
                targetLanguage = targetLanguage,
            )
            val next = mutation(current)
            if (next == current) return
            cache[key] = next
            write(File(dir, "$key.json"), next)
        }
    }

    private fun load(mangaTitle: String, sourceLanguage: String, targetLanguage: String): LearnedGlossaryFile? {
        val key = scopeKey(mangaTitle, sourceLanguage, targetLanguage) ?: return null
        cache[key]?.let { return it }
        val dir = directory() ?: return null
        return synchronized(lock) { loadLocked(key, dir) }
    }

    private fun loadLocked(key: String, dir: File): LearnedGlossaryFile? {
        cache[key]?.let { return it }
        val file = File(dir, "$key.json")
        if (!file.isFile) return null
        val decoded = runCatching { json.decodeFromString(LearnedGlossaryFile.serializer(), file.readText()) }
            .getOrNull() ?: return null
        cache[key] = decoded
        return decoded
    }

    private fun write(file: File, content: LearnedGlossaryFile) {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.encodeToString(LearnedGlossaryFile.serializer(), content))
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) {
                    file.writeText(tmp.readText())
                    tmp.delete()
                }
            }
        }
    }

    /** Normalized sources of the user's own glossary for this manga (never shadowed by learned terms). */
    fun userSourceKeys(context: ComicTranslationContext): Set<String> = runCatching {
        TranslationMemory.glossaryEntries(context).mapTo(HashSet()) { LearnedGlossary.key(it.source) }
    }.getOrDefault(emptySet())

    internal fun clearCacheForTests() = cache.clear()

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray())
        .joinToString("") { byte -> "%02x".format(byte) }
}
