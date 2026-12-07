package eu.kanade.translation.translator

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import eu.kanade.translation.TranslationRequestOrigin
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.translation.TranslationLlmProvider
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.Closeable

interface TextTranslator : Closeable {
    val fromLang: TextRecognizerLanguage
    val toLang: TextTranslatorLanguage
    suspend fun translate(
        pages: MutableMap<String, PageTranslation>,
        context: ComicTranslationContext = ComicTranslationContext.EMPTY,
    )
}

data class ComicTranslationContext(
    val mangaTitle: String,
    val chapterName: String,
    val onProgress: ((completedPages: Int, totalPages: Int, completedBatches: Int, totalBatches: Int) -> Unit)? = null,
    /** Fork: lines already translated just before these pages (original to translation), context only. */
    val previousLines: List<Pair<String, String>> = emptyList(),
) {
    companion object {
        val EMPTY = ComicTranslationContext(mangaTitle = "", chapterName = "")
    }
}

enum class TextTranslators(
    val label: String,
    val llmProvider: TranslationLlmProvider? = null,
) {
    MLKIT("MlKit (On Device)"),
    GOOGLE("Google Translate"),
    GEMINI("Gemini AI [API KEY]", TranslationLlmProvider.GEMINI),
    GROQ("Groq [API KEY]", TranslationLlmProvider.GROQ),
    DEEPL("DeepL [API KEY]"),
    AZURE_TRANSLATOR("Azure Translator [F0 / API KEY]"),
    DEEPSEEK("DeepSeek [API KEY]"),
    LIBRE_TRANSLATE("LibreTranslate [Open Source]"),
    CUSTOM_OPENAI("Custom OpenAI / Ollama [API]"),
    MYMEMORY("MyMemory [Online Gratuito]"),
    ;

    val isLocalOffline: Boolean
        get() = this == MLKIT

    fun resolveEffectiveEngine(
        pref: TranslationPreferences,
        toLang: TextTranslatorLanguage,
        origin: TranslationRequestOrigin = TranslationRequestOrigin.USER_ACTION,
    ): TextTranslators {
        val strictOffline = runCatching { pref.translationStrictOfflineMode().get() }.getOrDefault(false)
        if (strictOffline && !isLocalOffline) {
            return MLKIT
        }
        val consentGranted = runCatching { pref.onlineTranslationConsentGranted().get() }.getOrDefault(false)
        // Never transmit recognized text externally during unattended background downloads until user consents.
        if (origin == TranslationRequestOrigin.DOWNLOAD_COMPLETION &&
            !isLocalOffline &&
            !consentGranted &&
            toLang in TextTranslatorLanguage.mlkitSupportedLanguages()
        ) {
            return MLKIT
        }
        return this
    }

    fun build(
        pref: TranslationPreferences = Injekt.get(),
        fromLang: TextRecognizerLanguage = TextRecognizerLanguage.fromPref(pref.translateFromLanguage()),
        toLang: TextTranslatorLanguage = TextTranslatorLanguage.fromPref(pref.translateToLanguage()),
        origin: TranslationRequestOrigin = TranslationRequestOrigin.USER_ACTION,
    ): TextTranslator {
        val strictOffline = runCatching { pref.translationStrictOfflineMode().get() }.getOrDefault(false)
        check(!strictOffline || this == MLKIT) {
            "Modo estritamente offline ativo: motor online '$label' bloqueado para evitar chamadas de rede."
        }
        val effectiveEngine = resolveEffectiveEngine(pref, toLang, origin)
        val delegate = effectiveEngine.buildRaw(pref, fromLang, toLang, strictOffline)
        val consentGranted = runCatching { pref.onlineTranslationConsentGranted().get() }.getOrDefault(false)
        val rawFallback = if (strictOffline) {
            null
        } else {
            TranslationFallbackEngine
                .fromValue(pref.translationFallbackEngine().get())
                .resolve(
                    primary = effectiveEngine,
                    mlKitTargetSupported = toLang in TextTranslatorLanguage.mlkitSupportedLanguages(),
                )
        }
        val fallback = when {
            effectiveEngine == MLKIT && (strictOffline || !isDeviceOnline()) -> null
            origin == TranslationRequestOrigin.DOWNLOAD_COMPLETION &&
                rawFallback != null &&
                !rawFallback.isLocalOffline &&
                !consentGranted -> null
            else -> rawFallback
        }
        return ReliableTextTranslator(
            delegate = delegate,
            retryFactory = { effectiveEngine.buildRaw(pref, fromLang, toLang, strictOffline) },
            fallbackFactory = fallback?.let { engine ->
                { engine.buildRaw(pref, fromLang, toLang, strictOffline) }
            },
            deferGoogleRateLimitToAutoResume = (
                effectiveEngine == GOOGLE &&
                    origin != TranslationRequestOrigin.DOWNLOAD_COMPLETION
                ),
        )
    }

    private fun isDeviceOnline(): Boolean = runCatching {
        val app = Injekt.get<Application>()
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching false
        val network = cm.activeNetwork ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(network) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(true)

    private fun buildRaw(
        pref: TranslationPreferences,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        strictOffline: Boolean = runCatching { pref.translationStrictOfflineMode().get() }.getOrDefault(false),
    ): TextTranslator {
        check(!strictOffline || this == MLKIT) {
            "Modo estritamente offline ativo: motor online '$label' bloqueado."
        }
        val maxOutputTokens = pref.translationEngineMaxOutputTokens().get().toIntOrNull() ?: 8914
        val temperature = pref.translationEngineTemperature().get().toFloatOrNull()
            ?.coerceIn(0f, 0.5f)
            ?: 0.3f
        llmProvider?.let(pref::migrateLegacyLlmSettings)
        val modelName = llmProvider?.let { pref.llmModel(it).get() }.orEmpty()
        val apiKey = llmProvider?.let { pref.llmApiKey(it).get() }.orEmpty()
        return when (this) {
            MLKIT -> MLKitTranslator(fromLang, toLang, strictOffline = strictOffline)
            GOOGLE -> GoogleTranslator(fromLang, toLang)
            GEMINI -> GeminiTranslator(fromLang, toLang, apiKey, modelName, maxOutputTokens, temperature)
            GROQ -> GroqTranslator(fromLang, toLang, apiKey, modelName, maxOutputTokens, temperature)
            DEEPL -> DeepLTranslator(fromLang, toLang, pref.deepLApiKey().get())
            AZURE_TRANSLATOR -> AzureTextTranslator(fromLang, toLang, pref)
            DEEPSEEK -> DeepSeekTextTranslator(fromLang, toLang, pref)
            LIBRE_TRANSLATE -> LibreTranslateTextTranslator(fromLang, toLang, pref)
            CUSTOM_OPENAI -> CustomOpenAiTextTranslator(fromLang, toLang, pref)
            MYMEMORY -> MyMemoryTranslator(fromLang, toLang, contactEmail = pref.myMemoryEmail().get())
        }
    }

    companion object {
        fun fromPref(pref: Preference<Int>): TextTranslators {
            val translator = entries.getOrNull(pref.get())
            if (translator == null) {
                pref.set(GOOGLE.ordinal)
                return GOOGLE
            }
            return translator
        }
    }
}
