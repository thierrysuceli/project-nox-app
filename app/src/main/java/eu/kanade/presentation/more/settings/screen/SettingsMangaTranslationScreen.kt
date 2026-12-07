package eu.kanade.presentation.more.settings.screen

import kotlinx.coroutines.launch
import eu.kanade.tachiyomi.util.system.toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.TranslateRemoteModel
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.translation.TranslationConcurrencyController
import eu.kanade.translation.TranslationQueueStore
import eu.kanade.translation.api.ApiCredentialsStore
import eu.kanade.translation.api.ApiProviderGuide
import eu.kanade.translation.api.ApiProviderMetadata
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.recognizer.OcrEngineCatalog
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslationFallbackEngine
import eu.kanade.translation.translator.TranslatorEngineCatalog
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.tasks.await
import tachiyomi.core.common.preference.Preference as PreferenceData
import tachiyomi.domain.translation.TranslationLlmProvider
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.i18n.at.ATMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

object SettingsMangaTranslationScreen : SearchableSettings {

    @Suppress("unused")
    private fun readResolve(): Any = SettingsMangaTranslationScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = ATMR.strings.pref_manga_translation_title

    @Composable
    override fun getPreferences(): List<Preference> {
        val translationPreferences = remember { Injekt.get<TranslationPreferences>() }
        val navigator = LocalNavigator.currentOrThrow

        var llmModelPickerTarget by remember {
            mutableStateOf<Pair<TranslationLlmProvider, PreferenceData<String>>?>(null)
        }
        var showOcrSelector by remember { mutableStateOf(false) }
        var showTranslatorSelector by remember { mutableStateOf(false) }
        var tutorialGuide by remember { mutableStateOf<ApiProviderGuide?>(null) }

        llmModelPickerTarget?.let { (provider, targetPreference) ->
            val apiKey by translationPreferences.llmApiKey(provider).collectAsState()
            when (provider) {
                TranslationLlmProvider.GROQ -> GroqModelsDialog(
                    preference = targetPreference,
                    apiKey = apiKey,
                    onDismissRequest = { llmModelPickerTarget = null },
                )
                TranslationLlmProvider.GEMINI -> GeminiModelsDialog(
                    preference = targetPreference,
                    apiKey = apiKey,
                    onDismissRequest = { llmModelPickerTarget = null },
                )
            }
        }
        if (showOcrSelector) {
            val activeOcr = OcrEngineType.fromPref(translationPreferences.ocrEngine())
            OcrEngineSelectorDialog(
                selectedType = activeOcr,
                onSelect = { selected -> translationPreferences.ocrEngine().set(selected.preferenceValue) },
                onDismissRequest = { showOcrSelector = false },
            )
        }
        if (showTranslatorSelector) {
            val idx by translationPreferences.translationEngine().collectAsState()
            val consent by translationPreferences.onlineTranslationConsentGranted().collectAsState()
            val selected = TextTranslators.entries.getOrNull(idx) ?: TextTranslators.GOOGLE
            TranslatorEngineSelectorDialog(
                selectedEngine = selected,
                isNovel = false,
                onSelect = { engine -> translationPreferences.translationEngine().set(engine.ordinal) },
                onDismissRequest = { showTranslatorSelector = false },
                onlineConsentGranted = consent,
                onGrantOnlineConsent = {
                    translationPreferences.onlineTranslationConsentGranted().set(true)
                    translationPreferences.onlineTranslationConsentPrompted().set(true)
                },
            )
        }
        tutorialGuide?.let { guide ->
            ApiProviderTutorialDialog(guide = guide, onDismissRequest = { tutorialGuide = null })
        }

        val toLangRaw by translationPreferences.translateToLanguage().collectAsState()
        val translatorIdx by translationPreferences.translationEngine().collectAsState()
        var targetOfflinePackMissing by remember { mutableStateOf(false) }
        LaunchedEffect(toLangRaw, translatorIdx) {
            val isLocalTranslator = (TextTranslators.entries.getOrNull(translatorIdx) ?: TextTranslators.MLKIT) == TextTranslators.MLKIT
            if (!isLocalTranslator) {
                targetOfflinePackMissing = false
                return@LaunchedEffect
            }
            val langEnum = runCatching { TextTranslatorLanguage.valueOf(toLangRaw) }.getOrNull()
            val mlTag = langEnum?.let { TranslateLanguage.fromLanguageTag(it.code) }
            if (mlTag == null) {
                targetOfflinePackMissing = false
                return@LaunchedEffect
            }
            val downloaded = runCatching {
                RemoteModelManager.getInstance()
                    .getDownloadedModels(TranslateRemoteModel::class.java)
                    .await()
                    .map { it.language }
                    .toSet()
            }.getOrNull()
            targetOfflinePackMissing = downloaded != null && mlTag !in downloaded
        }

        return listOf(
            getPrimaryLanguagesGroup(translationPreferences),
            getPrimaryTranslationGroup(
                translationPreferences = translationPreferences,
                targetOfflinePackMissing = targetOfflinePackMissing,
                onOpenOcrSelector = { showOcrSelector = true },
                onOpenTranslatorSelector = { showTranslatorSelector = true },
                onLlmModelPicker = { provider, pref -> llmModelPickerTarget = provider to pref },
                onOpenModels = { navigator.push(SettingsOcrModelsScreen) },
                onOpenTutorial = { tutorialGuide = it },
            ),
            getPrimaryAutomationAndLookGroup(translationPreferences),
            getCloudPacksGroup(translationPreferences),
            Preference.PreferenceItem.TextPreference(
                title = stringResource(ATMR.strings.pref_translation_advanced_entry),
                subtitle = stringResource(ATMR.strings.pref_translation_advanced_entry_sub),
                onClick = { navigator.push(SettingsMangaAdvancedTranslationScreen) },
            ),
        )
    }

    @Composable
    private fun getPrimaryLanguagesGroup(
        translationPreferences: TranslationPreferences,
    ): Preference.PreferenceGroup {
        val fromEntries = buildMap {
            put(TranslationPreferences.AUTO_SOURCE_LANGUAGE, stringResource(ATMR.strings.language_auto))
            TextRecognizerLanguage.entries.forEach { lang ->
                put(lang.name, localizedSourceLanguageLabel(lang))
            }
        }.toImmutableMap()
        val toEntries = localizedTargetLanguageEntries()
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_setup),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.translateFromLanguage(),
                    title = stringResource(ATMR.strings.pref_translate_from),
                    entries = fromEntries,
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.translateToLanguage(),
                    title = stringResource(ATMR.strings.pref_translate_to),
                    entries = toEntries,
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.ocrReadingOrderMode(),
                    title = stringResource(ATMR.strings.pref_ocr_reading_order),
                    entries = mapOf(
                        0 to stringResource(ATMR.strings.pref_ocr_order_auto),
                        1 to stringResource(ATMR.strings.pref_ocr_order_rtl),
                        2 to stringResource(ATMR.strings.pref_ocr_order_ltr),
                    ).toImmutableMap(),
                ),
            ),
        )
    }

    @Composable
    private fun getPrimaryTranslationGroup(
        translationPreferences: TranslationPreferences,
        targetOfflinePackMissing: Boolean,
        onOpenOcrSelector: () -> Unit,
        onOpenTranslatorSelector: () -> Unit,
        onLlmModelPicker: (TranslationLlmProvider, PreferenceData<String>) -> Unit,
        onOpenModels: () -> Unit,
        onOpenTutorial: (ApiProviderGuide) -> Unit,
    ): Preference.PreferenceGroup {
        val selectedIndex by translationPreferences.translationEngine().collectAsState()
        val selectedEngine = TextTranslators.entries.getOrNull(selectedIndex) ?: TextTranslators.GOOGLE
        val catalogEntry = TranslatorEngineCatalog.byOrdinal(selectedEngine.ordinal)
        val llmProvider = selectedEngine.llmProvider
        LaunchedEffect(llmProvider) {
            llmProvider?.let(translationPreferences::migrateLegacyLlmSettings)
        }

        val activeValue by translationPreferences.ocrEngine().collectAsState()
        val activeOcr = OcrEngineType.fromPreferenceValue(activeValue)
        val activeRating = OcrEngineCatalog.get(activeOcr)
        val ocrGuide = ocrTypeToProviderId(activeOcr)?.let(ApiProviderMetadata::get)

        val items = buildList<Preference.PreferenceItem<out Any, out Any>> {
            add(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_translator_active),
                    subtitle = "${localizedTranslatorLabel(selectedEngine)} • ${localizedEngineModeBadge(catalogEntry.isLocalOffline)}",
                    onClick = onOpenTranslatorSelector,
                ),
            )
            if (!selectedEngine.isLocalOffline) {
                add(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = translationPreferences.onlineTranslationConsentGranted(),
                        title = stringResource(ATMR.strings.pref_online_consent_title),
                        subtitle = stringResource(ATMR.strings.pref_online_consent_sub),
                    ),
                )
            }
            addAll(
                buildTranslatorCredentialPreferences(
                    selectedEngine = selectedEngine,
                    translationPreferences = translationPreferences,
                    isNovel = false,
                    onLlmModelPicker = onLlmModelPicker,
                    onOpenTutorial = onOpenTutorial,
                ),
            )
            add(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_ocr_active_engine),
                    subtitle = "${localizedOcrEngineLabel(activeOcr)} • ${localizedEngineModeBadge(activeRating.isLocalOffline)}",
                    widget = ocrGuide?.let { guide ->
                        {
                            IconButton(onClick = { onOpenTutorial(guide) }) {
                                Icon(
                                    Icons.AutoMirrored.Outlined.HelpOutline,
                                    contentDescription = stringResource(ATMR.strings.dialog_action_tutorial),
                                )
                            }
                        }
                    },
                    onClick = onOpenOcrSelector,
                ),
            )
            add(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_translation_offline_models_title),
                    subtitle = if (targetOfflinePackMissing) {
                        stringResource(ATMR.strings.pref_translation_missing_offline_pack_sub)
                    } else {
                        stringResource(ATMR.strings.pref_translation_offline_models_summary)
                    },
                    onClick = onOpenModels,
                ),
            )
        }
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_engine),
            preferenceItems = items.toImmutableList(),
        )
    }

    /** Fork: translation packs shared through the cloud (cronos-nuvem). */
    @Composable
    private fun getCloudPacksGroup(
        translationPreferences: TranslationPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = "Traduções na nuvem",
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.cloudPacksUrl(),
                    title = "Endereço da nuvem",
                    subtitle = "%s\nCapítulos que alguém já traduziu abrem na hora, sem OCR nem IA",
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.cloudPacksPassword(),
                    title = "Senha da nuvem",
                    subtitle = "Passada pelos desenvolvedores",
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.cloudPacksNickname(),
                    title = "Seu apelido",
                    subtitle = "%s\nAparece nas traduções que você compartilhar",
                ),
            ),
        )
    }

    @Composable
    private fun getPrimaryAutomationAndLookGroup(
        translationPreferences: TranslationPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_layout_inpaint),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.autoTranslateAfterDownload(),
                    title = stringResource(ATMR.strings.pref_auto_translate_download),
                    subtitle = stringResource(ATMR.strings.pref_auto_translate_download_sub),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.liveTranslateOnline(),
                    title = "Sempre traduzir ao ler online",
                    subtitle = "Todo capítulo online em outra língua abre traduzindo ao vivo, sem precisar do botão no capítulo",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.liveTranslateWholeChapter(),
                    title = "Traduzir o capítulo inteiro",
                    subtitle = "Ao ler traduzindo ao vivo, traduz todas as páginas do capítulo de uma vez, não só as próximas. Bom para compartilhar na nuvem",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.keepStylizedOriginal(),
                    title = "Manter efeitos e logos originais",
                    subtitle = "Onomatopeias e letras estilizadas ficam como no desenho, com a tradução numa legenda pequena ao lado",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.fontPerBalloonType(),
                    title = "Fonte por tipo de balão",
                    subtitle = "Gritos, caixas de narração/sistema e efeitos usam fontes diferentes da fala normal",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.blendLetteringIntoArt(),
                    title = "Mesclar letra com o desenho (experimental)",
                    subtitle = "Dá à tradução o granulado do scan e a borda da letra original, para não parecer colada por cima",
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.balloonContourFitting(),
                    title = stringResource(ATMR.strings.pref_balloon_contour_fitting),
                    subtitle = stringResource(ATMR.strings.pref_balloon_contour_fitting_sub),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.translateSoundEffects(),
                    title = stringResource(ATMR.strings.pref_translate_sound_effects),
                    subtitle = stringResource(ATMR.strings.pref_translate_sound_effects_summary),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.translationFont(),
                    title = stringResource(ATMR.strings.pref_reader_font),
                    entries = TranslationFont.selectableEntries
                        .associate { it.preferenceValue to it.label }
                        .toImmutableMap(),
                ),
            ),
        )
    }
}

object SettingsMangaAdvancedTranslationScreen : SearchableSettings {

    @Suppress("unused")
    private fun readResolve(): Any = SettingsMangaAdvancedTranslationScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = ATMR.strings.pref_translation_advanced_entry

    @Composable
    override fun getPreferences(): List<Preference> {
        val translationPreferences = remember { Injekt.get<TranslationPreferences>() }
        val context = LocalContext.current
        val queueStore = remember(context) { TranslationQueueStore(File(context.filesDir, "translation_queue.json")) }
        var showRatingsDialog by remember { mutableStateOf(false) }
        var apiManagerInitialProvider by remember { mutableStateOf<String?>(null) }
        var showApiManager by remember { mutableStateOf(false) }

        if (showRatingsDialog) {
            EngineComparisonCatalogDialog(onDismissRequest = { showRatingsDialog = false })
        }
        if (showApiManager) {
            ApiCredentialManagerDialog(
                preferences = translationPreferences,
                initialProviderId = apiManagerInitialProvider,
                onDismissRequest = { showApiManager = false },
            )
        }

        return listOf(
            getCleanupAndVisionGroup(translationPreferences),
            getDownloadRulesGroup(translationPreferences, queueStore),
            getOfflineAndFallbackGroup(translationPreferences),
            getPerformanceAndToolsGroup(
                translationPreferences = translationPreferences,
                onOpenApiManager = { providerId ->
                    apiManagerInitialProvider = providerId
                    showApiManager = true
                },
                onOpenRatings = { showRatingsDialog = true },
            ),
        )
    }

    @Composable
    private fun getCleanupAndVisionGroup(
        translationPreferences: TranslationPreferences,
    ): Preference.PreferenceGroup {
        val activeValue by translationPreferences.ocrEngine().collectAsState()
        val activeOcr = OcrEngineType.fromPreferenceValue(activeValue)
        val searchContext = LocalContext.current
        val searchScope = androidx.compose.runtime.rememberCoroutineScope()
        val pcServerKey by translationPreferences.ocrPcServerKey().collectAsState()
        val items = buildList<Preference.PreferenceItem<out Any, out Any>> {
            add(
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.hybridInpainting(),
                    title = stringResource(ATMR.strings.pref_hybrid_inpainting),
                    subtitle = stringResource(ATMR.strings.pref_hybrid_inpainting_sub),
                ),
            )
            add(
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.inpainterAot(),
                    title = stringResource(ATMR.strings.pref_inpainter_aot_title),
                    subtitle = stringResource(ATMR.strings.pref_inpainter_aot_sub),
                ),
            )
            when (activeOcr) {
                OcrEngineType.OCR_SPACE -> {
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrSpaceApiKey(),
                            title = stringResource(ATMR.strings.pref_ocr_space_key),
                            subtitle = stringResource(ATMR.strings.pref_ocr_space_key_sub),
                        ),
                    )
                    add(
                        Preference.PreferenceItem.ListPreference(
                            preference = translationPreferences.ocrSpaceEngine(),
                            title = stringResource(ATMR.strings.pref_ocr_space_version),
                            entries = mapOf(
                                "1" to stringResource(ATMR.strings.pref_ocr_space_v1),
                                "2" to stringResource(ATMR.strings.pref_ocr_space_v2),
                            ).toImmutableMap(),
                        ),
                    )
                }
                OcrEngineType.GEMINI_VISION -> {
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrGeminiApiKey(),
                            title = stringResource(ATMR.strings.pref_ocr_gemini_key),
                        ),
                    )
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrGeminiModel(),
                            title = stringResource(ATMR.strings.pref_ocr_gemini_model),
                        ),
                    )
                }
                OcrEngineType.GOOGLE_CLOUD_VISION -> {
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrGoogleVisionApiKey(),
                            title = stringResource(ATMR.strings.pref_ocr_google_vision_key),
                            subtitle = stringResource(ATMR.strings.pref_ocr_google_vision_key_sub),
                        ),
                    )
                }
                OcrEngineType.AZURE_AI_VISION -> {
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrAzureVisionEndpoint(),
                            title = stringResource(ATMR.strings.pref_ocr_azure_endpoint),
                        ),
                    )
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrAzureVisionApiKey(),
                            title = stringResource(ATMR.strings.pref_ocr_azure_key),
                        ),
                    )
                }
                OcrEngineType.CUSTOM_VISION_API -> {
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrCustomEndpoint(),
                            title = stringResource(ATMR.strings.pref_ocr_custom_endpoint),
                        ),
                    )
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrCustomModel(),
                            title = stringResource(ATMR.strings.pref_ocr_custom_model),
                        ),
                    )
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrCustomApiKey(),
                            title = stringResource(ATMR.strings.pref_ocr_custom_key),
                        ),
                    )
                }
                OcrEngineType.PC_SERVER -> {
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrPcServerUrl(),
                            title = "Endereço do servidor no PC",
                            subtitle = "%s\nPode ser só o IP (192.168.0.5). Vários separados por vírgula: o de casa e o do " +
                                "Tailscale (100.x.x.x) para usar fora de casa; o app usa o que responder.",
                        ),
                    )
                    add(
                        Preference.PreferenceItem.TextPreference(
                            title = "Procurar servidor no Wi-Fi",
                            subtitle = "Acha o PC sozinho (servidor ligado, mesmo Wi-Fi) e preenche o endereço",
                            onClick = {
                                searchScope.launch {
                                    val found = eu.kanade.translation.recognizer.online.PcServerConnection.discover()
                                    if (found.isEmpty()) {
                                        searchContext.toast("Nenhum servidor achado. O servidor está ligado e o celular no mesmo Wi-Fi?")
                                    } else {
                                        val typed = eu.kanade.translation.recognizer.online.PcServerConnection
                                            .candidates(translationPreferences.ocrPcServerUrl().get())
                                            .filterNot { it.contains("10.0.2.2") }
                                        translationPreferences.ocrPcServerUrl().set((found + typed).distinct().joinToString(", "))
                                        eu.kanade.translation.recognizer.online.PcServerConnection.forget()
                                        val password = translationPreferences.ocrPcServerPassword().get().trim()
                                        if (password.isEmpty()) {
                                            searchContext.toast(
                                                "Servidor achado: ${found.first()}. Agora digite em \"Senha do servidor\" " +
                                                    "os 6 números que aparecem na janela do servidor no PC.",
                                                android.widget.Toast.LENGTH_LONG,
                                            )
                                        } else {
                                            val result = eu.kanade.translation.recognizer.online.PcServerConnection.pairNow(
                                                eu.kanade.translation.translator.TranslationNetworkHelper.sharedClient,
                                                translationPreferences,
                                                password,
                                            )
                                            searchContext.toast(result.message(found.first()), android.widget.Toast.LENGTH_LONG)
                                        }
                                    }
                                }
                            },
                        ),
                    )
                    add(
                        Preference.PreferenceItem.EditTextPreference(
                            preference = translationPreferences.ocrPcServerPassword(),
                            title = "Senha do servidor",
                            subtitle = "6 números que aparecem na janela do servidor",
                            onValueChanged = { newValue ->
                                val password = newValue.trim()
                                if (password.isNotEmpty()) {
                                    searchScope.launch {
                                        val result = eu.kanade.translation.recognizer.online.PcServerConnection.pairNow(
                                            eu.kanade.translation.translator.TranslationNetworkHelper.sharedClient,
                                            translationPreferences,
                                            password,
                                        )
                                        searchContext.toast(result.message(null), android.widget.Toast.LENGTH_LONG)
                                    }
                                }
                                true
                            },
                        ),
                    )
                    add(
                        Preference.PreferenceItem.TextPreference(
                            title = if (pcServerKey.isNotBlank()) {
                                "Fora de casa: pareado"
                            } else {
                                "Fora de casa: não pareado (pareie uma vez no Wi-Fi de casa)"
                            },
                            subtitle = if (pcServerKey.isNotBlank()) {
                                "Fora de casa o app acha o servidor pela internet sozinho (servidor ligado no PC)"
                            } else {
                                "No Wi-Fi de casa, com o servidor ligado: \"Procurar servidor no Wi-Fi\" e coloque a senha"
                            },
                        ),
                    )
                }
                else -> Unit
            }
        }
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_ocr),
            preferenceItems = items.toImmutableList(),
        )
    }

    @Composable
    private fun getDownloadRulesGroup(
        translationPreferences: TranslationPreferences,
        queueStore: TranslationQueueStore,
    ): Preference.PreferenceGroup {
        val context = androidx.compose.ui.platform.LocalContext.current
        val jobs = remember(queueStore) { queueStore.loadAll() }
        val activeJobs = jobs.count {
            it.state.name in setOf(
                "PENDING",
                "EXTRACTING_OCR",
                "TRANSLATING",
                "RENDERING",
                "FINALIZING",
                "WAITING_NETWORK",
                "WAITING_TRANSLATOR",
                "PAUSED",
            )
        }
        val completedJobs = jobs.count { it.state.name == "COMPLETED" }
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_download_auto_translate),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.MultiSelectListPreference(
                    preference = translationPreferences.autoTranslateSourceLanguages(),
                    title = stringResource(ATMR.strings.pref_auto_translate_sources),
                    entries = mapOf(
                        "en" to "${stringResource(ATMR.strings.language_english)} (en)",
                        "ja" to "${stringResource(ATMR.strings.language_japanese)} (ja)",
                        "ko" to "${stringResource(ATMR.strings.language_korean)} (ko)",
                        "zh" to "${stringResource(ATMR.strings.language_chinese)} (zh)",
                    ).toImmutableMap(),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.autoTranslateOnlyWifi(),
                    title = stringResource(ATMR.strings.pref_auto_translate_wifi),
                    subtitle = stringResource(ATMR.strings.pref_auto_translate_wifi_sub),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.autoTranslateOnlyCharging(),
                    title = stringResource(ATMR.strings.pref_auto_translate_charging),
                    subtitle = stringResource(ATMR.strings.pref_auto_translate_charging_sub),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.autoTranslateMaxParallelPages(),
                    title = stringResource(ATMR.strings.pref_auto_translate_parallel),
                    entries = mapOf(
                        TranslationConcurrencyController.AUTO_PARALLEL_VALUE to stringResource(
                            ATMR.strings.pref_auto_translate_parallel_auto,
                            TranslationConcurrencyController.recommendedAutoParallelPages(context),
                        ),
                        1 to stringResource(ATMR.strings.pref_auto_translate_parallel_1),
                        2 to stringResource(ATMR.strings.pref_auto_translate_parallel_2),
                        3 to stringResource(ATMR.strings.pref_auto_translate_parallel_3),
                        4 to stringResource(ATMR.strings.pref_auto_translate_parallel_4),
                        5 to stringResource(ATMR.strings.pref_auto_translate_parallel_5),
                        6 to stringResource(ATMR.strings.pref_auto_translate_parallel_6),
                        8 to stringResource(ATMR.strings.pref_auto_translate_parallel_8),
                        10 to stringResource(ATMR.strings.pref_auto_translate_parallel_10),
                        12 to stringResource(ATMR.strings.pref_auto_translate_parallel_12),
                    ).toImmutableMap(),
                ),
                Preference.PreferenceItem.InfoPreference(
                    title = stringResource(ATMR.strings.pref_auto_translate_queue_status, activeJobs, completedJobs),
                ),
            ),
        )
    }

    @Composable
    private fun getOfflineAndFallbackGroup(
        translationPreferences: TranslationPreferences,
    ): Preference.PreferenceGroup {
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_offline_fallback),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.translationStrictOfflineMode(),
                    title = stringResource(ATMR.strings.pref_strict_offline),
                    subtitle = stringResource(ATMR.strings.pref_strict_offline_sub),
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.translationFallbackEngine(),
                    title = stringResource(ATMR.strings.pref_translation_fallback),
                    entries = TranslationFallbackEngine.entries
                        .associate { it.preferenceValue to localizedFallbackLabel(it) }
                        .toImmutableMap(),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = translationPreferences.allowPaidKeyFallback(),
                    title = stringResource(ATMR.strings.pref_allow_paid_fallback),
                    subtitle = stringResource(ATMR.strings.pref_allow_paid_fallback_sub),
                ),
            ),
        )
    }

    @Composable
    private fun getPerformanceAndToolsGroup(
        translationPreferences: TranslationPreferences,
        onOpenApiManager: (String?) -> Unit,
        onOpenRatings: () -> Unit,
    ): Preference.PreferenceGroup {
        val selectedIndex by translationPreferences.translationEngine().collectAsState()
        val selectedEngine = TextTranslators.entries.getOrNull(selectedIndex) ?: TextTranslators.MLKIT
        val profilesJson by translationPreferences.apiCredentialProfilesJson().collectAsState()
        val storedProfilesCount = remember(profilesJson) {
            ApiCredentialsStore.loadAll(translationPreferences).size
        }
        return Preference.PreferenceGroup(
            title = stringResource(ATMR.strings.pref_group_advanced),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = translationPreferences.ocrPerformanceProfile(),
                    title = stringResource(ATMR.strings.pref_ocr_performance_profile),
                    entries = mapOf(
                        0 to stringResource(ATMR.strings.pref_ocr_perf_auto),
                        1 to stringResource(ATMR.strings.pref_ocr_perf_lite),
                        2 to stringResource(ATMR.strings.pref_ocr_perf_quality),
                    ).toImmutableMap(),
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.translationEngineTemperature(),
                    title = stringResource(ATMR.strings.pref_engine_temperature),
                ),
                Preference.PreferenceItem.EditTextPreference(
                    preference = translationPreferences.translationEngineMaxOutputTokens(),
                    title = stringResource(ATMR.strings.pref_engine_max_output),
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_translation_api_manager_title),
                    subtitle = stringResource(ATMR.strings.pref_translation_api_manager_summary, storedProfilesCount),
                    onClick = { onOpenApiManager(translatorToProviderId(selectedEngine)) },
                ),
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(ATMR.strings.pref_translation_engine_catalog_title),
                    subtitle = stringResource(ATMR.strings.pref_translation_engine_catalog_summary),
                    onClick = onOpenRatings,
                ),
            ),
        )
    }
}
