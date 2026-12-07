package eu.kanade.translation.recognizer.online

import android.content.Context
import eu.kanade.tachiyomi.network.await
import eu.kanade.translation.recognizer.OcrEngine
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.OcrImage
import eu.kanade.translation.recognizer.OcrPage
import eu.kanade.translation.recognizer.OcrPerformanceMetrics
import eu.kanade.translation.recognizer.SmartOcrEngine
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TranslationNetworkHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.translation.TranslationPreferences
import java.util.concurrent.TimeUnit

/**
 * OCR on the user's own PC (servidor-ocr/servidor.py): full-resolution PP-OCRv6 on the GPU plus a
 * speech-balloon segmentation model. When the PC is off or unreachable, pages are read on the phone
 * with the regular local engine, so translation never stops.
 */
class PcServerOcrEngine(
    private val context: Context,
    override val language: TextRecognizerLanguage,
    private val preferences: TranslationPreferences,
) : OcrEngine {
    override val type = OcrEngineType.PC_SERVER

    private val client by lazy {
        TranslationNetworkHelper.sharedClient.newBuilder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /** Through the internet tunnel the page goes up over 4G: more patience to connect and upload. */
    private val remoteClient by lazy {
        client.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }
    private var localEngine: SmartOcrEngine? = null
    private val localMutex = Mutex()

    override suspend fun recognize(image: OcrImage): OcrPage {
        if (System.currentTimeMillis() >= offlineUntilMs) {
            try {
                return withContext(Dispatchers.IO) { recognizeOnServer(image) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e // the reader closed the chapter: not a sign that the PC is off
            } catch (e: Exception) {
                PcServerConnection.forget()
                offlineUntilMs = System.currentTimeMillis() + RETRY_AFTER_MS
                logcat(LogPriority.WARN, e) { "PC OCR server unavailable; reading on the phone for ${RETRY_AFTER_MS / 1000}s" }
            }
        }
        // The phone engine is not built for parallel pages; read one at a time when falling back.
        return localMutex.withLock {
            val local = localEngine ?: SmartOcrEngine(context, language, preferences).also { localEngine = it }
            local.recognize(image)
        }
    }

    private suspend fun recognizeOnServer(image: OcrImage): OcrPage {
        val base = PcServerConnection.resolve(client, preferences) ?: error("PC OCR server not found")
        val usingKey = PcServerConnection.usingKey(preferences)
        val authorization = PcServerConnection.authorization(preferences)
        val url = "$base/ocr".toHttpUrl().newBuilder().addQueryParameter("lang", language.serverCode())
            .apply { PcServerConnection.readingDirection?.let { addQueryParameter("leitura", it) } }.build()
        val bytes = image.openInputStream().use { it.readBytes() }
        val t0 = System.nanoTime()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", authorization)
            .post(bytes.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        val http = if (PcServerConnection.isRemote(base)) remoteClient else client
        val body = http.newCall(request).await().use { res ->
            val s = res.body.string()
            if (res.code == 401 && usingKey) PcServerConnection.keyRejected(preferences)
            check(res.isSuccessful) { "PC OCR server HTTP ${res.code}: ${s.take(200)}" }
            s
        }
        val json = JSONObject(body)
        // Fork: remember the raw text of each line, so the vision model's corrections can be re-applied to the
        // refined layout (see refine) without asking it again.
        val lines = json.optJSONArray("linhas") ?: JSONArray()
        val rawTexts = (0 until lines.length()).map { lines.getJSONObject(it).optString("texto") }
        // lines the OCR was unsure about get a second reading by the vision model (one request per page)
        runCatching { LowConfidenceRereader.reread(bytes, lines, language, preferences) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        val corrections = buildMap {
            rawTexts.forEachIndexed { i, raw ->
                val now = lines.getJSONObject(i).optString("texto")
                if (raw.isNotBlank() && now != raw) put(raw, now)
            }
        }
        val ms = (System.nanoTime() - t0) / 1_000_000L
        return PcServerResponseParser.parse(json, language, corrections)
            .copy(metrics = OcrPerformanceMetrics(0L, ms, ms))
    }

    /**
     * Fork: the better layout the server finishes after answering /ocr with "layout": "pendente". Null while it
     * is still pending; throws when the server can't be reached. [corrections] come from the first answer.
     */
    suspend fun refine(refineId: String, corrections: Map<String, String> = emptyMap()): OcrPage? =
        withContext(Dispatchers.IO) {
            val base = PcServerConnection.resolve(client, preferences) ?: error("PC OCR server not found")
            val url = "$base/refino".toHttpUrl().newBuilder()
                .addPathSegment(refineId)
                .addQueryParameter("lang", language.serverCode())
                .apply { PcServerConnection.readingDirection?.let { addQueryParameter("leitura", it) } }
                .build()
            val request = Request.Builder()
                .url(url)
                .header("Authorization", PcServerConnection.authorization(preferences))
                .get()
                .build()
            val http = if (PcServerConnection.isRemote(base)) remoteClient else client
            val body = http.newCall(request).await().use { res ->
                val s = res.body.string()
                // 404: the server forgot this page (restarted) -- nothing better is coming
                if (res.code == 404) return@withContext null
                check(res.isSuccessful) { "PC OCR refine HTTP ${res.code}: ${s.take(200)}" }
                s
            }
            val json = JSONObject(body)
            if (json.optString("estado") == "pendente" || json.optString("layout") == "pendente" || !json.has("linhas")) {
                return@withContext null
            }
            PcServerResponseParser.parse(json, language, corrections).copy(layout = json.optString("layout", "pronto"))
        }

    override suspend fun releaseRescueCaches() {
        localEngine?.releaseRescueCaches()
    }

    override suspend fun release() {
        localMutex.withLock {
            localEngine?.release()
            localEngine = null
        }
    }

    private fun TextRecognizerLanguage.serverCode(): String = when (this) {
        TextRecognizerLanguage.ENGLISH -> "en"
        TextRecognizerLanguage.CHINESE -> "zh"
        TextRecognizerLanguage.JAPANESE -> "ja"
        TextRecognizerLanguage.KOREAN -> "ko"
    }

    companion object {
        private const val RETRY_AFTER_MS = 30_000L

        /** Shared by all instances: once the PC is found off, don't wait the timeout on every page. */
        @Volatile
        private var offlineUntilMs = 0L
    }
}
