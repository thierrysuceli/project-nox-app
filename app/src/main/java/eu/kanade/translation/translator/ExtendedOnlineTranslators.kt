package eu.kanade.translation.translator

import eu.kanade.tachiyomi.network.await
import eu.kanade.translation.api.ApiCredentialProfile
import eu.kanade.translation.api.ApiCredentialsStore
import eu.kanade.translation.api.ApiProviderMetadata
import eu.kanade.translation.memory.PreparedGlossaryText
import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.memory.TranslationGlossary
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.domain.translation.TranslationPreferences

private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

/**
 * Resolves candidate credentials for a provider responsibly:
 * - On INVALID_KEY (HTTP 401): falls back cleanly to a user-configured secondary profile.
 * - On RATE_LIMIT (HTTP 429): honors `Retry-After` bounded backoff on the SAME credential once
 *   without rotating keys to bypass rate limits.
 * - On FORBIDDEN_OR_BLOCKED (403) or QUOTA_EXHAUSTED (456): halts immediately without bypassing.
 * - On INSUFFICIENT_CREDITS (402): halts unless user explicitly opted into [allowPaidFallback].
 */
internal suspend fun <T> withCredentialFallback(
    provider: TranslationProviderId,
    profiles: List<ApiCredentialProfile>,
    requireKey: Boolean = true,
    allowPaidFallback: Boolean = false,
    delayFn: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    block: suspend (ApiCredentialProfile) -> T,
): T {
    val active = profiles.ifEmpty {
        throw TranslationProviderFailureMapper.missingKey(provider)
    }
    var lastError: Throwable? = null
    for (profile in active) {
        if (requireKey && ApiCredentialsStore.sanitizeSecret(profile.apiKey).isBlank()) {
            continue
        }
        var attemptsOnSameKey = 0
        while (true) {
            try {
                return block(profile)
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: TranslationProviderException) {
                lastError = err
                if (err.category == TranslationFailureCategory.RATE_LIMIT && attemptsOnSameKey == 0) {
                    attemptsOnSameKey++
                    val waitMs = ((err.retryAfterSeconds ?: 2L).coerceIn(1L, 5L)) * 1000L
                    delayFn(waitMs)
                    continue
                }
                val canSwitchBackupKey = when (err.category) {
                    TranslationFailureCategory.INVALID_KEY -> err.statusCode != 403
                    TranslationFailureCategory.INSUFFICIENT_CREDITS -> allowPaidFallback && err.statusCode == 402
                    TranslationFailureCategory.FORBIDDEN_OR_BLOCKED,
                    TranslationFailureCategory.QUOTA_EXHAUSTED,
                    TranslationFailureCategory.RATE_LIMIT,
                    -> false
                    else -> false
                }
                if (!canSwitchBackupKey) throw err
                break
            } catch (err: Throwable) {
                throw TranslationProviderFailureMapper.fromThrowable(provider, err)
            }
        }
    }
    throw lastError ?: TranslationProviderFailureMapper.missingKey(provider)
}

internal abstract class BatchStringTextTranslator(
    override val fromLang: TextRecognizerLanguage,
    override val toLang: TextTranslatorLanguage,
    private val providerId: TranslationProviderId,
    private val maxItemsPerBatch: Int = 25,
) : TextTranslator {

    protected abstract suspend fun translateBatch(texts: List<String>): List<String>

    override fun close() = Unit

    override suspend fun translate(
        pages: MutableMap<String, PageTranslation>,
        context: ComicTranslationContext,
    ) {
        try {
            val blocks = pages.values.flatMap { it.blocks }
            if (blocks.isEmpty()) return

            val normalizedSources = blocks.map { normalizeOcrText(it.text) }
            val resolved = arrayOfNulls<String>(blocks.size)
            val uniqueMissingKeys = LinkedHashMap<String, MutableList<Pair<Int, PreparedGlossaryText>>>()
            blocks.forEachIndexed { index, _ ->
                val source = normalizedSources[index]
                val cached = TranslationCache.get(context, fromLang, toLang, source)
                if (cached != null) {
                    resolved[index] = cached
                } else if (source.none(Char::isLetter)) {
                    resolved[index] = source
                } else {
                    val prepared = TranslationGlossary.prepare(source, context)
                    uniqueMissingKeys.getOrPut(prepared.textForTranslation) { mutableListOf() }
                        .add(index to prepared)
                }
            }

            if (uniqueMissingKeys.isNotEmpty()) {
                val uniqueEntries = uniqueMissingKeys.entries.toList()
                uniqueEntries.chunked(maxItemsPerBatch).forEach { chunk ->
                    val translated = translateBatch(chunk.map { it.key })
                    chunk.forEachIndexed { i, entry ->
                        val rawMachine = translated.getOrElse(i) { entry.key }
                        for ((blockIndex, prepared) in entry.value) {
                            val block = blocks[blockIndex]
                            val source = normalizedSources[blockIndex]
                            val machine = postEditMachineTranslation(block.text, rawMachine, toLang)
                            val finalStr = TranslationGlossary.resolve(prepared, machine, context)
                            if (finalStr.contains("RTMTH", ignoreCase = true) ||
                                TranslationRecoveryPolicy.isWatermarkOrCredit(block.text) ||
                                TranslationRecoveryPolicy.isWatermarkOrCredit(finalStr)
                            ) {
                                resolved[blockIndex] = ""
                            } else {
                                resolved[blockIndex] = finalStr
                                if (finalStr.isNotBlank()) {
                                    TranslationCache.put(context, fromLang, toLang, source, finalStr)
                                }
                            }
                        }
                    }
                }
            }

            var cursor = 0
            pages.values.forEach { page ->
                page.blocks.forEach { block ->
                    block.translation = resolved[cursor++].orEmpty()
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: TranslationProviderException) {
            throw err
        } catch (err: Throwable) {
            throw TranslationProviderFailureMapper.fromThrowable(providerId, err)
        } finally {
            TranslationCache.flush()
        }
    }
}

internal class AzureTextTranslator(
    fromLang: TextRecognizerLanguage,
    toLang: TextTranslatorLanguage,
    private val preferences: TranslationPreferences,
) : BatchStringTextTranslator(fromLang, toLang, TranslationProviderId.AZURE_TRANSLATOR, maxItemsPerBatch = 25) {

    override suspend fun translateBatch(texts: List<String>): List<String> {
        val credentials = ApiCredentialsStore.resolveOrderedCredentials(
            preferences = preferences,
            providerId = ApiProviderMetadata.PROVIDER_TRANS_AZURE,
            legacyKey = preferences.azureTranslatorApiKey().get(),
            legacyRegion = preferences.azureTranslatorRegion().get(),
        )
        return withCredentialFallback(
            provider = TranslationProviderId.AZURE_TRANSLATOR,
            profiles = credentials,
            requireKey = true,
            allowPaidFallback = preferences.allowPaidKeyFallback().get(),
        ) { profile ->
            val key = ApiCredentialsStore.sanitizeSecret(profile.apiKey)
            val region = profile.region.trim().ifBlank { "global" }
            val targetCode = when {
                toLang == TextTranslatorLanguage.PORTUGUESE -> "pt"
                else -> toLang.code.lowercase()
            }
            val bodyArray = JSONArray()
            texts.forEach { bodyArray.put(JSONObject().put("Text", it)) }
            val url = "https://api.cognitive.microsofttranslator.com/translate?api-version=3.0&to=$targetCode"
            val request = Request.Builder()
                .url(url)
                .header("Ocp-Apim-Subscription-Key", key)
                .header("Ocp-Apim-Subscription-Region", region)
                .post(bodyArray.toString().toRequestBody(JSON_MEDIA))
                .build()
            TranslationNetworkHelper.sharedClient.newCall(request).await().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw TranslationProviderFailureMapper.fromHttp(
                        TranslationProviderId.AZURE_TRANSLATOR,
                        resp.code,
                        raw,
                        resp.header("Retry-After"),
                    )
                }
                val arr = JSONArray(raw)
                List(texts.size) { idx ->
                    arr.optJSONObject(idx)
                        ?.optJSONArray("translations")
                        ?.optJSONObject(0)
                        ?.optString("text")
                        .orEmpty()
                }
            }
        }
    }
}

internal class LibreTranslateTextTranslator(
    fromLang: TextRecognizerLanguage,
    toLang: TextTranslatorLanguage,
    private val preferences: TranslationPreferences,
) : BatchStringTextTranslator(fromLang, toLang, TranslationProviderId.LIBRE_TRANSLATE, maxItemsPerBatch = 10) {

    override suspend fun translateBatch(texts: List<String>): List<String> {
        val credentials = ApiCredentialsStore.resolveOrderedCredentials(
            preferences = preferences,
            providerId = ApiProviderMetadata.PROVIDER_TRANS_LIBRE,
            legacyKey = preferences.libreTranslateApiKey().get(),
            legacyEndpoint = preferences.libreTranslateUrl().get().ifBlank { "https://libretranslate.com/translate" },
        )
        return withCredentialFallback(TranslationProviderId.LIBRE_TRANSLATE, credentials, requireKey = false) { profile ->
            val endpoint = profile.endpoint.trim().ifBlank { "https://libretranslate.com/translate" }
            val apiKey = ApiCredentialsStore.sanitizeSecret(profile.apiKey)
            val sourceCode = when (fromLang) {
                TextRecognizerLanguage.ENGLISH -> "en"
                TextRecognizerLanguage.JAPANESE -> "ja"
                TextRecognizerLanguage.KOREAN -> "ko"
                TextRecognizerLanguage.CHINESE -> "zh"
            }
            val targetCode = if (toLang == TextTranslatorLanguage.PORTUGUESE) "pt" else toLang.code.lowercase()
            val semaphore = Semaphore(3)
            coroutineScope {
                texts.map { item ->
                    async {
                        if (item.isBlank()) {
                            ""
                        } else {
                            semaphore.withPermit {
                                val payload = JSONObject()
                                    .put("q", item)
                                    .put("source", sourceCode)
                                    .put("target", targetCode)
                                    .put("format", "text")
                                if (apiKey.isNotEmpty()) payload.put("api_key", apiKey)
                                val request = Request.Builder()
                                    .url(endpoint)
                                    .post(payload.toString().toRequestBody(JSON_MEDIA))
                                    .build()
                                TranslationNetworkHelper.sharedClient.newCall(request).await().use { resp ->
                                    val raw = resp.body?.string().orEmpty()
                                    if (!resp.isSuccessful) {
                                        throw TranslationProviderFailureMapper.fromHttp(TranslationProviderId.LIBRE_TRANSLATE, resp.code, raw)
                                    }
                                    JSONObject(raw).optString("translatedText", "")
                                }
                            }
                        }
                    }
                }.awaitAll()
            }
        }
    }
}

internal class OpenAiCompatibleComicTranslator(
    override val fromLang: TextRecognizerLanguage,
    override val toLang: TextTranslatorLanguage,
    private val preferences: TranslationPreferences,
    private val providerId: TranslationProviderId,
    private val providerKeyId: String,
    private val defaultEndpoint: String,
    private val defaultModel: String,
    private val requireKey: Boolean,
    private val legacyKey: () -> String,
    private val legacyEndpoint: () -> String,
    private val legacyModel: () -> String,
) : TextTranslator {

    override fun close() = Unit

    override suspend fun translate(
        pages: MutableMap<String, PageTranslation>,
        context: ComicTranslationContext,
    ) {
        val credentials = ApiCredentialsStore.resolveOrderedCredentials(
            preferences = preferences,
            providerId = providerKeyId,
            legacyKey = legacyKey(),
            legacyEndpoint = legacyEndpoint(),
            legacyModel = legacyModel(),
        )
        if (credentials.isEmpty()) {
            if (requireKey) throw TranslationProviderFailureMapper.missingKey(providerId)
            throw TranslationProviderFailureMapper.missingModel(providerId)
        }

        val systemPrompt = buildComicTranslationPrompt(fromLang, toLang)
        chunkPages(pages).forEach { chunk ->
            val uncachedByPage = linkedMapOf<String, MutableList<Pair<Int, eu.kanade.translation.model.TranslationBlock>>>()
            val preparedBlocks = mutableMapOf<String, List<PreparedGlossaryText>>()
            val cachedByPage = mutableMapOf<String, List<String?>>()

            chunk.forEach { (key, page) ->
                val norms = page.blocks.map { normalizeOcrText(it.text) }
                preparedBlocks[key] = norms.map { TranslationGlossary.prepare(it, context) }
                val cachedList = norms.map { TranslationCache.get(context, fromLang, toLang, it) }
                cachedByPage[key] = cachedList
                page.blocks.forEachIndexed { idx, block ->
                    if (cachedList[idx] == null && norms[idx].any(Char::isLetter)) {
                        uncachedByPage.getOrPut(key) { mutableListOf() }.add(idx to block)
                    } else if (cachedList[idx] != null) {
                        block.translation = TranslationGlossary.apply(block.text, cachedList[idx]!!, context)
                    } else {
                        block.translation = norms[idx]
                    }
                }
            }

            if (uncachedByPage.isEmpty()) return@forEach

            val uncachedChunkPages = uncachedByPage.mapValues { (key, pairs) ->
                val orig = chunk.getValue(key)
                PageTranslation(
                    blocks = pairs.map { it.second }.toMutableList(),
                    imgWidth = orig.imgWidth,
                    imgHeight = orig.imgHeight,
                )
            }
            val inputJson = buildComicInputJson(uncachedChunkPages) { block ->
                TranslationGlossary.prepare(normalizeOcrText(block.text), context).textForTranslation
            }
            val userPrompt = buildComicTranslationRequest(context, inputJson, fromLang = fromLang, toLang = toLang)
            val responseJson = withCredentialFallback(
                provider = providerId,
                profiles = credentials,
                requireKey = requireKey,
                allowPaidFallback = preferences.allowPaidKeyFallback().get(),
            ) { profile ->
                // Fork: accept the base URL ("https://api.openai.com/v1") as well as the full one.
                val endpoint = profile.endpoint.trim().ifBlank { defaultEndpoint }.let {
                    val clean = it.trimEnd('/')
                    if (clean.endsWith("/v1")) "$clean/chat/completions" else it
                }
                val model = profile.model.trim().ifBlank { defaultModel }
                val key = ApiCredentialsStore.sanitizeSecret(profile.apiKey)
                val body = JSONObject()
                    .put("model", model)
                    .put("temperature", 0.3)
                    .put(
                        "messages",
                        JSONArray()
                            .put(JSONObject().put("role", "system").put("content", systemPrompt))
                            .put(JSONObject().put("role", "user").put("content", userPrompt)),
                    )
                val reqBuilder = Request.Builder()
                    .url(endpoint)
                    .post(body.toString().toRequestBody(JSON_MEDIA))
                if (key.isNotEmpty()) {
                    reqBuilder.header("Authorization", "Bearer $key")
                }
                TranslationNetworkHelper.sharedClient.newCall(reqBuilder.build()).await().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw TranslationProviderFailureMapper.fromHttp(
                            providerId,
                            resp.code,
                            raw,
                            resp.header("Retry-After"),
                        )
                    }
                    val content = JSONObject(raw)
                        .optJSONArray("choices")
                        ?.optJSONObject(0)
                        ?.optJSONObject("message")
                        ?.optString("content")
                        .orEmpty()
                    val parsed = parseComicTranslationResponseWithTerms(content)
                    learnComicTerms(context, fromLang, toLang, parsed.terms)
                    parsed.pages
                }
            }

            val keys = uncachedChunkPages.keys.toList()
            keys.forEachIndexed { idx, key ->
                val sentPairs = uncachedByPage.getValue(key)
                val hasSubsequent = keys.drop(idx + 1).any { responseJson.has(it) }
                val aligned = extractAlignedPageTranslations(
                    resJson = responseJson,
                    pageKey = key,
                    expectedCount = sentPairs.size,
                    hasSubsequentReturnedPages = hasSubsequent,
                )
                val preps = preparedBlocks.getValue(key)
                sentPairs.forEachIndexed { sentIdx, (origBlockIdx, block) ->
                    val rawOut = aligned.getOrElse(sentIdx) { "" }
                    val resolved = if (rawOut.isBlank()) {
                        ""
                    } else {
                        val edited = postEditMachineTranslation(block.text, rawOut, toLang)
                        TranslationGlossary.resolve(preps[origBlockIdx], edited, context)
                    }
                    if (TranslationRecoveryPolicy.isWatermarkOrCredit(block.text) ||
                        TranslationRecoveryPolicy.isWatermarkOrCredit(resolved)
                    ) {
                        block.translation = ""
                    } else {
                        block.translation = resolved
                        if (resolved.isNotBlank()) {
                            TranslationCache.put(context, fromLang, toLang, normalizeOcrText(block.text), resolved)
                        }
                    }
                }
            }
        }
    }
}

internal fun DeepSeekTextTranslator(
    fromLang: TextRecognizerLanguage,
    toLang: TextTranslatorLanguage,
    preferences: TranslationPreferences,
): TextTranslator = OpenAiCompatibleComicTranslator(
    fromLang = fromLang,
    toLang = toLang,
    preferences = preferences,
    providerId = TranslationProviderId.DEEPSEEK,
    providerKeyId = ApiProviderMetadata.PROVIDER_TRANS_DEEPSEEK,
    defaultEndpoint = "https://api.deepseek.com/v1/chat/completions",
    defaultModel = "deepseek-chat",
    requireKey = true,
    legacyKey = { preferences.deepSeekApiKey().get() },
    legacyEndpoint = { "https://api.deepseek.com/v1/chat/completions" },
    legacyModel = { preferences.deepSeekModel().get() },
)

internal fun CustomOpenAiTextTranslator(
    fromLang: TextRecognizerLanguage,
    toLang: TextTranslatorLanguage,
    preferences: TranslationPreferences,
): TextTranslator = OpenAiCompatibleComicTranslator(
    fromLang = fromLang,
    toLang = toLang,
    preferences = preferences,
    providerId = TranslationProviderId.CUSTOM_OPENAI,
    providerKeyId = ApiProviderMetadata.PROVIDER_TRANS_CUSTOM_OPENAI,
    defaultEndpoint = "https://api.openai.com/v1/chat/completions",
    defaultModel = "gpt-4o-mini",
    requireKey = false,
    legacyKey = { preferences.customOpenAiApiKey().get() },
    legacyEndpoint = { preferences.customOpenAiEndpoint().get() },
    legacyModel = { preferences.customOpenAiModel().get() },
)
