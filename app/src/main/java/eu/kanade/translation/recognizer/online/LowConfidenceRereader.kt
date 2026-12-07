package eu.kanade.translation.recognizer.online

import android.graphics.Bitmap
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.util.Base64
import eu.kanade.tachiyomi.network.await
import eu.kanade.translation.api.ApiCredentialsStore
import eu.kanade.translation.api.ApiProviderMetadata
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TranslationNetworkHelper
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.translation.TranslationPreferences
import java.io.ByteArrayOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Fork: second reading of the lines the PC OCR was unsure about (stylized lettering, outlined SFX-like
 * dialogue). Only those lines are cropped and sent together, in one request, to the vision model of the
 * user's OpenAI-compatible translator profile, which returns the corrected text. Any failure or timeout
 * keeps the original OCR text: this never blocks or breaks reading.
 */
internal object LowConfidenceRereader {
    private const val MAX_CONFIDENCE = 0.85
    private const val MAX_LINES = 12
    private const val TIMEOUT_MS = 15_000L
    private const val MIN_SIDE_PX = 40
    private const val MAX_SIDE_PX = 768

    private class Candidate(val line: JSONObject, val rect: Rect, val guess: String)

    /** Replaces "texto" (and raises "confianca") of the doubtful lines in [lines], in place. */
    suspend fun reread(
        bytes: ByteArray,
        lines: JSONArray,
        language: TextRecognizerLanguage,
        preferences: TranslationPreferences,
    ) {
        val candidates = (0 until lines.length()).mapNotNull { i ->
            val line = lines.getJSONObject(i)
            val text = line.optString("texto").trim()
            val conf = line.optDouble("confianca", 1.0)
            if (conf >= MAX_CONFIDENCE || text.count(Char::isLetter) < 2) return@mapNotNull null
            val pts = line.optJSONArray("caixa") ?: return@mapNotNull null
            val xs = (0 until pts.length()).map { pts.getJSONArray(it).getDouble(0) }
            val ys = (0 until pts.length()).map { pts.getJSONArray(it).getDouble(1) }
            if (xs.isEmpty()) return@mapNotNull null
            val rect = Rect(xs.min().toInt(), ys.min().toInt(), xs.max().roundToInt(), ys.max().roundToInt())
            if (rect.width() < 4 || rect.height() < 4) return@mapNotNull null
            Candidate(line, rect, text)
        }.sortedBy { it.line.optDouble("confianca", 1.0) }.take(MAX_LINES)
        if (candidates.isEmpty()) return

        val profile = ApiCredentialsStore.resolveOrderedCredentials(
            preferences = preferences,
            providerId = ApiProviderMetadata.PROVIDER_TRANS_CUSTOM_OPENAI,
            legacyKey = preferences.customOpenAiApiKey().get(),
            legacyEndpoint = preferences.customOpenAiEndpoint().get(),
            legacyModel = preferences.customOpenAiModel().get(),
        ).firstOrNull { ApiCredentialsStore.sanitizeSecret(it.apiKey).isNotEmpty() } ?: return

        val crops = runCatching { crop(bytes, candidates) }.getOrNull() ?: return
        val answers = withTimeoutOrNull(TIMEOUT_MS) {
            runCatching { ask(profile.endpoint, profile.model, profile.apiKey, language, candidates, crops) }
                .onFailure { logcat(LogPriority.WARN) { "Second OCR reading failed: ${it.javaClass.simpleName}" } }
                .getOrNull()
        } ?: return

        var changed = 0
        candidates.forEachIndexed { i, c ->
            val new = answers.getOrNull(i)?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
            if (new.isEmpty() || new == c.guess) return@forEachIndexed
            // a reading wildly longer/shorter than the box is a hallucination, not a correction
            val ratio = new.length.toFloat() / c.guess.length.coerceAtLeast(1)
            if (ratio !in 0.4f..2.5f) return@forEachIndexed
            c.line.put("texto", new)
            c.line.put("confianca", max(c.line.optDouble("confianca", 0.0), 0.9))
            changed++
        }
        logcat { "Second OCR reading: ${candidates.size} doubtful lines, $changed corrected" }
    }

    @Suppress("DEPRECATION")
    private fun crop(bytes: ByteArray, candidates: List<Candidate>): List<String> {
        val decoder = BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
            ?: error("cannot decode page")
        try {
            return candidates.map { c ->
                val r = c.rect
                val pad = max(4, (0.3f * min(r.width(), r.height())).roundToInt())
                val area = Rect(
                    max(0, r.left - pad),
                    max(0, r.top - pad),
                    min(decoder.width, r.right + pad),
                    min(decoder.height, r.bottom + pad),
                )
                val bmp = decoder.decodeRegion(area, null)
                val small = min(bmp.width, bmp.height).toFloat()
                val big = max(bmp.width, bmp.height).toFloat()
                val scale = when {
                    small < MIN_SIDE_PX -> min(MIN_SIDE_PX / small, MAX_SIDE_PX / big)
                    big > MAX_SIDE_PX -> MAX_SIDE_PX / big
                    else -> 1f
                }
                val out = if (scale != 1f) {
                    Bitmap.createScaledBitmap(
                        bmp,
                        (bmp.width * scale).roundToInt().coerceAtLeast(1),
                        (bmp.height * scale).roundToInt().coerceAtLeast(1),
                        true,
                    ).also { bmp.recycle() }
                } else {
                    bmp
                }
                val stream = ByteArrayOutputStream()
                out.compress(Bitmap.CompressFormat.JPEG, 90, stream)
                out.recycle()
                Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
            }
        } finally {
            decoder.recycle()
        }
    }

    private suspend fun ask(
        rawEndpoint: String,
        rawModel: String,
        rawKey: String,
        language: TextRecognizerLanguage,
        candidates: List<Candidate>,
        crops: List<String>,
    ): List<String>? {
        val endpoint = rawEndpoint.trim().ifBlank { "https://api.openai.com/v1/chat/completions" }.let {
            val clean = it.trimEnd('/')
            if (clean.endsWith("/v1")) "$clean/chat/completions" else it
        }
        val model = rawModel.trim().ifBlank { "gpt-4o-mini" }
        val key = ApiCredentialsStore.sanitizeSecret(rawKey)
        val content = JSONArray().put(
            JSONObject().put("type", "text").put(
                "text",
                "Each of the ${crops.size} images below is one line of ${language.label} comic lettering " +
                    "(speech balloon, caption or sign), cropped from a manga/webtoon page. A first OCR guess is " +
                    "given for each; it may contain misreads (digits/symbols for letters, missing or glued letters). " +
                    "Transcribe exactly what is written in each image, in its original language, without translating. " +
                    "If an image has no readable text, repeat its guess unchanged. Reply ONLY with a JSON array " +
                    "of ${crops.size} strings, in the same order.",
            ),
        )
        candidates.forEachIndexed { i, c ->
            content.put(JSONObject().put("type", "text").put("text", "Image ${i + 1} - OCR guess: ${JSONObject.quote(c.guess)}"))
            content.put(
                JSONObject().put("type", "image_url")
                    .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,${crops[i]}")),
            )
        }
        val body = JSONObject()
            .put("model", model)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", content)))
        val request = Request.Builder()
            .url(endpoint)
            .header("Authorization", "Bearer $key")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        val raw = TranslationNetworkHelper.sharedClient.newCall(request).await().use { res ->
            val s = res.body.string()
            check(res.isSuccessful) { "HTTP ${res.code}" }
            s
        }
        val text = JSONObject(raw).optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.optString("content").orEmpty()
        val start = text.indexOf('[')
        val end = text.lastIndexOf(']')
        if (start < 0 || end <= start) return null
        val arr = JSONArray(text.substring(start, end + 1))
        if (arr.length() != candidates.size) return null
        return (0 until arr.length()).map { arr.optString(it, "") }
    }
}
