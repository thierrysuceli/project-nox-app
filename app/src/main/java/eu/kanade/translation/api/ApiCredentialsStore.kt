package eu.kanade.translation.api

import eu.kanade.translation.translator.TranslationNetworkHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.domain.translation.TranslationPreferences

@Serializable
data class ApiCredentialProfile(
    val id: String,
    val providerId: String,
    val label: String,
    val apiKey: String = "",
    val endpoint: String = "",
    val region: String = "",
    val model: String = "",
    val isPrimary: Boolean = false,
    val priority: Int = 0,
    val createdAtEpochMs: Long = System.currentTimeMillis(),
)

data class ApiConnectionTestResult(
    val success: Boolean,
    val statusCode: Int?,
    val summary: String,
    val redactedCredential: String,
)

/**
 * Multi-profile API credential manager with strict key redaction, primary/fallback ordering,
 * atomic JSON persistence inside [TranslationPreferences], and non-destructive connection tests.
 */
object ApiCredentialsStore {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun loadAll(preferences: TranslationPreferences): List<ApiCredentialProfile> {
        val raw = preferences.apiCredentialProfilesJson().get().trim()
        if (raw.isBlank() || raw == "[]") return emptyList()
        return runCatching { json.decodeFromString<List<ApiCredentialProfile>>(raw) }
            .getOrDefault(emptyList())
            .map { profile ->
                profile.copy(apiKey = ApiSecretCipher.decrypt(profile.apiKey))
            }
    }

    fun forProvider(preferences: TranslationPreferences, providerId: String): List<ApiCredentialProfile> {
        return loadAll(preferences)
            .filter { it.providerId == providerId }
            .sortedWith(compareByDescending<ApiCredentialProfile> { it.isPrimary }.thenBy { it.priority }.thenBy { it.createdAtEpochMs })
    }

    fun saveAll(preferences: TranslationPreferences, profiles: List<ApiCredentialProfile>) {
        val encrypted = profiles.map { profile ->
            val cleanKey = sanitizeSecret(profile.apiKey)
            profile.copy(
                apiKey = if (cleanKey.isEmpty()) "" else ApiSecretCipher.encrypt(cleanKey),
            )
        }
        preferences.apiCredentialProfilesJson().set(json.encodeToString(encrypted))
    }

    fun upsert(preferences: TranslationPreferences, profile: ApiCredentialProfile): List<ApiCredentialProfile> {
        val sanitized = profile.copy(
            label = profile.label.trim().ifBlank { "Chave principal" },
            apiKey = sanitizeSecret(profile.apiKey),
            endpoint = profile.endpoint.trim(),
            region = profile.region.trim(),
            model = profile.model.trim(),
        )
        val current = loadAll(preferences).toMutableList()
        if (sanitized.isPrimary) {
            for (i in current.indices) {
                if (current[i].providerId == sanitized.providerId) {
                    current[i] = current[i].copy(isPrimary = false)
                }
            }
        }
        val idx = current.indexOfFirst { it.id == sanitized.id }
        if (idx >= 0) {
            current[idx] = sanitized
        } else {
            val shouldPromotePrimary = current.none { it.providerId == sanitized.providerId && it.isPrimary }
            current.add(if (shouldPromotePrimary) sanitized.copy(isPrimary = true) else sanitized)
        }
        saveAll(preferences, current)
        syncPrimaryToLegacyPref(preferences, sanitized.providerId, current)
        return current
    }

    fun delete(preferences: TranslationPreferences, profileId: String): List<ApiCredentialProfile> {
        val current = loadAll(preferences)
        val removed = current.firstOrNull { it.id == profileId }
        val updated = current.filterNot { it.id == profileId }.toMutableList()
        if (removed != null && removed.isPrimary) {
            val replacementIdx = updated.indexOfFirst { it.providerId == removed.providerId }
            if (replacementIdx >= 0) {
                updated[replacementIdx] = updated[replacementIdx].copy(isPrimary = true)
            }
        }
        saveAll(preferences, updated)
        if (removed != null) syncPrimaryToLegacyPref(preferences, removed.providerId, updated)
        return updated
    }

    fun setPrimary(preferences: TranslationPreferences, profileId: String): List<ApiCredentialProfile> {
        val current = loadAll(preferences).toMutableList()
        val target = current.firstOrNull { it.id == profileId } ?: return current
        for (i in current.indices) {
            if (current[i].providerId == target.providerId) {
                current[i] = current[i].copy(isPrimary = current[i].id == profileId)
            }
        }
        saveAll(preferences, current)
        syncPrimaryToLegacyPref(preferences, target.providerId, current)
        return current
    }

    /**
     * Resolves an ordered list of credentials (primary profile first, then fallback profiles, then
     * legacy preference field if not already represented) without duplicating keys.
     */
    fun resolveOrderedCredentials(
        preferences: TranslationPreferences,
        providerId: String,
        legacyKey: String = "",
        legacyEndpoint: String = "",
        legacyRegion: String = "",
        legacyModel: String = "",
    ): List<ApiCredentialProfile> {
        val stored = forProvider(preferences, providerId)
        val result = stored.toMutableList()
        val cleanLegacyKey = sanitizeSecret(legacyKey)
        val cleanLegacyEndpoint = legacyEndpoint.trim()
        val alreadyListed = result.any {
            (cleanLegacyKey.isNotEmpty() && it.apiKey == cleanLegacyKey) ||
                (cleanLegacyKey.isEmpty() && cleanLegacyEndpoint.isNotEmpty() && it.endpoint == cleanLegacyEndpoint)
        }
        if (!alreadyListed && (cleanLegacyKey.isNotEmpty() || cleanLegacyEndpoint.isNotEmpty())) {
            result += ApiCredentialProfile(
                id = "legacy-$providerId",
                providerId = providerId,
                label = "Configuração padrão",
                apiKey = cleanLegacyKey,
                endpoint = cleanLegacyEndpoint,
                region = legacyRegion.trim(),
                model = legacyModel.trim(),
                isPrimary = result.isEmpty(),
                priority = Int.MAX_VALUE,
            )
        }
        return result
    }

    fun sanitizeSecret(raw: String): String =
        raw.trim().filter { it in '\u0021'..'\u007E' }

    fun redactSecret(secret: String): String {
        val clean = sanitizeSecret(secret)
        if (clean.isEmpty()) return "<vazio>"
        if (clean.length <= 8) return "****"
        return "${clean.take(4)}...${clean.takeLast(4)}"
    }

    private fun syncPrimaryToLegacyPref(
        preferences: TranslationPreferences,
        providerId: String,
        allProfiles: List<ApiCredentialProfile>,
    ) {
        val primary = allProfiles.firstOrNull { it.providerId == providerId && it.isPrimary }
            ?: allProfiles.firstOrNull { it.providerId == providerId }
            ?: return
        when (providerId) {
            ApiProviderMetadata.PROVIDER_OCR_SPACE -> {
                preferences.ocrSpaceApiKey().set(primary.apiKey)
                if (primary.model.isNotBlank()) preferences.ocrSpaceEngine().set(primary.model)
            }
            ApiProviderMetadata.PROVIDER_OCR_GEMINI -> {
                preferences.ocrGeminiApiKey().set(primary.apiKey)
                if (primary.model.isNotBlank()) preferences.ocrGeminiModel().set(primary.model)
            }
            ApiProviderMetadata.PROVIDER_OCR_GOOGLE_VISION -> preferences.ocrGoogleVisionApiKey().set(primary.apiKey)
            ApiProviderMetadata.PROVIDER_OCR_AZURE_VISION -> {
                preferences.ocrAzureVisionApiKey().set(primary.apiKey)
                if (primary.endpoint.isNotBlank()) preferences.ocrAzureVisionEndpoint().set(primary.endpoint)
            }
            ApiProviderMetadata.PROVIDER_OCR_CUSTOM_VISION -> {
                preferences.ocrCustomApiKey().set(primary.apiKey)
                if (primary.endpoint.isNotBlank()) preferences.ocrCustomEndpoint().set(primary.endpoint)
                if (primary.model.isNotBlank()) preferences.ocrCustomModel().set(primary.model)
            }
            ApiProviderMetadata.PROVIDER_TRANS_GEMINI -> {
                preferences.llmApiKey(tachiyomi.domain.translation.TranslationLlmProvider.GEMINI).set(primary.apiKey)
                if (primary.model.isNotBlank()) {
                    preferences.llmModel(tachiyomi.domain.translation.TranslationLlmProvider.GEMINI).set(primary.model)
                }
            }
            ApiProviderMetadata.PROVIDER_TRANS_GROQ -> {
                preferences.llmApiKey(tachiyomi.domain.translation.TranslationLlmProvider.GROQ).set(primary.apiKey)
                if (primary.model.isNotBlank()) {
                    preferences.llmModel(tachiyomi.domain.translation.TranslationLlmProvider.GROQ).set(primary.model)
                }
            }
            ApiProviderMetadata.PROVIDER_TRANS_DEEPL -> preferences.deepLApiKey().set(primary.apiKey)
            ApiProviderMetadata.PROVIDER_TRANS_AZURE -> {
                preferences.azureTranslatorApiKey().set(primary.apiKey)
                if (primary.region.isNotBlank()) preferences.azureTranslatorRegion().set(primary.region)
            }
            ApiProviderMetadata.PROVIDER_TRANS_DEEPSEEK -> {
                preferences.deepSeekApiKey().set(primary.apiKey)
                if (primary.model.isNotBlank()) preferences.deepSeekModel().set(primary.model)
            }
            ApiProviderMetadata.PROVIDER_TRANS_LIBRE -> {
                if (primary.endpoint.isNotBlank()) preferences.libreTranslateUrl().set(primary.endpoint)
                preferences.libreTranslateApiKey().set(primary.apiKey)
            }
            ApiProviderMetadata.PROVIDER_TRANS_CUSTOM_OPENAI -> {
                preferences.customOpenAiApiKey().set(primary.apiKey)
                if (primary.endpoint.isNotBlank()) preferences.customOpenAiEndpoint().set(primary.endpoint)
                if (primary.model.isNotBlank()) preferences.customOpenAiModel().set(primary.model)
            }
        }
    }

    suspend fun testConnection(profile: ApiCredentialProfile): ApiConnectionTestResult = withContext(Dispatchers.IO) {
        val guide = ApiProviderMetadata.get(profile.providerId)
        val redacted = redactSecret(profile.apiKey)
        val key = sanitizeSecret(profile.apiKey)
        if (guide?.requiresApiKey == true && key.isBlank()) {
            return@withContext ApiConnectionTestResult(
                success = false,
                statusCode = null,
                summary = "Chave obrigatória vazia para ${guide.title}.",
                redactedCredential = redacted,
            )
        }
        val jsonMedia = "application/json; charset=utf-8".toMediaType()
        val request = runCatching {
            when (profile.providerId) {
                ApiProviderMetadata.PROVIDER_TRANS_AZURE -> {
                    val region = profile.region.trim().ifBlank { "global" }
                    val body = JSONArray().put(JSONObject().put("Text", "Hello")).toString()
                    Request.Builder()
                        .url("https://api.cognitive.microsofttranslator.com/translate?api-version=3.0&from=en&to=pt")
                        .header("Ocp-Apim-Subscription-Key", key)
                        .header("Ocp-Apim-Subscription-Region", region)
                        .post(body.toRequestBody(jsonMedia))
                        .build()
                }
                ApiProviderMetadata.PROVIDER_TRANS_DEEPL -> {
                    val clean = key.removePrefix("DeepL-Auth-Key ").removePrefix("Bearer ").trim()
                    val url = if (clean.endsWith(":fx")) "https://api-free.deepl.com/v2/usage" else "https://api.deepl.com/v2/usage"
                    Request.Builder()
                        .url(url)
                        .header("Authorization", "DeepL-Auth-Key $clean")
                        .get()
                        .build()
                }
                ApiProviderMetadata.PROVIDER_TRANS_GROQ -> {
                    Request.Builder()
                        .url("https://api.groq.com/openai/v1/models")
                        .header("Authorization", "Bearer $key")
                        .get()
                        .build()
                }
                ApiProviderMetadata.PROVIDER_TRANS_DEEPSEEK -> {
                    Request.Builder()
                        .url("https://api.deepseek.com/models")
                        .header("Authorization", "Bearer $key")
                        .get()
                        .build()
                }
                ApiProviderMetadata.PROVIDER_OCR_GEMINI,
                ApiProviderMetadata.PROVIDER_TRANS_GEMINI,
                -> {
                    Request.Builder()
                        .url("https://generativelanguage.googleapis.com/v1beta/models?key=$key")
                        .get()
                        .build()
                }
                ApiProviderMetadata.PROVIDER_TRANS_LIBRE -> {
                    val base = profile.endpoint.ifBlank { "https://libretranslate.com/translate" }
                        .substringBeforeLast("/translate").trimEnd('/')
                    Request.Builder()
                        .url("$base/languages")
                        .get()
                        .build()
                }
                ApiProviderMetadata.PROVIDER_TRANS_CUSTOM_OPENAI,
                ApiProviderMetadata.PROVIDER_OCR_CUSTOM_VISION,
                -> {
                    // Fork: accept the base URL too; no max_tokens (GPT-5 models reject it with HTTP 400).
                    val endpoint = profile.endpoint.trim().ifBlank { "https://api.openai.com/v1/chat/completions" }.let {
                        val clean = it.trimEnd('/')
                        if (clean.endsWith("/v1")) "$clean/chat/completions" else it
                    }
                    val model = profile.model.ifBlank { "gpt-4o-mini" }
                    val payload = JSONObject()
                        .put("model", model)
                        .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "ping")))
                        .toString()
                    Request.Builder()
                        .url(endpoint)
                        .apply { if (key.isNotBlank()) header("Authorization", "Bearer $key") }
                        .post(payload.toRequestBody(jsonMedia))
                        .build()
                }
                ApiProviderMetadata.PROVIDER_OCR_AZURE_VISION -> {
                    val base = profile.endpoint.trim().trimEnd('/')
                    Request.Builder()
                        .url("$base/vision/v3.2/read/analyze")
                        .header("Ocp-Apim-Subscription-Key", key)
                        .post(JSONObject().put("url", "https://example.com").toString().toRequestBody(jsonMedia))
                        .build()
                }
                ApiProviderMetadata.PROVIDER_OCR_GOOGLE_VISION -> {
                    Request.Builder()
                        .url("https://vision.googleapis.com/v1/images:annotate?key=$key")
                        .post(JSONObject().put("requests", JSONArray()).toString().toRequestBody(jsonMedia))
                        .build()
                }
                ApiProviderMetadata.PROVIDER_OCR_SPACE -> {
                    Request.Builder()
                        .url("https://api.ocr.space/parse/image")
                        .header("apikey", key)
                        .post("".toRequestBody(null))
                        .build()
                }
                else -> return@withContext ApiConnectionTestResult(false, null, "Provedor desconhecido", redacted)
            }
        }.getOrElse { err ->
            return@withContext ApiConnectionTestResult(
                success = false,
                statusCode = null,
                summary = "Requisição inválida: ${err.message}",
                redactedCredential = redacted,
            )
        }

        return@withContext runCatching {
            TranslationNetworkHelper.sharedClient.newCall(request).execute().use { resp ->
                val ok = resp.isSuccessful ||
                    // Google/OCR.Space/Azure Vision return 400 on empty probe when auth key IS valid
                    (resp.code == 400 && profile.providerId in setOf(
                        ApiProviderMetadata.PROVIDER_OCR_SPACE,
                        ApiProviderMetadata.PROVIDER_OCR_AZURE_VISION,
                        ApiProviderMetadata.PROVIDER_OCR_GOOGLE_VISION,
                    ))
                ApiConnectionTestResult(
                    success = ok,
                    statusCode = resp.code,
                    summary = if (ok) {
                        "Conexão validada (HTTP ${resp.code}, chave $redacted)."
                    } else {
                        "Falha na validação (HTTP ${resp.code}, chave $redacted)."
                    },
                    redactedCredential = redacted,
                )
            }
        }.getOrElse { err ->
            ApiConnectionTestResult(
                success = false,
                statusCode = null,
                summary = "Erro de rede: ${err::class.simpleName ?: "IOException"} (chave $redacted)",
                redactedCredential = redacted,
            )
        }
    }
}
