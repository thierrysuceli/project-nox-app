package tachiyomi.domain.translation

import tachiyomi.core.common.preference.PreferenceStore
import java.util.Locale

enum class TranslationLlmProvider(
    val preferenceKey: String,
    val defaultModel: String,
) {
    GEMINI("gemini", "gemini-3.8-flash"),
    GROQ("groq", "qwen/qwen3.8-27b"),
}

class TranslationPreferences(
    private val preferenceStore: PreferenceStore,
) {

    private val llmApiKeys = TranslationLlmProvider.entries.associateWith { provider ->
        preferenceStore.getString("translation_${provider.preferenceKey}_api_key", "")
    }
    private val llmModels = TranslationLlmProvider.entries.associateWith { provider ->
        preferenceStore.getString("translation_${provider.preferenceKey}_model", provider.defaultModel)
    }
    private val novelLlmModels = TranslationLlmProvider.entries.associateWith { provider ->
        preferenceStore.getString("novel_translation_${provider.preferenceKey}_model", provider.defaultModel)
    }

    fun autoTranslateAfterDownload() = preferenceStore.getBoolean("auto_translate_after_download", true)

    /** Fork: translate online chapters page by page while reading, without downloading them first. */
    fun liveTranslateOnline() = preferenceStore.getBoolean("nox_live_translate_online", false)

    /** Fork: live translation does every page of the chapter, not only the ones near the page being read. */
    fun liveTranslateWholeChapter() = preferenceStore.getBoolean("cronos_live_translate_whole_chapter", false)

    /** Fork: stylized sound effects/logos keep the original art; the translation shows as a small caption. */
    fun keepStylizedOriginal() = preferenceStore.getBoolean("nox_keep_stylized_original", true)

    /** Fork: a different bundled font for shouts, narration/system boxes and sound effects. */
    fun fontPerBalloonType() = preferenceStore.getBoolean("nox_font_per_balloon_type", true)

    /** Fork: experimental: scan grain on the ink and outline width matched to the original lettering. */
    fun blendLetteringIntoArt() = preferenceStore.getBoolean("nox_blend_lettering_into_art", false)
    fun autoTranslateNovels() = preferenceStore.getBoolean("auto_translate_novels", true)
    fun novelTranslationEngine() = preferenceStore.getInt("novel_translation_engine", 1)
    fun novelTranslateFromLanguage() = preferenceStore.getString("novel_translate_language_from", AUTO_SOURCE_LANGUAGE)
    fun novelTranslateToLanguage() = preferenceStore.getString(
        "novel_translate_language_to",
        AUTO_TARGET_LANGUAGE,
    )
    fun novelTranslationStrictOfflineMode() = preferenceStore.getBoolean("novel_translation_strict_offline", false)
    fun novelTranslationFallbackEngine() = preferenceStore.getInt("novel_translation_fallback_engine", 1)
    fun novelTranslationConcurrency() = preferenceStore.getInt("novel_translation_concurrency", 3)
    fun novelTranslationPreserveHtml() = preferenceStore.getBoolean("novel_translation_preserve_html", true)
    fun novelTranslationAutoGlossary() = preferenceStore.getBoolean("novel_translation_auto_glossary", true)
    fun onlineTranslationConsentGranted() = preferenceStore.getBoolean("nox_online_translation_consent_v1", false)
    fun onlineTranslationConsentPrompted() = preferenceStore.getBoolean("nox_online_translation_consent_prompted_v1", false)
    fun myMemoryEmail() = preferenceStore.getString("mymemory_contact_email", "")
    private fun novelPrefsMigrated() = preferenceStore.getBoolean("novel_translation_prefs_migrated_v1", false)
    private fun rodada034DefaultsMigrated() = preferenceStore.getBoolean("translation_defaults_migrated_034", false)

    fun ensureNovelPreferencesMigrated() {
        if (novelPrefsMigrated().get()) return
        if (!novelTranslateFromLanguage().isSet() && translateFromLanguage().isSet()) {
            novelTranslateFromLanguage().set(translateFromLanguage().get())
        }
        if (!novelTranslateToLanguage().isSet() && translateToLanguage().isSet()) {
            novelTranslateToLanguage().set(translateToLanguage().get())
        }
        if (!novelTranslationStrictOfflineMode().isSet() && translationStrictOfflineMode().isSet()) {
            novelTranslationStrictOfflineMode().set(translationStrictOfflineMode().get())
        }
        if (!novelTranslationFallbackEngine().isSet() && translationFallbackEngine().isSet()) {
            novelTranslationFallbackEngine().set(translationFallbackEngine().get())
        }
        novelPrefsMigrated().set(true)
    }

    /**
     * Marks Rodada 03.4 optimal local defaults migration cleanly without touching any explicit
     * preference already configured by the user (`isSet()` stays preserved on v17 -> v18 upgrades).
     */
    fun ensureRodada034DefaultsMigrated() {
        if (rodada034DefaultsMigrated().get()) return
        // Ensure legacy unset prefs keep inheriting new optimal defaults cleanly.
        rodada034DefaultsMigrated().set(true)
    }

    fun autoTranslateManga(mangaId: Long) =
        preferenceStore.getBoolean("auto_translate_manga_$mangaId", false)
    fun translateSoundEffects() = preferenceStore.getBoolean("translate_sound_effects", false)
    fun translateFromLanguage() = preferenceStore.getString("translate_language_from", AUTO_SOURCE_LANGUAGE)
    fun translateToLanguage() = preferenceStore.getString(
        "translate_language_to",
        defaultTargetLanguageFromLocale(),
    )
    fun translationFont() = preferenceStore.getInt("translation_font", 0)

    // Stable OCR values: 0 = ML Kit, 1 = PaddleOCR, 2 = AUTO_SMART.
    fun dbnetExperimental() = preferenceStore.getBoolean("dbnet_experimental", false)

    fun inpainterAot() = preferenceStore.getBoolean("inpainter_aot", true)

    fun ocrEngine() = preferenceStore.getInt("ocr_engine", 2)

    fun translationEngine() = preferenceStore.getInt("translation_engine", 1)
    fun translationFallbackEngine() = preferenceStore.getInt("translation_fallback_engine", 1)
    fun translationEngineModel() = preferenceStore.getString("translation_engine_model", "gemini-3.8-flash")
    fun translationEngineApiKey() = preferenceStore.getString("translation_engine_api_key", "")
    fun translationEngineTemperature() = preferenceStore.getString("translation_engine_temperature", "0.3")
    fun translationEngineMaxOutputTokens() = preferenceStore.getString("translation_engine_output_tokens", "8192")

    // DeepL uses its own authentication and translation endpoint rather than an LLM API.
    fun deepLApiKey() = preferenceStore.getString("deepl_api_key", "")

    // Online OCR API preferences
    fun ocrSpaceApiKey() = preferenceStore.getString("ocr_space_api_key", "")
    fun ocrSpaceEngine() = preferenceStore.getString("ocr_space_engine_version", "2")
    fun ocrGeminiApiKey() = preferenceStore.getString("ocr_gemini_api_key", "")
    fun ocrGeminiModel() = preferenceStore.getString("ocr_gemini_model", "gemini-2.5-flash")
    fun ocrGoogleVisionApiKey() = preferenceStore.getString("ocr_google_vision_api_key", "")
    fun ocrAzureVisionApiKey() = preferenceStore.getString("ocr_azure_vision_api_key", "")
    fun ocrAzureVisionEndpoint() = preferenceStore.getString("ocr_azure_vision_endpoint", "")
    fun ocrCustomApiKey() = preferenceStore.getString("ocr_custom_api_key", "")
    fun ocrCustomEndpoint() = preferenceStore.getString("ocr_custom_endpoint", "https://api.openai.com/v1/chat/completions")

    // Fork: OCR server on the user's PC (servidor-ocr). 10.0.2.2 = the PC, seen from the Android emulator.
    fun ocrPcServerUrl() = preferenceStore.getString("ocr_pc_server_url", "http://10.0.2.2:8777")

    fun ocrPcServerPassword() = preferenceStore.getString("ocr_pc_server_password", "")

    // Fork: long key + ntfy channel received when pairing on the home Wi-Fi (POST /parear); used away from home.
    fun ocrPcServerKey() = preferenceStore.getString("ocr_pc_server_key", "")

    fun ocrPcServerChannel() = preferenceStore.getString("ocr_pc_server_channel", "")

    // Fork: translation packs in the cloud (Cronos API on Vercel + Supabase): address, password, the nickname
    // shown on what this phone shares, and a random token that marks this phone's uploads (to remove them).
    fun cloudPacksUrl() = preferenceStore.getString("cloud_packs_url", "")

    fun cloudPacksPassword() = preferenceStore.getString("cloud_packs_password", "")

    fun cloudPacksNickname() = preferenceStore.getString("cloud_packs_nickname", "")

    fun cloudPacksAuthorToken() = preferenceStore.getString("cloud_packs_author_token", "")
    fun ocrCustomModel() = preferenceStore.getString("ocr_custom_model", "gpt-4o-mini")

    // Extended Translator API preferences
    fun azureTranslatorApiKey() = preferenceStore.getString("azure_translator_api_key", "")
    fun azureTranslatorRegion() = preferenceStore.getString("azure_translator_region", "global")
    fun deepSeekApiKey() = preferenceStore.getString("deepseek_api_key", "")
    fun deepSeekModel() = preferenceStore.getString("deepseek_model", "deepseek-chat")
    fun libreTranslateUrl() = preferenceStore.getString("libretranslate_url", "https://libretranslate.com/translate")
    fun libreTranslateApiKey() = preferenceStore.getString("libretranslate_api_key", "")
    fun customOpenAiApiKey() = preferenceStore.getString("custom_openai_api_key", "")
    fun customOpenAiEndpoint() = preferenceStore.getString("custom_openai_endpoint", "https://api.openai.com/v1/chat/completions")
    fun customOpenAiModel() = preferenceStore.getString("custom_openai_model", "gpt-4o-mini")

    // Multi-credential profiles & performance profiles
    fun apiCredentialProfilesJson() = preferenceStore.getString("nox_api_credential_profiles_v1", "[]")
    fun ocrPerformanceProfile() = preferenceStore.getInt("nox_ocr_performance_profile", 0) // 0=AUTO, 1=LIGHT, 2=MAX_QUALITY
    fun ocrReadingOrderMode() = preferenceStore.getInt("nox_ocr_reading_order_mode", 0) // 0=AUTO, 1=RTL, 2=LTR
    fun balloonContourFitting() = preferenceStore.getBoolean("nox_balloon_contour_fitting", true)
    fun hybridInpainting() = preferenceStore.getBoolean("nox_hybrid_inpainting", true)
    fun translationStrictOfflineMode() = preferenceStore.getBoolean("nox_translation_strict_offline", false)
    fun allowPaidKeyFallback() = preferenceStore.getBoolean("nox_allow_paid_key_fallback", false)

    // Download Auto-Translate rules
    fun autoTranslateSourceLanguages() = preferenceStore.getStringSet(
        "auto_translate_source_languages",
        setOf("en", "ja", "ko", "zh"),
    )
    fun autoTranslateOnlyWifi() = preferenceStore.getBoolean("auto_translate_only_wifi", false)
    fun autoTranslateOnlyCharging() = preferenceStore.getBoolean("auto_translate_only_charging", false)
    fun autoTranslateMaxParallelPages() = preferenceStore.getInt("auto_translate_max_parallel_pages", 0)
    fun autoTranslateSourceRule(sourceId: Long) = preferenceStore.getInt("auto_translate_source_rule_$sourceId", 0) // 0=GLOBAL, 1=ALWAYS, 2=NEVER
    fun autoTranslateMangaRule(mangaId: Long) = preferenceStore.getInt("auto_translate_manga_rule_$mangaId", 0) // 0=GLOBAL, 1=ALWAYS, 2=NEVER

    fun llmApiKey(provider: TranslationLlmProvider) = llmApiKeys.getValue(provider)

    fun llmModel(provider: TranslationLlmProvider) = llmModels.getValue(provider)

    fun novelLlmModel(provider: TranslationLlmProvider) = novelLlmModels.getValue(provider)

    fun migrateLegacyLlmSettings(provider: TranslationLlmProvider) {
        val providerApiKey = llmApiKeys.getValue(provider)
        val providerModel = llmModels.getValue(provider)

        // Heal previously misrouted Gemini credentials/models copied into Groq preferences.
        if (provider == TranslationLlmProvider.GROQ) {
            if (providerApiKey.isSet() && providerApiKey.get().trim().startsWith("AIza")) {
                providerApiKey.delete()
            }
            if (providerModel.isSet() && providerModel.get().trim().startsWith("gemini-", ignoreCase = true)) {
                providerModel.delete()
            }
        } else if (provider == TranslationLlmProvider.GEMINI) {
            if (providerApiKey.isSet() && providerApiKey.get().trim().startsWith("gsk_")) {
                providerApiKey.delete()
            }
        }

        val legacyApiKey = translationEngineApiKey()
        if (!providerApiKey.isSet() && legacyApiKey.isSet()) {
            val rawKey = legacyApiKey.get().trim()
            val compatibleKey = when (provider) {
                TranslationLlmProvider.GEMINI -> !rawKey.startsWith("gsk_")
                TranslationLlmProvider.GROQ -> !rawKey.startsWith("AIza")
            }
            if (compatibleKey) {
                providerApiKey.set(legacyApiKey.get())
            }
        }

        val legacyModel = translationEngineModel()
        if (!providerModel.isSet() && legacyModel.isSet()) {
            val rawModel = legacyModel.get().trim()
            val compatibleModel = when (provider) {
                TranslationLlmProvider.GEMINI -> !rawModel.contains("/")
                TranslationLlmProvider.GROQ -> !rawModel.startsWith("gemini-", ignoreCase = true)
            }
            if (compatibleModel) {
                providerModel.set(legacyModel.get())
            }
        }
    }

    companion object {
        const val AUTO_SOURCE_LANGUAGE = "AUTO"
        const val AUTO_TARGET_LANGUAGE = "AUTO"

        fun resolveTargetLanguageFromLocale(locale: Locale = Locale.getDefault()): String =
            defaultTargetLanguageFromLocale(locale)

        fun defaultTargetLanguageFromLocale(locale: Locale = Locale.getDefault()): String {
            return when (locale.language.lowercase(Locale.ROOT)) {
                "pt" -> "PORTUGUESE"
                "es" -> "SPANISH_CASTILIAN"
                "fr" -> "FRENCH"
                "de" -> "GERMAN"
                "it" -> "ITALIAN"
                "ru" -> "RUSSIAN"
                "ja" -> "JAPANESE"
                "ko" -> "KOREAN"
                "zh" -> "CHINESESIM"
                "ar" -> "ARABIC"
                "id", "in" -> "INDONESIAN"
                "vi" -> "VIETNAMESE"
                "th" -> "THAI"
                "tr" -> "TURKISH"
                "pl" -> "POLISH"
                "nl" -> "DUTCH_FLEMISH"
                "uk" -> "UKRAINIAN"
                else -> "ENGLISH"
            }
        }
    }
}
