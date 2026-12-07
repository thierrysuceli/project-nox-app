package eu.kanade.presentation.more.settings.screen

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.translation.api.ApiProviderGuide
import eu.kanade.translation.api.ApiProviderMetadata
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslationFallbackEngine
import kotlinx.collections.immutable.ImmutableMap
import kotlinx.collections.immutable.toImmutableMap
import tachiyomi.core.common.preference.Preference as PreferenceData
import tachiyomi.domain.translation.TranslationLlmProvider
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.i18n.at.ATMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember

internal enum class TranslationEngineSetting {
    LLM_API_KEY,
    LLM_MODEL,
    DEEPL_API_KEY,
}

internal fun translationEngineSettings(engine: TextTranslators): List<TranslationEngineSetting> {
    return when (engine) {
        TextTranslators.GEMINI,
        TextTranslators.GROQ,
        -> listOf(
            TranslationEngineSetting.LLM_API_KEY,
            TranslationEngineSetting.LLM_MODEL,
        )
        TextTranslators.DEEPL -> listOf(TranslationEngineSetting.DEEPL_API_KEY)
        TextTranslators.MLKIT,
        TextTranslators.GOOGLE,
        TextTranslators.AZURE_TRANSLATOR,
        TextTranslators.DEEPSEEK,
        TextTranslators.LIBRE_TRANSLATE,
        TextTranslators.CUSTOM_OPENAI,
        TextTranslators.MYMEMORY,
        -> emptyList()
    }
}

internal fun translatorToProviderId(translator: TextTranslators): String? = when (translator) {
    TextTranslators.GEMINI -> ApiProviderMetadata.PROVIDER_TRANS_GEMINI
    TextTranslators.GROQ -> ApiProviderMetadata.PROVIDER_TRANS_GROQ
    TextTranslators.DEEPL -> ApiProviderMetadata.PROVIDER_TRANS_DEEPL
    TextTranslators.AZURE_TRANSLATOR -> ApiProviderMetadata.PROVIDER_TRANS_AZURE
    TextTranslators.DEEPSEEK -> ApiProviderMetadata.PROVIDER_TRANS_DEEPSEEK
    TextTranslators.LIBRE_TRANSLATE -> ApiProviderMetadata.PROVIDER_TRANS_LIBRE
    TextTranslators.CUSTOM_OPENAI -> ApiProviderMetadata.PROVIDER_TRANS_CUSTOM_OPENAI
    TextTranslators.MYMEMORY -> ApiProviderMetadata.PROVIDER_TRANS_MYMEMORY
    else -> null
}

@Composable
internal fun localizedSourceLanguageLabel(language: TextRecognizerLanguage): String {
    return when (language) {
        TextRecognizerLanguage.CHINESE -> stringResource(ATMR.strings.language_chinese)
        TextRecognizerLanguage.JAPANESE -> stringResource(ATMR.strings.language_japanese)
        TextRecognizerLanguage.KOREAN -> stringResource(ATMR.strings.language_korean)
        TextRecognizerLanguage.ENGLISH -> stringResource(ATMR.strings.language_english)
    }
}

@Composable
internal fun localizedNovelSourceLanguageEntries(): ImmutableMap<String, String> {
    return buildMap {
        put("AUTO", stringResource(ATMR.strings.language_auto))
        put("ENGLISH", stringResource(ATMR.strings.language_english))
        put("JAPANESE", stringResource(ATMR.strings.language_japanese))
        put("KOREAN", stringResource(ATMR.strings.language_korean))
        put("CHINESE", stringResource(ATMR.strings.language_chinese))
        TextTranslatorLanguage.entries.forEach { lang ->
            if (!containsKey(lang.name)) {
                put(lang.name, lang.label)
            }
        }
    }.toImmutableMap()
}

@Composable
internal fun localizedTargetLanguageEntries(): ImmutableMap<String, String> {
    return TextTranslatorLanguage.entries.associate { it.name to it.label }.toImmutableMap()
}

@Composable
internal fun localizedNovelTargetLanguageEntries(): ImmutableMap<String, String> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val resolvedName = remember(context.resources.configuration) {
        val code = eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.resolveTargetLanguageCode(
            defaultLang = "pt",
            targetContext = context,
            forceAuto = true,
        )
        TextTranslatorLanguage.entries.firstOrNull { it.code.equals(code, ignoreCase = true) }?.label
            ?: code.uppercase()
    }
    return buildMap {
        put(
            tachiyomi.domain.translation.TranslationPreferences.AUTO_TARGET_LANGUAGE,
            stringResource(ATMR.strings.pref_target_lang_auto_app, resolvedName),
        )
        TextTranslatorLanguage.entries.forEach { put(it.name, it.label) }
    }.toImmutableMap()
}

@Composable
internal fun localizedTranslatorLabel(translator: TextTranslators): String {
    return when (translator) {
        TextTranslators.MLKIT -> stringResource(ATMR.strings.translator_mlkit)
        TextTranslators.GOOGLE -> stringResource(ATMR.strings.translator_google)
        TextTranslators.GEMINI -> stringResource(ATMR.strings.translator_gemini)
        TextTranslators.GROQ -> stringResource(ATMR.strings.translator_groq)
        TextTranslators.DEEPL -> stringResource(ATMR.strings.translator_deepl)
        TextTranslators.AZURE_TRANSLATOR -> stringResource(ATMR.strings.translator_azure)
        TextTranslators.DEEPSEEK -> stringResource(ATMR.strings.translator_deepseek)
        TextTranslators.LIBRE_TRANSLATE -> stringResource(ATMR.strings.translator_libretranslate)
        TextTranslators.CUSTOM_OPENAI -> stringResource(ATMR.strings.translator_custom_openai)
        TextTranslators.MYMEMORY -> stringResource(ATMR.strings.translator_mymemory)
    }
}

@Composable
internal fun localizedFallbackLabel(fallback: TranslationFallbackEngine): String {
    return when (fallback) {
        TranslationFallbackEngine.NONE -> stringResource(ATMR.strings.translation_fallback_none)
        TranslationFallbackEngine.ML_KIT -> stringResource(ATMR.strings.translator_mlkit)
        TranslationFallbackEngine.GOOGLE -> stringResource(ATMR.strings.translator_google)
        TranslationFallbackEngine.MYMEMORY -> stringResource(ATMR.strings.translator_mymemory)
    }
}

@Composable
internal fun localizedOcrEngineLabel(engine: OcrEngineType): String {
    return when (engine) {
        OcrEngineType.ML_KIT -> stringResource(ATMR.strings.ocr_mlkit)
        OcrEngineType.PADDLE_OCR -> stringResource(ATMR.strings.ocr_paddle_v6_local)
        OcrEngineType.AUTO_SMART -> stringResource(ATMR.strings.ocr_auto_smart_local)
        OcrEngineType.DBNET_HYBRID -> stringResource(ATMR.strings.ocr_dbnet_hybrid)
        OcrEngineType.OCR_SPACE -> stringResource(ATMR.strings.ocr_space_api)
        OcrEngineType.GEMINI_VISION -> stringResource(ATMR.strings.ocr_gemini_vision_api)
        OcrEngineType.GOOGLE_CLOUD_VISION -> stringResource(ATMR.strings.ocr_google_vision_api)
        OcrEngineType.AZURE_AI_VISION -> stringResource(ATMR.strings.ocr_azure_vision_api)
        OcrEngineType.CUSTOM_VISION_API -> stringResource(ATMR.strings.ocr_custom_vision_api)
        OcrEngineType.PC_SERVER -> "Servidor no PC (placa de vídeo)"
    }
}

@Composable
internal fun localizedLlmModelsActionLabel(provider: TranslationLlmProvider): String {
    return when (provider) {
        TranslationLlmProvider.GROQ -> stringResource(ATMR.strings.pref_groq_models)
        TranslationLlmProvider.GEMINI -> stringResource(ATMR.strings.pref_gemini_models)
    }
}

/**
 * Builds credential, model, tutorial, and endpoint preferences for the active translator engine,
 * shared cleanly between Manga and Novel translation settings screens.
 */
@Composable
internal fun buildTranslatorCredentialPreferences(
    selectedEngine: TextTranslators,
    translationPreferences: TranslationPreferences,
    isNovel: Boolean,
    onLlmModelPicker: (TranslationLlmProvider, PreferenceData<String>) -> Unit,
    onOpenTutorial: (ApiProviderGuide) -> Unit,
): List<Preference.PreferenceItem<out Any, out Any>> {
    val engineSettings = translationEngineSettings(selectedEngine)
    val llmProvider = selectedEngine.llmProvider
    val items = mutableListOf<Preference.PreferenceItem<out Any, out Any>>()

    translatorToProviderId(selectedEngine)?.let(ApiProviderMetadata::get)?.let { guide ->
        items.add(
            Preference.PreferenceItem.TextPreference(
                title = stringResource(ATMR.strings.pref_engine_tutorial_title, guide.title),
                subtitle = guide.freeTierSummary,
                widget = {
                    IconButton(onClick = { onOpenTutorial(guide) }) {
                        Icon(
                            Icons.AutoMirrored.Outlined.HelpOutline,
                            contentDescription = stringResource(ATMR.strings.dialog_action_tutorial),
                        )
                    }
                },
                onClick = { onOpenTutorial(guide) },
            ),
        )
    }

    if (TranslationEngineSetting.LLM_API_KEY in engineSettings && llmProvider != null) {
        items.add(
            Preference.PreferenceItem.EditTextPreference(
                preference = translationPreferences.llmApiKey(llmProvider),
                subtitle = stringResource(ATMR.strings.pref_sub_engine_api_key),
                title = stringResource(ATMR.strings.pref_engine_api_key),
            ),
        )
    }

    if (TranslationEngineSetting.LLM_MODEL in engineSettings && llmProvider != null) {
        val modelPref = if (isNovel) {
            translationPreferences.novelLlmModel(llmProvider)
        } else {
            translationPreferences.llmModel(llmProvider)
        }
        val title = if (isNovel) {
            stringResource(ATMR.strings.pref_engine_model_novel)
        } else {
            stringResource(ATMR.strings.pref_engine_model)
        }
        items.add(
            Preference.PreferenceItem.EditTextPreference(
                preference = modelPref,
                title = title,
                secondaryActionLabel = localizedLlmModelsActionLabel(llmProvider),
                onSecondaryAction = { onLlmModelPicker(llmProvider, modelPref) },
            ),
        )
    }

    if (TranslationEngineSetting.DEEPL_API_KEY in engineSettings) {
        items.add(
            Preference.PreferenceItem.EditTextPreference(
                preference = translationPreferences.deepLApiKey(),
                subtitle = stringResource(ATMR.strings.pref_sub_deepl_api_key),
                title = stringResource(ATMR.strings.pref_deepl_api_key),
            ),
        )
    }

    when (selectedEngine) {
        TextTranslators.AZURE_TRANSLATOR -> {
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.azureTranslatorApiKey(),
                    title = stringResource(ATMR.strings.pref_azure_key),
                    subtitle = stringResource(ATMR.strings.pref_azure_key_sub),
                ),
            )
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.azureTranslatorRegion(),
                    title = stringResource(ATMR.strings.pref_azure_region),
                ),
            )
        }
        TextTranslators.DEEPSEEK -> {
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.deepSeekApiKey(),
                    title = stringResource(ATMR.strings.pref_deepseek_key),
                ),
            )
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.deepSeekModel(),
                    title = stringResource(ATMR.strings.pref_deepseek_model),
                ),
            )
        }
        TextTranslators.LIBRE_TRANSLATE -> {
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.libreTranslateUrl(),
                    title = stringResource(ATMR.strings.pref_libre_url),
                ),
            )
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.libreTranslateApiKey(),
                    title = stringResource(ATMR.strings.pref_libre_key),
                ),
            )
        }
        TextTranslators.CUSTOM_OPENAI -> {
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.customOpenAiEndpoint(),
                    title = stringResource(ATMR.strings.pref_custom_openai_url),
                ),
            )
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.customOpenAiModel(),
                    title = stringResource(ATMR.strings.pref_custom_openai_model),
                ),
            )
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.customOpenAiApiKey(),
                    title = stringResource(ATMR.strings.pref_custom_openai_key),
                ),
            )
        }
        TextTranslators.MYMEMORY -> {
            items.add(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.myMemoryEmail(),
                    title = stringResource(ATMR.strings.pref_mymemory_email),
                    subtitle = stringResource(ATMR.strings.pref_mymemory_email_sub),
                ),
            )
        }
        else -> Unit
    }

    return items
}

@Composable
internal fun localizedEngineModeBadge(isLocalOffline: Boolean): String {
    return if (isLocalOffline) {
        stringResource(ATMR.strings.dialog_badge_offline)
    } else {
        stringResource(ATMR.strings.dialog_online_api_section)
    }
}

@Composable
internal fun localizedEnginePricingTag(isLocalOffline: Boolean, requiresApiKey: Boolean): String {
    return when {
        isLocalOffline -> stringResource(ATMR.strings.dialog_local_offline_free)
        requiresApiKey -> stringResource(ATMR.strings.dialog_badge_api_key)
        else -> stringResource(ATMR.strings.dialog_badge_free)
    }
}
