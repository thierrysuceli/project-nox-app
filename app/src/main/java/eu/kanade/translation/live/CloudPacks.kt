package eu.kanade.translation.live

import android.content.Context
import eu.kanade.tachiyomi.network.await
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TranslationNetworkHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** Fork: where a live translation of a chapter is kept on the phone. */
internal object LiveTranslationCache {
    const val DIR = "nox_live_translations"

    fun file(context: Context, chapterId: Long, from: TextRecognizerLanguage, to: TextTranslatorLanguage): File =
        File(context.cacheDir, "$DIR/$chapterId-${from.name}-${to.name}.json")

    /** The chapter's page count, written next to its translation (a pack records it). */
    fun pageCountFile(json: File): File = File(json.path.removeSuffix(".json") + ".total")

    /** A pack picked in the cloud dialog, swapped in when the chapter opens (its page count is known then). */
    fun chosenPackFile(json: File): File = File(json.path.removeSuffix(".json") + ".escolhido.gz")

    /** Asked from the cloud dialog: translate every page of this chapter the next time it opens. */
    fun wholeChapterFile(json: File): File = File(json.path.removeSuffix(".json") + ".inteiro")

    fun read(json: File): Map<String, PageTranslation>? = runCatching {
        Json.decodeFromString<Map<String, PageTranslation>>(json.readText())
    }.getOrNull()
}

/**
 * Fork: translation packs in the cloud (cronos-nuvem: a small API on Vercel in front of Supabase). Anyone can
 * share the translation of a chapter they read; several people may share the same chapter, each under a
 * nickname, and the reader picks whose to use. Only the phone that shared a version can remove it.
 */
object CloudPacks {
    data class Keys(val chapter: String, val work: String, val from: TextRecognizerLanguage, val to: TextTranslatorLanguage)

    data class Version(
        val id: String,
        val nickname: String,
        val pages: Int,
        val pageCount: Int,
        val bytes: Int,
        val created: String,
        val mine: Boolean,
    )

    class CloudException(message: String) : Exception(message)

    private val preferences by lazy { Injekt.get<TranslationPreferences>() }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val client by lazy {
        TranslationNetworkHelper.sharedClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    fun configured(): Boolean =
        preferences.cloudPacksUrl().get().isNotBlank() && preferences.cloudPacksPassword().get().isNotBlank()

    fun keysFor(manga: Manga, chapterUrl: String): Keys {
        val source = Injekt.get<SourceManager>().get(manga.source)
        val from = TextRecognizerLanguage.fromPref(preferences.translateFromLanguage(), source?.lang)
        val to = TextTranslatorLanguage.fromPref(preferences.translateToLanguage())
        return Keys(
            chapter = TranslationPack.key(manga.source, chapterUrl, from.name, to.name),
            work = TranslationPack.key(manga.source, "obra:${manga.url}", from.name, to.name),
            from = from,
            to = to,
        )
    }

    // ---- which chapters of a work have packs (for the chapter list) ----

    private class Index(val flow: MutableStateFlow<Map<String, Int>>, @Volatile var fetchedAt: Long)

    private val indexes = ConcurrentHashMap<String, Index>()

    /** Chapter key -> number of versions in the cloud, refreshed at most once a minute per work. */
    fun index(workKey: String): StateFlow<Map<String, Int>> {
        val index = indexes.getOrPut(workKey) { Index(MutableStateFlow(emptyMap()), 0L) }
        refresh(workKey, index, force = false)
        return index.flow
    }

    fun invalidate(workKey: String) {
        indexes[workKey]?.let { refresh(workKey, it, force = true) }
    }

    private fun refresh(workKey: String, index: Index, force: Boolean) {
        val now = System.currentTimeMillis()
        if (!configured() || (!force && now - index.fetchedAt < INDEX_TTL_MS)) return
        index.fetchedAt = now
        scope.launch {
            runCatching {
                val body = call(request(url("obra").addQueryParameter("chave", workKey).build()).get().build())
                val chapters = JSONObject(body.decodeToString()).optJSONObject("capitulos") ?: JSONObject()
                chapters.keys().asSequence().associateWith { chapters.optInt(it) }
            }.onSuccess { index.flow.value = it }.onFailure { index.fetchedAt = 0L }
        }
    }

    // ---- one chapter ----

    suspend fun versions(chapterKey: String): List<Version> {
        val body = call(request(url("versoes").addQueryParameter("capitulo", chapterKey).build()).get().build())
        val list = JSONObject(body.decodeToString()).optJSONArray("versoes") ?: return emptyList()
        return (0 until list.length()).map { i ->
            val v = list.getJSONObject(i)
            Version(
                id = v.getString("id"),
                nickname = v.optString("apelido"),
                pages = v.optInt("paginas"),
                pageCount = v.optInt("paginasTotal"),
                bytes = v.optInt("bytes"),
                created = v.optString("criado"),
                mine = v.optBoolean("minha"),
            )
        }
    }

    suspend fun download(id: String): ByteArray =
        call(request(url("pacote").addQueryParameter("id", id).build()).get().build())

    /** The best version for a chapter (most pages, then newest), as a pack; null when there is none. */
    suspend fun downloadBest(chapterKey: String): ByteArray? {
        val best = versions(chapterKey).firstOrNull() ?: return null
        return download(best.id)
    }

    /** Shares this phone's translation of the chapter (replacing what this phone shared before). */
    suspend fun upload(keys: Keys, translation: File) {
        val nickname = preferences.cloudPacksNickname().get().trim()
        if (nickname.isEmpty()) throw CloudException("Escolha um apelido antes de compartilhar")
        val pages = LiveTranslationCache.read(translation) ?: throw CloudException("Nenhuma tradução deste capítulo no aparelho")
        val pageCount = LiveTranslationCache.pageCountFile(translation).takeIf { it.exists() }?.readText()?.trim()?.toIntOrNull()
            ?: throw CloudException("Abra o capítulo traduzido uma vez antes de compartilhar")
        val translated = pages.count { it.value.blocks.isNotEmpty() }
        if (translated == 0) throw CloudException("Este capítulo ainda não tem páginas traduzidas")
        // patches as WebP (a tenth of the PNG), a bit blurrier if a long chapter is still too big. Never without
        // them: some text is only erased by its patch, and the original would show through.
        val pack = withContext(Dispatchers.Default) {
            listOf(PackImages.QUALITY, PackImages.QUALITY_SMALLER).firstNotNullOfOrNull { quality ->
                TranslationPack.encode(PackImages.shrink(pages, quality), pageCount).takeIf { it.size <= MAX_PACK_BYTES }
            }
        } ?: throw CloudException("Este capítulo é grande demais para a nuvem (limite de 4 MB)")
        val target = url("pacote")
            .addQueryParameter("capitulo", keys.chapter)
            .addQueryParameter("obra", keys.work)
            .addQueryParameter("apelido", nickname)
            .addQueryParameter("paginas", pages.size.toString())
            .addQueryParameter("total", pageCount.toString())
            .build()
        call(request(target).post(pack.toRequestBody("application/gzip".toMediaType())).build())
        invalidate(keys.work)
    }

    suspend fun remove(keys: Keys, id: String) {
        call(request(url("pacote").addQueryParameter("id", id).build()).delete().build())
        invalidate(keys.work)
    }

    /** The cloud takes up to 4 MB a pack (the server's limit), with room left for the request itself. */
    private const val MAX_PACK_BYTES = 3_900_000

    // ---- http ----

    private fun url(route: String): HttpUrl.Builder {
        val raw = preferences.cloudPacksUrl().get().trim().trimEnd('/')
        val base = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else "https://$raw"
        return "$base/api/$route".toHttpUrl().newBuilder()
    }

    private fun authorToken(): String {
        val saved = preferences.cloudPacksAuthorToken().get()
        if (saved.length >= 16) return saved
        return UUID.randomUUID().toString().also { preferences.cloudPacksAuthorToken().set(it) }
    }

    private fun request(url: HttpUrl): Request.Builder = Request.Builder()
        .url(url)
        .header("Authorization", "Bearer ${preferences.cloudPacksPassword().get().trim()}")
        .header("X-Cronos-Autor", authorToken())

    private suspend fun call(request: Request): ByteArray = withContext(Dispatchers.IO) {
        if (!configured()) throw CloudException("Configure a nuvem em Configurações → Tradução")
        client.newCall(request).await().use { res ->
            val body = res.body.bytes()
            when {
                res.isSuccessful -> body
                res.code == 401 -> throw CloudException("Senha da nuvem errada")
                else -> {
                    val message = runCatching { JSONObject(body.decodeToString()).optString("erro") }.getOrNull()
                    throw CloudException(message?.takeIf { it.isNotBlank() } ?: "A nuvem respondeu ${res.code}")
                }
            }
        }
    }

    private const val INDEX_TTL_MS = 60_000L
}
