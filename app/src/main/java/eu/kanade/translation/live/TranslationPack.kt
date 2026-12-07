package eu.kanade.translation.live

import eu.kanade.translation.model.PageTranslation
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Fork: a translated chapter as a small file anyone reading the same chapter can reuse, so it is translated
 * once and only downloaded after that (no OCR, no translation model). It holds what the reader draws: the
 * text, its translation, where it goes, the lettering style and, unless [PackFile.leve], the cleanup patches
 * (pieces of the page with the original lettering erased, needed where text sits over artwork).
 *
 * The key is the chapter (source + chapter URL) and the language pair, hashed: the same chapter from the
 * same source has the same pages, so the positions fit.
 */
internal object TranslationPack {
    const val FORMAT = "cronos-pacote"
    const val VERSION = 1

    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    data class PackFile(
        // no defaults: always written, so the file says what it is
        val formato: String,
        val versao: Int,
        /** True when the cleanup patches were left out: the reader erases with flat fills only. */
        val leve: Boolean = false,
        /** Page count of the chapter it was made from; a pack for a different page count does not fit. */
        val paginasTotal: Int,
        /** Page index (as text) -> what the reader draws on it. */
        val paginas: Map<String, PageTranslation>,
    )

    fun key(sourceId: Long, chapterUrl: String, fromLang: String, toLang: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest("$sourceId|$chapterUrl|$fromLang|$toLang".toByteArray())
            .joinToString("") { "%02x".format(it) }

    fun encode(pages: Map<String, PageTranslation>, pageCount: Int, lite: Boolean = false): ByteArray {
        val kept = if (lite) pages.mapValues { lighten(it.value) } else pages
        val text = json.encodeToString(
            PackFile(formato = FORMAT, versao = VERSION, leve = lite, paginasTotal = pageCount, paginas = kept),
        )
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text.toByteArray()) }
        return out.toByteArray()
    }

    /** The pages of a pack made for a chapter with [pageCount] pages; null when it is not one or does not fit. */
    fun decode(bytes: ByteArray, pageCount: Int): Map<String, PageTranslation>? = runCatching {
        val text = GZIPInputStream(bytes.inputStream()).use { it.readBytes() }.decodeToString()
        val pack = json.decodeFromString<PackFile>(text)
        pack.paginas.takeIf { pack.formato == FORMAT && pack.versao <= VERSION && pack.paginasTotal == pageCount }
    }.getOrNull()

    /** Without the image patches: text, positions and style only. */
    fun lighten(page: PageTranslation): PageTranslation = page.copy(
        blocks = page.blocks.map { it.copy(aotPatchBase64 = null, aotPatchRegion = null, dbnetCleanupMask = null) }
            .toMutableList(),
        serverPatches = emptyList(),
    )
}
