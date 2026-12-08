package eu.kanade.translation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.INovelSource
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.translation.data.TranslationProvider
import eu.kanade.translation.detection.AotInpaintClient
import eu.kanade.translation.detection.AotInpaintResult
import eu.kanade.translation.detection.AotPageInpainter
import eu.kanade.translation.detection.DbnetNotification
import eu.kanade.translation.memory.AniListGlossarySeeder
import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.model.CURRENT_TRANSLATION_GEOMETRY_VERSION
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.movedBy
import eu.kanade.translation.model.Translation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationBlockGrouper
import eu.kanade.translation.model.TranslationLayoutCollisionResolver
import eu.kanade.translation.model.TranslationPageFontNormalizer
import eu.kanade.translation.model.TranslationProgress
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.TranslationStage
import eu.kanade.translation.model.normalizeTranslationText
import eu.kanade.translation.model.withReliableSourceMetrics
import eu.kanade.translation.recognizer.OcrBalloon
import eu.kanade.translation.recognizer.OcrEngineFactory
import eu.kanade.translation.recognizer.OcrEngineManager
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.OcrImage
import eu.kanade.translation.recognizer.OcrPage
import eu.kanade.translation.live.LivePageResult
import eu.kanade.translation.live.LiveRefinement
import eu.kanade.translation.recognizer.OcrTextBlock
import eu.kanade.translation.recognizer.ServerBalloonGeometry
import eu.kanade.translation.recognizer.SpeechBubbleAnalyzer
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.recognizer.WebtoonBubbleAnalysisPlanner
import eu.kanade.translation.recognizer.online.PcServerOcrEngine
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.TextTranslator
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslationFailureCategory
import eu.kanade.translation.translator.TranslationProviderException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import logcat.LogPriority
import mihon.core.archive.archiveReader
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchUI
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.i18n.at.ATMR
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Format
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

internal data class TextTranslatorConfiguration(
    val primaryEngine: Int,
    val fallbackEngine: Int,
    val fromLang: TextRecognizerLanguage,
    val toLang: TextTranslatorLanguage,
    val model: String,
    val apiKey: String,
    val temperature: String,
    val maxOutputTokens: String,
    val deepLApiKey: String,
    val strictOfflineMode: Boolean,
) {
    companion object {
        fun from(
            preferences: TranslationPreferences,
            fromLang: TextRecognizerLanguage,
            toLang: TextTranslatorLanguage,
        ): TextTranslatorConfiguration {
            val primaryEngine = preferences.translationEngine().get()
            val llmProvider = TextTranslators.entries.getOrNull(primaryEngine)?.llmProvider
            llmProvider?.let(preferences::migrateLegacyLlmSettings)
            return TextTranslatorConfiguration(
                primaryEngine = primaryEngine,
                fallbackEngine = preferences.translationFallbackEngine().get(),
                fromLang = fromLang,
                toLang = toLang,
                model = llmProvider?.let { preferences.llmModel(it).get() }.orEmpty(),
                apiKey = llmProvider?.let { preferences.llmApiKey(it).get() }.orEmpty(),
                temperature = preferences.translationEngineTemperature().get(),
                maxOutputTokens = preferences.translationEngineMaxOutputTokens().get(),
                deepLApiKey = preferences.deepLApiKey().get(),
                strictOfflineMode = runCatching { preferences.translationStrictOfflineMode().get() }
                    .getOrDefault(false),
            )
        }
    }
}

data class ChapterStageTimings(
    val scenario: String,
    val ocrEngine: String,
    val translatorEngine: String,
    val pagesCount: Int,
    val translatedPagesCount: Int,
    val totalBlocksCount: Int,
    val translatableBlocksCount: Int,
    val inpaintedBlocksCount: Int,
    val outputBytes: Long,
    val ocrInitMs: Long,
    val ocrRecognizeMs: Long,
    val bubbleAnalysisMs: Long,
    val queueAndCacheIoMs: Long,
    val textTranslationMs: Long,
    val groupingAndLayoutMs: Long,
    val inpaintAotMs: Long,
    val inpaintOpenCvMs: Long,
    val fileWriteMs: Long,
    val totalChapterMs: Long,
)

class ChapterTranslator(
    private val context: Context,
    private val provider: TranslationProvider,
    private val downloadProvider: DownloadProvider = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val translationPreferences: TranslationPreferences = Injekt.get(),
    private val fileMutex: Mutex = Mutex(),
) {

    private val _queueState = MutableStateFlow<List<Translation>>(emptyList())
    val queueState = _queueState.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var translationJob: Job? = null

    private val notifier = TranslationNotifier(context)
    private val sessionLock = Any()
    private val queueLock = Any()
    private var completedChaptersInSession = 0
    private var totalChaptersInSession = 0

    val isRunning: Boolean
        get() = translationJob?.isActive == true

    @Volatile
    var isPaused: Boolean = false

    private val ocrEngineManager = OcrEngineManager { type, language ->
        eu.kanade.translation.detection.createExperimentalDbnetOcrEngine(
            context,
            OcrEngineFactory.create(context, type, language),
            enabled = { translationPreferences.dbnetExperimental().get() },
        )
    }
    private val aotInpaintClient = AotInpaintClient(context)
    private val activeInpaintJobs = AtomicInteger(0)
    private val translatorMutex = Mutex()
    private var textTranslator: TextTranslator? = null
    private var textTranslatorConfiguration: TextTranslatorConfiguration? = null
    private var textTranslatorOrigin: TranslationRequestOrigin? = null
    private var textTranslatorConsent: Boolean? = null

    private suspend fun ensureTextTranslator(
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        origin: TranslationRequestOrigin = TranslationRequestOrigin.USER_ACTION,
    ): TextTranslator = translatorMutex.withLock {
        val configuration = TextTranslatorConfiguration.from(
            preferences = translationPreferences,
            fromLang = fromLang,
            toLang = toLang,
        )
        val consent = runCatching { translationPreferences.onlineTranslationConsentGranted().get() }.getOrDefault(false)
        if (textTranslator == null ||
            textTranslatorConfiguration != configuration ||
            textTranslatorOrigin != origin ||
            textTranslatorConsent != consent
        ) {
            withContext(Dispatchers.IO) { textTranslator?.close() }
            textTranslator = TextTranslators.fromPref(translationPreferences.translationEngine())
                .build(translationPreferences, fromLang, toLang, origin)
            textTranslatorConfiguration = configuration
            textTranslatorOrigin = origin
            textTranslatorConsent = consent
        }
        requireNotNull(textTranslator)
    }

    /**
     * Fork: starts the once-per-manga AniList seeding of the learned glossary. Only for LLM engines (the only
     * ones that read the glossary prompt) and never in strict offline mode. Sends only the manga title.
     */
    private fun startGlossarySeeding(
        mangaTitle: String,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
    ): Job? = runCatching {
        val strictOffline = runCatching { translationPreferences.translationStrictOfflineMode().get() }.getOrDefault(false)
        if (strictOffline) return@runCatching null
        val engine = TextTranslators.entries.getOrNull(translationPreferences.translationEngine().get())
        if (engine == null || engine !in GLOSSARY_LLM_ENGINES) return@runCatching null
        AniListGlossarySeeder.seedInBackground(mangaTitle, fromLang, toLang)
    }.getOrNull()

    private val queueStore = TranslationQueueStore(java.io.File(context.filesDir, "translation_queue.json"))
    private val autoResumeAttemptsByChapter = ConcurrentHashMap<Long, Int>()
    private val queueWakeSignal = MutableStateFlow(0L)

    fun getPersistedQueueJobs(): List<PersistedTranslationJob> = queueStore.loadAll()

    fun getPersistedJobOrNull(chapterId: Long): PersistedTranslationJob? = queueStore.findJob(chapterId)

    fun start(): Boolean {
        if (isRunning || queueState.value.isEmpty()) return false
        val now = System.currentTimeMillis()
        val runnable = queueState.value.filter { translation ->
            translation.status != Translation.State.TRANSLATED &&
                !isWaitingForFutureResume(translation, now)
        }
        runnable.forEach {
            if (it.status != Translation.State.QUEUE) it.status = Translation.State.QUEUE
            if (it.progress.stage == TranslationStage.PAUSED ||
                it.progress.stage == TranslationStage.FAILED ||
                it.progress.stage == TranslationStage.IDLE ||
                (it.progress.stage == TranslationStage.WAITING_TRANSLATOR && (it.progress.resumeAtMs ?: 0L) <= now) ||
                (it.progress.stage == TranslationStage.WAITING_NETWORK && (it.progress.resumeAtMs ?: 0L) <= now)
            ) {
                it.updateProgress(
                    stage = TranslationStage.QUEUED,
                    completedPages = it.progress.completedPages,
                    totalPages = it.progress.totalPages,
                    progressPercent = it.progress.progressPercent,
                )
            }
        }
        isPaused = false
        if (runnable.isNotEmpty()) {
            launchTranslatorJob()
        }
        return runnable.isNotEmpty()
    }

    fun resumeChapterNow(chapterId: Long): Boolean {
        val target = queueState.value.find { it.chapter.id == chapterId } ?: return false
        autoResumeAttemptsByChapter.remove(chapterId)
        target.status = Translation.State.QUEUE
        target.updateProgress(
            stage = TranslationStage.QUEUED,
            completedPages = target.progress.completedPages,
            totalPages = target.progress.totalPages,
            progressPercent = target.progress.progressPercent,
            resumeAtMs = null,
            detailMessage = null,
        )
        queueStore.updateProgress(
            chapterId = chapterId,
            state = PersistedTranslationState.PENDING,
            resumeAtMs = null,
            errorMessage = null,
            forceFlush = true,
        )
        if (isRunning) {
            queueWakeSignal.value++
            return true
        }
        return start()
    }

    fun stop(reason: String? = null) {
        cancelTranslatorJob()
        queueState.value.filter { it.status == Translation.State.TRANSLATING }.forEach {
            it.status = Translation.State.ERROR
            it.updateProgress(
                stage = TranslationStage.FAILED,
                detailMessage = reason ?: it.progress.detailMessage,
            )
            queueStore.updateProgress(
                chapterId = it.chapter.id,
                state = PersistedTranslationState.FAILED,
                progressPercent = it.progress.progressPercent,
                errorMessage = reason,
            )
        }
        if (reason == null || !isPaused) releaseOcrEngineAsync()
        if (reason != null) return
        isPaused = false
    }

    internal fun stopOnSystemInterruption() {
        cancelTranslatorJob()
        queueState.value.filter { it.status == Translation.State.TRANSLATING }.forEach {
            it.status = Translation.State.QUEUE
            it.updateProgress(
                stage = TranslationStage.QUEUED,
                completedPages = it.progress.completedPages,
                totalPages = it.progress.totalPages,
                progressPercent = it.progress.progressPercent,
                resumeAtMs = null,
            )
            queueStore.updateProgress(
                chapterId = it.chapter.id,
                state = PersistedTranslationState.PENDING,
                completedStagePages = it.progress.completedPages,
                totalPages = it.progress.totalPages,
                progressPercent = it.progress.progressPercent,
                resumeAtMs = null,
                errorMessage = null,
            )
        }
        TranslationCache.flush()
        if (!isRunning) releaseOcrEngineAsync()
    }

    fun pause() {
        cancelTranslatorJob()
        queueState.value.filter { it.status == Translation.State.TRANSLATING }.forEach {
            it.status = Translation.State.QUEUE
            it.updateProgress(stage = TranslationStage.PAUSED)
            queueStore.updateProgress(
                chapterId = it.chapter.id,
                state = PersistedTranslationState.PAUSED,
                completedStagePages = it.progress.completedPages,
                totalPages = it.progress.totalPages,
                progressPercent = it.progress.progressPercent,
            )
        }
        isPaused = true
        TranslationCache.flush()
        releaseOcrEngineAsync()
    }

    internal fun trimMemory(level: Int) {
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            if (!isRunning) {
                ocrEngineManager.releaseAsyncOnMemoryPressure(scope)
            }
            return
        }
        TranslationConcurrencyController.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            TranslationCache.flush()
            if (!isRunning || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
                ocrEngineManager.releaseAsyncOnMemoryPressure(scope)
            }
        }
    }

    fun hasNonPausedResumableJobs(): Boolean {
        val inMemory = queueState.value.any {
            it.status != Translation.State.TRANSLATED &&
                it.status != Translation.State.ERROR &&
                it.progress.stage != TranslationStage.PAUSED
        }
        if (inMemory) return true
        return queueStore.resumableJobs().any { it.state != PersistedTranslationState.PAUSED }
    }

    fun wakeWaitingNetworkJobs(): Boolean {
        var woke = false
        queueState.value.forEach { pending ->
            if (pending.status == Translation.State.QUEUE &&
                pending.progress.stage == TranslationStage.WAITING_NETWORK
            ) {
                autoResumeAttemptsByChapter.remove(pending.chapter.id)
                pending.updateProgress(
                    stage = TranslationStage.QUEUED,
                    completedPages = pending.progress.completedPages,
                    totalPages = pending.progress.totalPages,
                    progressPercent = pending.progress.progressPercent,
                    resumeAtMs = null,
                    detailMessage = null,
                )
                queueStore.updateProgress(
                    chapterId = pending.chapter.id,
                    state = PersistedTranslationState.PENDING,
                    resumeAtMs = null,
                    errorMessage = null,
                    forceFlush = false,
                )
                woke = true
            }
        }
        if (woke) queueWakeSignal.value++
        return woke
    }

    suspend fun restorePersistedQueue(): Int = withContext(Dispatchers.IO) {
        val persisted = queueStore.resumableJobs()
        if (persisted.isEmpty()) return@withContext 0
        val getManga = Injekt.get<tachiyomi.domain.manga.interactor.GetManga>()
        val getChapter = Injekt.get<tachiyomi.domain.chapter.interactor.GetChapter>()
        var restored = 0
        persisted.forEach { job ->
            if (queueState.value.any { it.chapter.id == job.chapterId }) return@forEach
            val manga = getManga.await(job.mangaId)
            val chapter = getChapter.await(job.chapterId)
            val source = sourceManager.get(job.sourceId)
            if (manga == null || chapter == null || source == null) {
                queueStore.remove(job.chapterId)
                return@forEach
            }
            if (provider.findTranslationFile(chapter.name, chapter.scanlator, manga.title, source) != null) {
                queueStore.remove(job.chapterId)
                OcrChapterCheckpointStore.clear(context, job.chapterId)
                return@forEach
            }
            val fromLang = runCatching { TextRecognizerLanguage.valueOf(job.fromLangName) }
                .getOrDefault(TextRecognizerLanguage.ENGLISH)
            val toLang = runCatching { TextTranslatorLanguage.valueOf(job.toLangName) }
                .getOrDefault(TextTranslatorLanguage.PORTUGUESE)
            val origin = runCatching { TranslationRequestOrigin.valueOf(job.origin) }
                .getOrDefault(TranslationRequestOrigin.USER_ACTION)
            val restoredStage = when (job.state) {
                PersistedTranslationState.PENDING -> TranslationStage.QUEUED
                PersistedTranslationState.EXTRACTING_OCR -> TranslationStage.RECOGNIZING_TEXT
                PersistedTranslationState.TRANSLATING -> TranslationStage.TRANSLATING
                PersistedTranslationState.RENDERING -> TranslationStage.APPLYING_TRANSLATION
                PersistedTranslationState.FINALIZING -> TranslationStage.FINALIZING
                PersistedTranslationState.WAITING_NETWORK -> TranslationStage.WAITING_NETWORK
                PersistedTranslationState.WAITING_TRANSLATOR -> TranslationStage.WAITING_TRANSLATOR
                PersistedTranslationState.PAUSED -> TranslationStage.PAUSED
                PersistedTranslationState.FAILED -> TranslationStage.FAILED
                PersistedTranslationState.COMPLETED -> TranslationStage.COMPLETED
                PersistedTranslationState.CANCELLED -> TranslationStage.IDLE
            }
            val item = Translation(source, manga, chapter, fromLang, toLang, origin).apply {
                status = Translation.State.QUEUE
                updateProgress(
                    stage = restoredStage,
                    completedPages = job.completedStagePages.coerceAtLeast(job.completedPages.size),
                    totalPages = job.totalPages,
                    progressPercent = job.progressPercent,
                    resumeAtMs = job.resumeAtMs,
                    detailMessage = job.errorMessage,
                )
            }
            _queueState.update { existing ->
                if (existing.any { it.chapter.id == job.chapterId }) existing else existing + item
            }
            restored++
        }
        restored
    }

    fun clearQueue() {
        cancelTranslatorJob()
        releaseOcrEngineAsync()
        internalClearQueue()
    }

    internal fun stageProgressDemoEntries(
        manga: Manga,
        source: eu.kanade.tachiyomi.source.Source,
        chapters: List<Chapter>,
        stageSpecs: List<Triple<Translation.State, TranslationStage, Triple<Int, Int, Long?>>>,
    ) {
        val fromLang = TextRecognizerLanguage.ENGLISH
        val toLang = TextTranslatorLanguage.PORTUGUESE
        val demoItems = mutableListOf<Translation>()
        chapters.zip(stageSpecs).forEach { (chapter, spec) ->
            val (state, stage, counts) = spec
            val (completed, total, resumeAt) = counts
            val pct = when (stage) {
                TranslationStage.COMPLETED -> 100
                TranslationStage.WAITING_TRANSLATOR,
                TranslationStage.WAITING_NETWORK,
                TranslationStage.PAUSED,
                -> TranslationProgress.computeOverallPercent(TranslationStage.TRANSLATING, completed, total)
                else -> TranslationProgress.computeOverallPercent(stage, completed, total)
            }
            val t = Translation(source, manga, chapter, fromLang, toLang).apply {
                status = state
                updateProgress(
                    stage = stage,
                    completedPages = completed,
                    totalPages = total,
                    progressPercent = pct,
                    resumeAtMs = resumeAt,
                )
            }
            val pState = when (stage) {
                TranslationStage.QUEUED -> PersistedTranslationState.PENDING
                TranslationStage.RECOGNIZING_TEXT -> PersistedTranslationState.EXTRACTING_OCR
                TranslationStage.TRANSLATING -> PersistedTranslationState.TRANSLATING
                TranslationStage.APPLYING_TRANSLATION -> PersistedTranslationState.RENDERING
                TranslationStage.FINALIZING -> PersistedTranslationState.FINALIZING
                TranslationStage.WAITING_TRANSLATOR -> PersistedTranslationState.WAITING_TRANSLATOR
                TranslationStage.WAITING_NETWORK -> PersistedTranslationState.WAITING_NETWORK
                TranslationStage.PAUSED -> PersistedTranslationState.PAUSED
                TranslationStage.COMPLETED -> PersistedTranslationState.COMPLETED
                TranslationStage.FAILED -> PersistedTranslationState.FAILED
                TranslationStage.IDLE -> PersistedTranslationState.CANCELLED
            }
            queueStore.upsert(
                PersistedTranslationJob(
                    chapterId = chapter.id,
                    mangaId = manga.id,
                    mangaTitle = manga.title,
                    chapterName = chapter.name,
                    scanlator = chapter.scanlator,
                    sourceId = source.id,
                    fromLangName = fromLang.name,
                    toLangName = toLang.name,
                    state = pState,
                    completedStagePages = completed,
                    totalPages = total,
                    progressPercent = pct,
                    resumeAtMs = resumeAt,
                ),
            )
            if (stage != TranslationStage.COMPLETED && stage != TranslationStage.IDLE) {
                demoItems += t
            }
        }
        val chapterIds = chapters.map { it.id }.toSet()
        _queueState.update { existing -> existing.filterNot { it.chapter.id in chapterIds } + demoItems }
    }

    private fun isWaitingForFutureResume(translation: Translation, nowMs: Long): Boolean {
        val stage = translation.progress.stage
        return when (stage) {
            TranslationStage.PAUSED -> true
            TranslationStage.WAITING_TRANSLATOR -> (translation.progress.resumeAtMs ?: Long.MAX_VALUE) > nowMs
            TranslationStage.WAITING_NETWORK -> (translation.progress.resumeAtMs ?: 0L) > nowMs
            else -> false
        }
    }

    private fun launchTranslatorJob() {
        if (isRunning) return
        translationJob = scope.launch {
            val activeTranslationFlow = combine(queueState, queueWakeSignal) { queue, _ -> queue }
                .transformLatest { queue ->
                    while (true) {
                        val now = System.currentTimeMillis()
                        val activeTranslations = queue.asSequence().filter {
                            it.status.value <= Translation.State.TRANSLATING.value &&
                                !isWaitingForFutureResume(it, now)
                        }
                            .groupBy { it.source.id }.toList().take(5).map { (_, translations) -> translations.first() }
                        emit(activeTranslations)
                        if (activeTranslations.isEmpty()) break
                        combine(activeTranslations.map(Translation::statusFlow)) { states ->
                            states.contains(Translation.State.ERROR) ||
                                activeTranslations.any { isWaitingForFutureResume(it, System.currentTimeMillis()) }
                        }
                            .filter { it }.first()
                    }
                }
                .distinctUntilChanged()
            supervisorScope {
                val translationJobs = mutableMapOf<Translation, Job>()
                activeTranslationFlow.collectLatest { activeTranslations ->
                    translationJobs.filter { it.key !in activeTranslations }.forEach { (download, job) ->
                        job.cancel()
                        translationJobs.remove(download)
                    }
                    activeTranslations.filter { it !in translationJobs }.forEach { translation ->
                        translationJobs[translation] = launchTranslationJob(translation)
                    }
                }
            }
        }
    }

    private fun CoroutineScope.launchTranslationJob(translation: Translation) = launchIO {
        try {
            translateChapter(translation)
            if (translation.status == Translation.State.TRANSLATED) {
                synchronized(sessionLock) { completedChaptersInSession++ }
                removeFromQueue(translation)
            }
            if (areAllTranslationsFinished()) stop()
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e)
            stop()
        }
    }

    private fun cancelTranslatorJob() {
        translationJob?.cancel()
        translationJob = null
    }

    fun queueChapter(
        manga: Manga,
        chapter: Chapter,
        origin: TranslationRequestOrigin = TranslationRequestOrigin.USER_ACTION,
    ) {
        val source = sourceManager.get(manga.source)
            ?.takeIf { it !is AnimeSource && it !is INovelSource }
            ?: return
        synchronized(queueLock) {
            if (provider.findTranslationFile(chapter.name, chapter.scanlator, manga.title, source) != null) return
            val existing = queueState.value.find { it.chapter.id == chapter.id }
            if (existing != null) {
                if (existing.status == Translation.State.ERROR) {
                    removeFromQueue(existing)
                } else {
                    return
                }
            }
            val fromLang = TextRecognizerLanguage.fromPref(
                translationPreferences.translateFromLanguage(),
                sourceLangCode = source.lang,
            )
            val toLang = TextTranslatorLanguage.fromPref(translationPreferences.translateToLanguage())
            val ocrType = OcrEngineType.fromPref(translationPreferences.ocrEngine())
            if (!ocrType.supports(fromLang)) {
                launchUI { context.toast(ATMR.strings.error_paddle_ocr_english_only) }
                return
            }
            val engine = TextTranslators.fromPref(translationPreferences.translationEngine())
            if (engine == TextTranslators.MLKIT && !TextTranslatorLanguage.mlkitSupportedLanguages().contains(toLang)) {
                launchUI { context.toast(ATMR.strings.error_mlkit_language_unsupported) }
                return
            }
            addToQueue(Translation(source, manga, chapter, fromLang, toLang, origin), origin)
        }
    }

    private fun resolveChapterPath(translation: Translation): UniFile? {
        downloadProvider.findChapterDir(
            translation.chapter.name,
            translation.chapter.scanlator,
            translation.chapter.url,
            translation.manga.title,
            translation.source,
        )?.let { return it }

        val localSource = translation.source as? LocalSource ?: return null
        val sChapter = SChapter.create().apply {
            url = translation.chapter.url
            name = translation.chapter.name
        }
        return runCatching {
            when (val format = localSource.getFormat(sChapter)) {
                is Format.Directory -> format.file
                is Format.Archive -> format.file
                is Format.Epub, is Format.Pdf -> null
            }
        }.getOrNull()
    }

    private suspend fun translateChapter(translation: Translation) {
        val pipelineStart = System.nanoTime()
        val selectedOcrType = OcrEngineType.fromPref(translationPreferences.ocrEngine())
        var processedPages = 0
        var accumulatedOcrTimeMs = 0L
        translation.status = Translation.State.TRANSLATING
        translation.updateProgress(
            stage = TranslationStage.QUEUED,
            completedPages = 0,
            totalPages = 0,
            progressPercent = null,
        )
        var totalPageCount = 0
        try {
            val chapterNumber = synchronized(sessionLock) { completedChaptersInSession + 1 }
            notifier.onPreparing(translation.manga, translation.chapter.name, chapterNumber, currentSessionTotal())
            val translator = ensureTextTranslator(translation.fromLang, translation.toLang, translation.origin)
            // Fork: AniList character names for the learned glossary, fetched while OCR runs (once per manga).
            val glossarySeedJob = startGlossarySeeding(translation.manga.title, translation.fromLang, translation.toLang)
            val strictOcrGrouping = selectedOcrType == OcrEngineType.PADDLE_OCR || selectedOcrType == OcrEngineType.AUTO_SMART
            val readingOrderMode = runCatching { translationPreferences.ocrReadingOrderMode().get() }.getOrDefault(0)
            val translationMangaDir = provider.getMangaDir(translation.manga.title, translation.source)
            val saveFile = provider.getTranslationFileName(translation.chapter.name, translation.chapter.scanlator)
            val chapterPath = resolveChapterPath(translation)
                ?: error("O capítulo original não foi encontrado para tradução.")

            val pages = mutableMapOf<String, PageTranslation>()
            val analyzedKeys = Collections.synchronizedSet(mutableSetOf<String>())
            // Fork: balloon outlines from the PC server, kept so the post-translation grouping respects them too
            val serverBalloonsByPage = java.util.concurrent.ConcurrentHashMap<String, List<OcrBalloon>>()
            val chapterPages = getChapterPages(chapterPath)
            totalPageCount = chapterPages.pages.size
            val configuredParallel = runCatching {
                translationPreferences.autoTranslateMaxParallelPages().get()
            }.getOrDefault(TranslationConcurrencyController.AUTO_PARALLEL_VALUE)
            val initialSnapshot = TranslationConcurrencyController.captureSnapshot(context)
            val initialEffectiveParallel = resolveEffectiveParallelPages(configuredParallel, initialSnapshot)
            logcat(LogPriority.DEBUG) {
                "[NoxTranslation] effectiveParallelPages=$initialEffectiveParallel " +
                    "(configured=$configuredParallel, availMb=${initialSnapshot.availMemBytes / (1024L * 1024L)}, " +
                    "cores=${initialSnapshot.cpuCores}, thermal=${initialSnapshot.thermalStatus}, lowMem=${initialSnapshot.lowMemory})"
            }
            var inpaintedBlocksTotal = 0
            var accumulatedInpaintTimeMs = 0L

            chapterPages.use {
                val cachedCheckpoint = OcrChapterCheckpointStore.loadPartialIfValid(
                    context = context,
                    chapterId = translation.chapter.id,
                    ocrEngineName = selectedOcrType.name,
                    fromLangName = translation.fromLang.name,
                    pageCount = totalPageCount,
                )
                if (cachedCheckpoint != null && cachedCheckpoint.ocrCompleted) {
                    pages.putAll(cachedCheckpoint.pages)
                    analyzedKeys.addAll(
                        cachedCheckpoint.analyzedPageKeys.ifEmpty { cachedCheckpoint.pages.keys },
                    )
                    processedPages = totalPageCount
                    translation.updateProgress(
                        stage = if (cachedCheckpoint.translationCompleted) {
                            TranslationStage.APPLYING_TRANSLATION
                        } else {
                            TranslationStage.TRANSLATING
                        },
                        completedPages = if (cachedCheckpoint.translationCompleted) totalPageCount else 0,
                        totalPages = totalPageCount,
                        progressPercent = if (cachedCheckpoint.translationCompleted) 78 else 45,
                    )
                    queueStore.updateProgress(
                        chapterId = translation.chapter.id,
                        state = if (cachedCheckpoint.translationCompleted) {
                            PersistedTranslationState.RENDERING
                        } else {
                            PersistedTranslationState.TRANSLATING
                        },
                        completedStagePages = if (cachedCheckpoint.translationCompleted) totalPageCount else 0,
                        totalPages = totalPageCount,
                        progressPercent = if (cachedCheckpoint.translationCompleted) 78 else 45,
                        resumeAtMs = null,
                    )
                } else {
                    if (cachedCheckpoint != null) {
                        pages.putAll(cachedCheckpoint.pages)
                        analyzedKeys.addAll(
                            cachedCheckpoint.analyzedPageKeys.ifEmpty { cachedCheckpoint.pages.keys },
                        )
                        processedPages = analyzedKeys.size.coerceIn(0, totalPageCount)
                    }
                    translation.updateProgress(
                        stage = TranslationStage.RECOGNIZING_TEXT,
                        completedPages = processedPages,
                        totalPages = totalPageCount,
                    )
                    val pageScratchDir = File(context.cacheDir, "nox-ocr-pages-${translation.chapter.id}").apply {
                        deleteRecursively()
                        mkdirs()
                    }
                    val permitPool = TranslationConcurrencyController.AdaptivePermitPool {
                        resolveEffectiveParallelPages(
                            configuredParallel,
                            TranslationConcurrencyController.captureSnapshot(context),
                        )
                    }
                    val pagesLock = Any()
                    val pcServerEngine = if (selectedOcrType == OcrEngineType.PC_SERVER) {
                        PcServerOcrEngine(context, translation.fromLang, translationPreferences)
                    } else {
                        null
                    }
                    val newlyAnalyzedCount = AtomicInteger(0)
                    var ocrFinishedCleanly = false
                    try {
                        val analyzedResults = withContext(Dispatchers.IO) {
                            queueStore.updateProgress(
                                chapterId = translation.chapter.id,
                                state = PersistedTranslationState.EXTRACTING_OCR,
                                completedStagePages = processedPages,
                                totalPages = totalPageCount,
                                progressPercent = translation.progress.progressPercent,
                            )
                            val analysisJobs = ArrayList<kotlinx.coroutines.Deferred<Pair<String, PageTranslation?>>>(totalPageCount)
                            supervisorScope {
                                // PC server: send the next page while the current one is being read, so both of the
                                // server's queues stay busy. Pages are still copied and consumed in order.
                                val pcInFlight = HashMap<Int, kotlinx.coroutines.Deferred<OcrPage>>()
                                suspend fun pcServerOcr(engine: PcServerOcrEngine, index: Int): OcrPage {
                                    val last = minOf(index + PC_SERVER_PAGES_IN_FLIGHT, chapterPages.pages.size) - 1
                                    for (i in index..last) {
                                        val (name, openPage) = chapterPages.pages[i]
                                        if (i in pcInFlight || (i != index && name in analyzedKeys)) continue
                                        val file = File(pageScratchDir, "tmp-$i.img")
                                        openPage().use { input -> file.outputStream().use { out -> input.copyTo(out) } }
                                        val uri = UniFile.fromFile(file)!!.uri
                                        pcInFlight[i] = async(Dispatchers.IO) {
                                            engine.recognize(OcrImage(uri) { file.inputStream() })
                                        }
                                    }
                                    return pcInFlight.remove(index)!!.await()
                                }
                                chapterPages.pages.forEachIndexed { index, (fileName, streamFn) ->
                                    coroutineContext.ensureActive()
                                    if (fileName in analyzedKeys) {
                                        notifier.onPageProgress(
                                            translation.manga,
                                            translation.chapter.name,
                                            index + 1,
                                            totalPageCount,
                                            chapterNumber,
                                            currentSessionTotal(),
                                        )
                                        return@forEachIndexed
                                    }
                                    val cooldown = TranslationConcurrencyController.thermalCooldownMs(
                                        TranslationConcurrencyController.captureSnapshot(context).thermalStatus,
                                    )
                                    if (cooldown > 0L) delay(cooldown)
                                    val tmpPageFile = File(pageScratchDir, "tmp-$index.img")
                                    val tmpUni = UniFile.fromFile(tmpPageFile)!!
                                    var handedOffToAnalysis = false
                                    try {
                                        val result = if (pcServerEngine != null) {
                                            pcServerOcr(pcServerEngine, index)
                                        } else {
                                            streamFn().use { tmpPageFile.outputStream().use { out -> it.copyTo(out) } }
                                            ocrEngineManager.withEngine(
                                                selectedOcrType,
                                                translation.fromLang,
                                            ) { recognizer ->
                                                recognizer.recognize(OcrImage(tmpUni.uri) { tmpPageFile.inputStream() })
                                            }
                                        }
                                        processedPages++
                                        translation.updateProgress(
                                            stage = TranslationStage.RECOGNIZING_TEXT,
                                            completedPages = processedPages.coerceAtMost(totalPageCount),
                                            totalPages = totalPageCount,
                                        )
                                        queueStore.markPageCompleted(
                                            chapterId = translation.chapter.id,
                                            pageIndex = (processedPages - 1).coerceAtLeast(0),
                                            totalPages = totalPageCount.coerceAtLeast(processedPages),
                                        )
                                        queueStore.updateProgress(
                                            chapterId = translation.chapter.id,
                                            state = PersistedTranslationState.EXTRACTING_OCR,
                                            completedStagePages = processedPages.coerceAtMost(totalPageCount),
                                            totalPages = totalPageCount,
                                            progressPercent = translation.progress.progressPercent,
                                            forceFlush = false,
                                        )
                                        accumulatedOcrTimeMs += result.metrics?.ocrTimeMs ?: 0L
                                        val blocks = result.blocks.map { block ->
                                            block.copy(text = normalizeTranslationText(block.text))
                                        }.filter { it.text.length > 1 && !TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) }
                                        val includeSfx = translationPreferences.translateSoundEffects().get()
                                        val deferred = async(Dispatchers.Default) {
                                            try {
                                                permitPool.withPermit {
                                                    val pageTranslation = TranslationConcurrencyController.withBackgroundPriority {
                                                        analyzeAndConvertPage(
                                                            tmpFile = tmpUni,
                                                            blocks = blocks,
                                                            width = result.width,
                                                            height = result.height,
                                                            includeSoundEffects = includeSfx,
                                                            strictOcrGrouping = strictOcrGrouping,
                                                            balloons = result.balloons,
                                                        ).also {
                                                            applyServerLineStyles(it.blocks, blocks)
                                                            it.serverPatches = result.patches
                                                            if (result.balloons.isNotEmpty()) serverBalloonsByPage[fileName] = result.balloons
                                                        }
                                                    }.takeIf { it.blocks.isNotEmpty() }
                                                    val analyzedNow = synchronized(pagesLock) {
                                                        if (pageTranslation != null) pages[fileName] = pageTranslation
                                                        analyzedKeys.add(fileName)
                                                        newlyAnalyzedCount.incrementAndGet()
                                                    }
                                                    if (analyzedNow % 3 == 0) {
                                                        val snapshotPages = synchronized(pagesLock) { pages.toMap() }
                                                        val snapshotKeys = synchronized(pagesLock) { analyzedKeys.toSet() }
                                                        OcrChapterCheckpointStore.saveCheckpoint(
                                                            context = context,
                                                            chapterId = translation.chapter.id,
                                                            ocrEngineName = selectedOcrType.name,
                                                            fromLangName = translation.fromLang.name,
                                                            pageCount = totalPageCount,
                                                            pages = snapshotPages,
                                                            ocrCompleted = false,
                                                            translationCompleted = false,
                                                            analyzedPageKeys = snapshotKeys,
                                                        )
                                                    }
                                                    fileName to pageTranslation
                                                }
                                            } finally {
                                                tmpPageFile.delete()
                                            }
                                        }
                                        handedOffToAnalysis = true
                                        analysisJobs.add(deferred)
                                    } finally {
                                        if (!handedOffToAnalysis) {
                                            tmpPageFile.delete()
                                        }
                                    }
                                    notifier.onPageProgress(
                                        translation.manga,
                                        translation.chapter.name,
                                        index + 1,
                                        totalPageCount,
                                        chapterNumber,
                                        currentSessionTotal(),
                                    )
                                }
                                analysisJobs.awaitAll()
                            }
                        }
                        synchronized(pagesLock) {
                            analyzedResults.forEach { (fileName, pageTranslation) ->
                                if (pageTranslation != null) pages[fileName] = pageTranslation
                                analyzedKeys.add(fileName)
                            }
                        }
                        ocrFinishedCleanly = true
                    } finally {
                        if (!ocrFinishedCleanly && analyzedKeys.isNotEmpty()) {
                            val snapshotPages = synchronized(pagesLock) { pages.toMap() }
                            val snapshotKeys = synchronized(pagesLock) { analyzedKeys.toSet() }
                            OcrChapterCheckpointStore.saveCheckpoint(
                                context = context,
                                chapterId = translation.chapter.id,
                                ocrEngineName = selectedOcrType.name,
                                fromLangName = translation.fromLang.name,
                                pageCount = totalPageCount,
                                pages = snapshotPages,
                                ocrCompleted = false,
                                translationCompleted = false,
                                analyzedPageKeys = snapshotKeys,
                            )
                        }
                        pcServerEngine?.release()
                        pageScratchDir.deleteRecursively()
                    }
                    ocrEngineManager.releaseRescueCaches()
                    val memInfoNow = android.app.ActivityManager.MemoryInfo().also { info ->
                        (context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)?.getMemoryInfo(info)
                    }
                    if (memInfoNow.lowMemory || memInfoNow.availMem < WARM_OCR_MIN_AVAIL_BYTES) {
                        ocrEngineManager.release()
                    }
                    OcrChapterCheckpointStore.saveCheckpoint(
                        context = context,
                        chapterId = translation.chapter.id,
                        ocrEngineName = selectedOcrType.name,
                        fromLangName = translation.fromLang.name,
                        pageCount = totalPageCount,
                        pages = pages,
                        ocrCompleted = true,
                        translationCompleted = false,
                        analyzedPageKeys = analyzedKeys.toSet(),
                    )
                }

                val automaticPages = pages.mapValuesTo(mutableMapOf()) { (_, page) ->
                    PageTranslation(
                        page.blocks.filter(::isTranslatableBlock).toMutableList(),
                        page.imgWidth,
                        page.imgHeight,
                    )
                }
                withContext(Dispatchers.IO) {
                    val alreadyTranslated = cachedCheckpoint?.ocrCompleted == true &&
                        cachedCheckpoint.translationCompleted
                    if (!alreadyTranslated) {
                        translation.updateProgress(
                            stage = TranslationStage.TRANSLATING,
                            completedPages = 0,
                            totalPages = totalPageCount,
                        )
                        queueStore.updateProgress(
                            chapterId = translation.chapter.id,
                            state = PersistedTranslationState.TRANSLATING,
                            completedStagePages = 0,
                            totalPages = totalPageCount,
                            progressPercent = translation.progress.progressPercent,
                            resumeAtMs = null,
                        )
                        notifier.onTextTranslation(
                            translation.manga,
                            translation.chapter.name,
                            totalPageCount,
                            chapterNumber,
                            currentSessionTotal(),
                        )

                        // Fork: give the AniList seeding (started before OCR) a short last chance; never blocks long.
                        glossarySeedJob?.let { job -> withTimeoutOrNull(GLOSSARY_SEED_MAX_WAIT_MS) { job.join() } }

                        // Pipeline Overlapping: Dispatch network translation asynchronously
                        val translationDeferred = async(Dispatchers.IO) {
                            translator.translate(
                                automaticPages,
                                ComicTranslationContext(
                                    mangaTitle = translation.manga.title,
                                    chapterName = translation.chapter.name,
                                    onProgress = { completedTranslatedPages, translatedTotalPages, completedBatches, totalBatches ->
                                        if (completedBatches % 2 == 0) {
                                            TranslationCache.flush()
                                        }
                                        val safeTotal = totalPageCount.coerceAtLeast(1)
                                        val mappedPages = if (translatedTotalPages > 0 && translatedTotalPages < totalPageCount) {
                                            // Pages without translatable text are already done once translation advances
                                            (totalPageCount - translatedTotalPages) + completedTranslatedPages
                                        } else {
                                            completedTranslatedPages
                                        }.coerceIn(0, safeTotal)
                                        translation.updateProgress(
                                            stage = TranslationStage.TRANSLATING,
                                            completedPages = mappedPages,
                                            totalPages = totalPageCount,
                                        )
                                        queueStore.updateProgress(
                                            chapterId = translation.chapter.id,
                                            state = PersistedTranslationState.TRANSLATING,
                                            completedStagePages = mappedPages,
                                            totalPages = totalPageCount,
                                            progressPercent = translation.progress.progressPercent,
                                            forceFlush = false,
                                        )
                                        notifier.onTextTranslationBatchProgress(
                                            manga = translation.manga,
                                            chapterName = translation.chapter.name,
                                            completedPages = completedTranslatedPages,
                                            totalPages = translatedTotalPages,
                                            completedBatches = completedBatches,
                                            totalBatches = totalBatches,
                                            chapterNumber = chapterNumber,
                                            chapterTotal = currentSessionTotal(),
                                        )
                                    },
                                ),
                            )
                        }

                        // While waiting for network LLM response, pre-extract and index manual candidates concurrently
                        val manualCandidatesByPage = pages.mapValues { (_, page) ->
                            page.blocks.filterNot(::isTranslatableBlock)
                        }

                        // Await LLM translation network result
                        translationDeferred.await()

                        translation.updateProgress(
                            stage = TranslationStage.APPLYING_TRANSLATION,
                            completedPages = 0,
                            totalPages = totalPageCount,
                        )
                        queueStore.updateProgress(
                            chapterId = translation.chapter.id,
                            state = PersistedTranslationState.RENDERING,
                            completedStagePages = 0,
                            totalPages = totalPageCount,
                            progressPercent = translation.progress.progressPercent,
                        )

                        // Multi-core parallel post-translation grouping across pages
                        val groupingPool = TranslationConcurrencyController.AdaptivePermitPool {
                            resolveEffectiveParallelPages(
                                configuredParallel,
                                TranslationConcurrencyController.captureSnapshot(context),
                            )
                        }
                        supervisorScope {
                            automaticPages.map { (pageKey, page) ->
                                async(Dispatchers.Default) {
                                    groupingPool.withPermit {
                                        TranslationConcurrencyController.withBackgroundPriority {
                                            val balloons = serverBalloonsByPage[pageKey]
                                            page.blocks = TranslationBlockGrouper.group(
                                                page.blocks,
                                                strict = strictOcrGrouping,
                                                readingOrderMode = readingOrderMode,
                                                sameBalloon = balloons?.let { list ->
                                                    { a, b -> ServerBalloonGeometry.sameBalloon(a, b, list) }
                                                },
                                            )
                                        }
                                    }
                                }
                            }.awaitAll()
                        }

                        var appliedPagesCount = 0
                        pages.forEach { (pageKey, page) ->
                            val manualCandidates = manualCandidatesByPage[pageKey].orEmpty()
                                .filterNot { TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) }
                            val translatedBlocks = absorbSkippedFragments(automaticPages[pageKey]?.blocks.orEmpty())
                                .filterNot {
                                    it.translation.isBlank() ||
                                        it.translation.contains("RTMTH", ignoreCase = true) ||
                                        TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) ||
                                        TranslationRecoveryPolicy.isWatermarkOrCredit(it.translation)
                                }
                            val combined = translatedBlocks + manualCandidates
                            val orderComparator = TranslationBlockGrouper.resolveOrderComparator(combined, readingOrderMode)
                            page.blocks = combined.sortedWith(orderComparator).toMutableList()
                            TranslationLayoutCollisionResolver.resolveInPlace(page.blocks, page.imgWidth, page.imgHeight)
                            appliedPagesCount++
                        }
                        translation.updateProgress(
                            stage = TranslationStage.APPLYING_TRANSLATION,
                            completedPages = appliedPagesCount.coerceAtMost(totalPageCount),
                            totalPages = totalPageCount,
                        )
                        TranslationCache.flush()
                        OcrChapterCheckpointStore.saveCheckpoint(
                            context = context,
                            chapterId = translation.chapter.id,
                            ocrEngineName = selectedOcrType.name,
                            fromLangName = translation.fromLang.name,
                            pageCount = totalPageCount,
                            pages = pages,
                            ocrCompleted = true,
                            translationCompleted = true,
                            analyzedPageKeys = analyzedKeys.toSet(),
                        )
                    } else {
                        translation.updateProgress(
                            stage = TranslationStage.APPLYING_TRANSLATION,
                            completedPages = totalPageCount,
                            totalPages = totalPageCount,
                        )
                    }

                    pages.values.forEach { page ->
                        runCatching { coverOriginalText(page.blocks) }
                        runCatching { markStylizedCaptions(page.blocks) }
                        // Fork: same-sized balloons start at one common font size (after OCR, layout and grouping).
                        runCatching { TranslationPageFontNormalizer.normalize(page.blocks) }
                        inpaintedBlocksTotal += runCatching { eu.kanade.translation.detection.ServerPatchComposer.apply(page) }
                            .getOrDefault(0)
                    }
                    if (translationPreferences.inpainterAot().get() && AotInpaintClient.isDeviceSupported()) {
                        val inpaintStart = System.nanoTime()
                        activeInpaintJobs.incrementAndGet()
                        inpaintedBlocksTotal += try {
                            applyAotInpaintingToPages(
                                translation = translation,
                                chapterPages = chapterPages,
                                pages = pages,
                                chapterNumber = chapterNumber,
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Throwable) {
                            logcat(LogPriority.WARN, error) {
                                "AOT-GAN post-processing failed; keeping translated chapter without neural patches"
                            }
                            0
                        } finally {
                            if (activeInpaintJobs.decrementAndGet() <= 0) {
                                activeInpaintJobs.set(0)
                                val hasMoreQueued = queueState.value.any {
                                    it.chapter.id != translation.chapter.id &&
                                        (it.status == Translation.State.QUEUE || it.status == Translation.State.TRANSLATING)
                                }
                                if (!hasMoreQueued) {
                                    runCatching { aotInpaintClient.close() }
                                }
                            }
                        }
                        accumulatedInpaintTimeMs = elapsedMs(inpaintStart)
                    }

                    if (translationPreferences.hybridInpainting().get()) {
                        val cvStart = System.nanoTime()
                        val cvCount = runCatching {
                            applyHybridOpenCvInpaintingToPages(chapterPages, pages, configuredParallel)
                        }.getOrDefault(0)
                        inpaintedBlocksTotal += cvCount
                        accumulatedInpaintTimeMs += elapsedMs(cvStart)
                    }
                }
            }
            translation.updateProgress(
                stage = TranslationStage.FINALIZING,
                completedPages = totalPageCount,
                totalPages = totalPageCount,
            )
            queueStore.updateProgress(
                chapterId = translation.chapter.id,
                state = PersistedTranslationState.FINALIZING,
                completedStagePages = totalPageCount,
                totalPages = totalPageCount,
                progressPercent = translation.progress.progressPercent,
            )
            TranslationCache.flush()
            fileMutex.withLock {
                saveTranslatedPages(translationMangaDir, saveFile, pages)
            }
            OcrChapterCheckpointStore.clear(context, translation.chapter.id)
            autoResumeAttemptsByChapter.remove(translation.chapter.id)
            translation.updateProgress(
                stage = TranslationStage.COMPLETED,
                completedPages = totalPageCount,
                totalPages = totalPageCount,
                progressPercent = 100,
            )
            translation.status = Translation.State.TRANSLATED
            queueStore.updateProgress(
                chapterId = translation.chapter.id,
                state = PersistedTranslationState.COMPLETED,
                completedStagePages = totalPageCount,
                totalPages = totalPageCount,
                progressPercent = 100,
                resumeAtMs = null,
                errorMessage = null,
            )
            logcat(LogPriority.INFO) {
                "OCR chapter engine=$selectedOcrType pages=$processedPages ocrMs=$accumulatedOcrTimeMs " +
                    "inpaintBlocks=$inpaintedBlocksTotal inpaintMs=$accumulatedInpaintTimeMs " +
                    "totalMs=${elapsedMs(pipelineStart)} failures=0"
            }
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            handleTranslationFailure(translation, error, totalPageCount)
            logcat(LogPriority.ERROR, error) {
                "OCR chapter failure engine=$selectedOcrType pages=$processedPages ocrMs=$accumulatedOcrTimeMs " +
                    "totalMs=${elapsedMs(pipelineStart)} failures=1 error=${error::class.simpleName}"
            }
        }
    }

    private fun handleTranslationFailure(
        translation: Translation,
        error: Throwable,
        totalPageCount: Int,
    ) {
        val providerException = generateSequence(error) { it.cause }
            .filterIsInstance<TranslationProviderException>()
            .firstOrNull()
        val isRateLimit = providerException?.category == TranslationFailureCategory.RATE_LIMIT
        val isNetworkError = providerException?.category == TranslationFailureCategory.CONNECTION ||
            generateSequence(error) { it.cause }.any { it is IOException }

        val attempts = autoResumeAttemptsByChapter.getOrDefault(translation.chapter.id, 0)
        if ((isRateLimit || isNetworkError) && attempts < MAX_AUTO_RESUME_ATTEMPTS) {
            autoResumeAttemptsByChapter[translation.chapter.id] = attempts + 1
            TranslationCache.flush()

            if (isRateLimit) {
                val delayMs = ((providerException?.retryAfterSeconds ?: 20L).coerceIn(15L, 120L)) * 1000L
                val resumeAtMs = System.currentTimeMillis() + delayMs
                translation.updateProgress(
                    stage = TranslationStage.WAITING_TRANSLATOR,
                    completedPages = translation.progress.completedPages,
                    totalPages = maxOf(translation.progress.totalPages, totalPageCount),
                    resumeAtMs = resumeAtMs,
                    detailMessage = providerException?.message ?: error.message,
                )
                translation.status = Translation.State.QUEUE
                queueStore.updateProgress(
                    chapterId = translation.chapter.id,
                    state = PersistedTranslationState.WAITING_TRANSLATOR,
                    completedStagePages = translation.progress.completedPages,
                    totalPages = translation.progress.totalPages,
                    progressPercent = translation.progress.progressPercent,
                    resumeAtMs = resumeAtMs,
                    errorMessage = providerException?.message ?: error.message,
                )
                notifier.onWaitingTranslator(translation.manga, translation.chapter.name, resumeAtMs)
                scheduleAutoResume(translation.chapter.id, delayMs, requireNetwork = false)
            } else {
                val delayMs = 10_000L
                val resumeAtMs = System.currentTimeMillis() + delayMs
                translation.updateProgress(
                    stage = TranslationStage.WAITING_NETWORK,
                    completedPages = translation.progress.completedPages,
                    totalPages = maxOf(translation.progress.totalPages, totalPageCount),
                    resumeAtMs = resumeAtMs,
                    detailMessage = error.message,
                )
                translation.status = Translation.State.QUEUE
                queueStore.updateProgress(
                    chapterId = translation.chapter.id,
                    state = PersistedTranslationState.WAITING_NETWORK,
                    completedStagePages = translation.progress.completedPages,
                    totalPages = translation.progress.totalPages,
                    progressPercent = translation.progress.progressPercent,
                    resumeAtMs = resumeAtMs,
                    errorMessage = error.message,
                )
                notifier.onWaitingNetwork(translation.manga, translation.chapter.name)
                scheduleAutoResume(translation.chapter.id, delayMs, requireNetwork = true)
            }
            return
        }

        autoResumeAttemptsByChapter.remove(translation.chapter.id)
        translation.updateProgress(
            stage = TranslationStage.FAILED,
            completedPages = translation.progress.completedPages,
            totalPages = maxOf(translation.progress.totalPages, totalPageCount),
            resumeAtMs = null,
            detailMessage = error.message,
        )
        translation.status = Translation.State.ERROR
        queueStore.updateProgress(
            chapterId = translation.chapter.id,
            state = PersistedTranslationState.FAILED,
            completedStagePages = translation.progress.completedPages,
            totalPages = translation.progress.totalPages,
            progressPercent = translation.progress.progressPercent,
            resumeAtMs = null,
            errorMessage = error.message,
        )
        notifier.onError(translation.manga, translation.chapter.name, error)
    }

    private fun scheduleAutoResume(
        chapterId: Long,
        delayMs: Long,
        requireNetwork: Boolean,
    ) {
        runCatching {
            TranslationJob.scheduleDelayedResume(context, delayMs, requireNetwork = requireNetwork)
        }
        scope.launch {
            delay(delayMs)
            val pending = queueState.value.find { it.chapter.id == chapterId } ?: return@launch
            val stage = pending.progress.stage
            if (pending.status == Translation.State.QUEUE &&
                (stage == TranslationStage.WAITING_TRANSLATOR || stage == TranslationStage.WAITING_NETWORK) &&
                !isPaused
            ) {
                pending.updateProgress(
                    stage = TranslationStage.QUEUED,
                    completedPages = pending.progress.completedPages,
                    totalPages = pending.progress.totalPages,
                    progressPercent = pending.progress.progressPercent,
                    resumeAtMs = null,
                    detailMessage = null,
                )
                queueWakeSignal.value++
                TranslationJob.start(context)
            }
        }
    }

    internal suspend fun releaseEnginesForBenchmark() {
        ocrEngineManager.releaseRescueCaches()
        ocrEngineManager.release()
        translatorMutex.withLock {
            withContext(Dispatchers.IO) { textTranslator?.close() }
            textTranslator = null
            textTranslatorConfiguration = null
        }
        runCatching { aotInpaintClient.close() }
    }

    /**
     * Runs the exact production chapter pipeline over staged local image files to record accurate
     * per-stage timings before and after optimizations without mutating library/database state.
     */
    internal suspend fun benchmarkChapterDirectory(
        scenario: String,
        chapterId: Long,
        mangaTitle: String,
        chapterName: String,
        imageFiles: List<File>,
        outputFile: File,
        ocrType: OcrEngineType,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        includeSoundEffects: Boolean = true,
        releaseAfterOcr: Boolean = true,
        closeInpaintAfterRun: Boolean = true,
        overrideParallelPages: Int? = null,
    ): ChapterStageTimings {
        val totalStart = System.nanoTime()
        val translator = ensureTextTranslator(fromLang, toLang)
        val translatorEngineName = TextTranslators.fromPref(translationPreferences.translationEngine()).name
        val strictOcrGrouping = ocrType == OcrEngineType.PADDLE_OCR || ocrType == OcrEngineType.AUTO_SMART
        val readingOrderMode = runCatching { translationPreferences.ocrReadingOrderMode().get() }.getOrDefault(0)
        val localSource = sourceManager.get(LocalSource.ID) ?: error("LocalSource unavailable")
        val mangaObj = Manga.create().copy(id = -kotlin.math.abs(chapterId), title = mangaTitle, source = localSource.id)
        val chapterObj = Chapter.create().copy(
            id = chapterId,
            mangaId = mangaObj.id,
            name = chapterName,
            url = "/nox-bench/$chapterId",
        )
        val translation = Translation(localSource, mangaObj, chapterObj, fromLang, toLang)

        var ocrInitMs = 0L
        var ocrRecognizeMs = 0L
        var bubbleAnalysisMs = 0L
        var queueAndCacheIoMs = 0L
        var textTranslationMs = 0L
        var groupingAndLayoutMs = 0L
        var inpaintAotMs = 0L
        var inpaintOpenCvMs = 0L
        var fileWriteMs = 0L
        var inpaintedBlocksTotal = 0
        var processedPages = 0

        val qUpsertStart = System.nanoTime()
        queueStore.upsert(
            PersistedTranslationJob(
                chapterId = chapterId,
                mangaId = mangaObj.id,
                mangaTitle = mangaTitle,
                chapterName = chapterName,
                scanlator = null,
                sourceId = localSource.id,
                fromLangName = fromLang.name,
                toLangName = toLang.name,
                origin = TranslationRequestOrigin.USER_ACTION.name,
                state = PersistedTranslationState.PENDING,
            ),
        )
        queueAndCacheIoMs += elapsedMs(qUpsertStart)

        val pages = mutableMapOf<String, PageTranslation>()
        val chapterPages = ChapterPages(imageFiles.map { file -> file.name to { file.inputStream() } })
        val configuredParallel = overrideParallelPages ?: runCatching {
            translationPreferences.autoTranslateMaxParallelPages().get()
        }.getOrDefault(TranslationConcurrencyController.AUTO_PARALLEL_VALUE)
        val scratchDir = File(context.cacheDir, "nox-speed-bench-$chapterId").apply {
            deleteRecursively()
            mkdirs()
        }
        val permitPool = TranslationConcurrencyController.AdaptivePermitPool {
            overrideParallelPages?.coerceIn(
                TranslationConcurrencyController.MIN_PARALLEL_PAGES,
                TranslationConcurrencyController.MAX_PARALLEL_PAGES,
            ) ?: resolveEffectiveParallelPages(
                configuredParallel,
                TranslationConcurrencyController.captureSnapshot(context),
            )
        }
        val analysisAccumMs = AtomicLong(0L)

        try {
            chapterPages.use {
                val analyzedResults = withContext(Dispatchers.IO) {
                    val qStateStart = System.nanoTime()
                    queueStore.updateState(chapterId, PersistedTranslationState.EXTRACTING_OCR)
                    queueAndCacheIoMs += elapsedMs(qStateStart)

                    val analysisJobs = ArrayList<kotlinx.coroutines.Deferred<Pair<String, PageTranslation?>>>(imageFiles.size)
                    supervisorScope {
                        chapterPages.pages.forEachIndexed { index, (fileName, streamFn) ->
                            coroutineContext.ensureActive()
                            val tmpJavaFile = File(scratchDir, "tmp-$index.img")
                            val tmpUniFile = UniFile.fromFile(tmpJavaFile)!!
                            var handedOffToAnalysis = false
                            try {
                                streamFn().use { input ->
                                    tmpJavaFile.outputStream().use { out -> input.copyTo(out) }
                                }
                                val ocrStart = System.nanoTime()
                                val result = ocrEngineManager.withEngine(ocrType, fromLang) { recognizer ->
                                    recognizer.recognize(OcrImage(tmpUniFile.uri) { tmpJavaFile.inputStream() })
                                }
                                val ocrWallMs = elapsedMs(ocrStart)
                                val initMs = (result.metrics?.initializationTimeMs ?: 0L).coerceIn(0L, ocrWallMs)
                                ocrInitMs += initMs
                                ocrRecognizeMs += (ocrWallMs - initMs).coerceAtLeast(0L)
                                processedPages++

                                val qPageStart = System.nanoTime()
                                queueStore.markPageCompleted(
                                    chapterId = chapterId,
                                    pageIndex = processedPages - 1,
                                    totalPages = imageFiles.size.coerceAtLeast(processedPages),
                                )
                                queueAndCacheIoMs += elapsedMs(qPageStart)

                                val blocks = result.blocks.map { block ->
                                    block.copy(text = normalizeTranslationText(block.text))
                                }.filter { it.text.length > 1 && !TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) }

                                val deferred = async(Dispatchers.Default) {
                                    try {
                                        permitPool.withPermit {
                                            val analysisStart = System.nanoTime()
                                            val pageTranslation = TranslationConcurrencyController.withBackgroundPriority {
                                                analyzeAndConvertPage(
                                                    tmpFile = tmpUniFile,
                                                    blocks = blocks,
                                                    width = result.width,
                                                    height = result.height,
                                                    includeSoundEffects = includeSoundEffects,
                                                    strictOcrGrouping = strictOcrGrouping,
                                                    balloons = result.balloons,
                                                )
                                            }
                                            analysisAccumMs.addAndGet(elapsedMs(analysisStart))
                                            fileName to pageTranslation.takeIf { it.blocks.isNotEmpty() }
                                        }
                                    } finally {
                                        tmpJavaFile.delete()
                                    }
                                }
                                handedOffToAnalysis = true
                                analysisJobs.add(deferred)
                            } finally {
                                if (!handedOffToAnalysis) {
                                    tmpJavaFile.delete()
                                }
                            }
                        }
                        analysisJobs.awaitAll()
                    }
                }
                analyzedResults.forEach { (fileName, pageTranslation) ->
                    if (pageTranslation != null) pages[fileName] = pageTranslation
                }
            }
            bubbleAnalysisMs = analysisAccumMs.get()

            if (releaseAfterOcr) {
                ocrEngineManager.releaseRescueCaches()
                val memInfoNow = android.app.ActivityManager.MemoryInfo().also { info ->
                    (context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)?.getMemoryInfo(info)
                }
                if (memInfoNow.lowMemory || memInfoNow.availMem < WARM_OCR_MIN_AVAIL_BYTES) {
                    ocrEngineManager.release()
                }
            }

            val automaticPages = pages.mapValuesTo(mutableMapOf()) { (_, page) ->
                PageTranslation(
                    page.blocks.filter(::isTranslatableBlock).toMutableList(),
                    page.imgWidth,
                    page.imgHeight,
                )
            }

            withContext(Dispatchers.IO) {
                val transStart = System.nanoTime()
                val translationDeferred = async(Dispatchers.IO) {
                    translator.translate(
                        automaticPages,
                        ComicTranslationContext(
                            mangaTitle = mangaTitle,
                            chapterName = chapterName,
                        ),
                    )
                }
                val manualCandidatesByPage = pages.mapValues { (_, page) ->
                    page.blocks.filterNot(::isTranslatableBlock)
                }
                translationDeferred.await()
                textTranslationMs = elapsedMs(transStart)

                val groupStart = System.nanoTime()
                supervisorScope {
                    automaticPages.values.map { page ->
                        async(Dispatchers.Default) {
                            permitPool.withPermit {
                                TranslationConcurrencyController.withBackgroundPriority {
                                    page.blocks = TranslationBlockGrouper.group(
                                        page.blocks,
                                        strict = strictOcrGrouping,
                                        readingOrderMode = readingOrderMode,
                                    )
                                }
                            }
                        }
                    }.awaitAll()
                }
                pages.forEach { (pageKey, page) ->
                    val manualCandidates = manualCandidatesByPage[pageKey].orEmpty()
                        .filterNot { TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) }
                    val translatedBlocks = absorbSkippedFragments(automaticPages[pageKey]?.blocks.orEmpty())
                        .filterNot {
                            it.translation.isBlank() ||
                                it.translation.contains("RTMTH", ignoreCase = true) ||
                                TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) ||
                                TranslationRecoveryPolicy.isWatermarkOrCredit(it.translation)
                        }
                    val combined = translatedBlocks + manualCandidates
                    val orderComparator = TranslationBlockGrouper.resolveOrderComparator(combined, readingOrderMode)
                    page.blocks = combined.sortedWith(orderComparator).toMutableList()
                    TranslationLayoutCollisionResolver.resolveInPlace(page.blocks, page.imgWidth, page.imgHeight)
                }
                groupingAndLayoutMs = elapsedMs(groupStart)

                if (translationPreferences.inpainterAot().get() && AotInpaintClient.isDeviceSupported()) {
                    val aotStart = System.nanoTime()
                    queueStore.updateState(chapterId, PersistedTranslationState.RENDERING)
                    activeInpaintJobs.incrementAndGet()
                    inpaintedBlocksTotal += try {
                        applyAotInpaintingToPages(
                            translation = translation,
                            chapterPages = chapterPages,
                            pages = pages,
                            chapterNumber = 1,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        0
                    } finally {
                        if (activeInpaintJobs.decrementAndGet() <= 0) {
                            activeInpaintJobs.set(0)
                            if (closeInpaintAfterRun) {
                                runCatching { aotInpaintClient.close() }
                            }
                        }
                    }
                    inpaintAotMs = elapsedMs(aotStart)
                }

                if (translationPreferences.hybridInpainting().get()) {
                    val cvStart = System.nanoTime()
                    inpaintedBlocksTotal += runCatching {
                        applyHybridOpenCvInpaintingToPages(chapterPages, pages, overrideParallelPages ?: configuredParallel)
                    }.getOrDefault(0)
                    inpaintOpenCvMs = elapsedMs(cvStart)
                }
            }

            val writeStart = System.nanoTime()
            TranslationCache.flush()
            outputFile.parentFile?.mkdirs()
            fileMutex.withLock {
                outputFile.outputStream().buffered().use { buffered ->
                    Json.encodeToStream(pages, buffered)
                    buffered.flush()
                }
            }
            fileWriteMs = elapsedMs(writeStart)
        } finally {
            scratchDir.deleteRecursively()
            val qCleanStart = System.nanoTime()
            queueStore.remove(chapterId)
            queueAndCacheIoMs += elapsedMs(qCleanStart)
        }

        val totalBlocksCount = pages.values.sumOf { it.blocks.size }
        val translatableBlocksCount = pages.values.sumOf { p -> p.blocks.count(::isTranslatableBlock) }
        return ChapterStageTimings(
            scenario = scenario,
            ocrEngine = ocrType.name,
            translatorEngine = translatorEngineName,
            pagesCount = imageFiles.size,
            translatedPagesCount = pages.size,
            totalBlocksCount = totalBlocksCount,
            translatableBlocksCount = translatableBlocksCount,
            inpaintedBlocksCount = inpaintedBlocksTotal,
            outputBytes = if (outputFile.exists()) outputFile.length() else 0L,
            ocrInitMs = ocrInitMs,
            ocrRecognizeMs = ocrRecognizeMs,
            bubbleAnalysisMs = bubbleAnalysisMs,
            queueAndCacheIoMs = queueAndCacheIoMs,
            textTranslationMs = textTranslationMs,
            groupingAndLayoutMs = groupingAndLayoutMs,
            inpaintAotMs = inpaintAotMs,
            inpaintOpenCvMs = inpaintOpenCvMs,
            fileWriteMs = fileWriteMs,
            totalChapterMs = elapsedMs(totalStart),
        )
    }

    private fun saveTranslatedPages(
        translationMangaDir: UniFile,
        saveFile: String,
        pages: Map<String, PageTranslation>,
    ) {
        val existing = translationMangaDir.findFile(saveFile)
        val targetFile = existing
            ?: translationMangaDir.createFile(saveFile)
            ?: error("Não foi possível criar o arquivo de tradução.")

        val streamOpened = runCatching {
            val output = context.contentResolver.openOutputStream(targetFile.uri, "wt")
                ?: targetFile.openOutputStream()
            output.buffered().use { buffered ->
                Json.encodeToStream(pages, buffered)
                buffered.flush()
            }
        }
        if (streamOpened.isSuccess) return

        existing?.delete()
        val recreated = translationMangaDir.createFile(saveFile)
            ?: throw (
                streamOpened.exceptionOrNull()
                    ?: IllegalStateException("Não foi possível salvar o arquivo de tradução.")
                )
        recreated.openOutputStream().buffered().use { buffered ->
            Json.encodeToStream(pages, buffered)
            buffered.flush()
        }
    }

    private suspend fun applyAotInpaintingToPages(
        translation: Translation,
        chapterPages: ChapterPages,
        pages: Map<String, PageTranslation>,
        chapterNumber: Int,
    ): Int {
        val targetEntries = chapterPages.pages.filter { (fileName, _) ->
            pages[fileName]?.blocks?.any(AotPageInpainter::needsAotInpaint) == true
        }
        if (targetEntries.isEmpty()) return 0

        val strictOffline = runCatching {
            translationPreferences.translationStrictOfflineMode().get()
        }.getOrDefault(false)
        if (strictOffline && !aotInpaintClient.hasLocalModels()) {
            logcat(LogPriority.INFO) {
                "Strict offline mode active without local AOT-GAN models; falling back to local OpenCV cleanup"
            }
            return 0
        }

        try {
            coroutineContext.ensureActive()
            aotInpaintClient.ensureModelsAvailable(
                onDownloadRequired = {
                    DbnetNotification.post {
                        context.applicationContext.toast(
                            "AOT-GAN: baixando modelo de remoção de texto por IA (~11 MB)...",
                        )
                    }
                },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            logcat(LogPriority.WARN, error) { "AOT-GAN model unavailable; falling back to standard cleanup" }
            DbnetNotification.post {
                context.applicationContext.toast(
                    "AOT-GAN indisponível no momento; mantendo limpeza rápida de cor.",
                )
            }
            return 0
        }

        val scratchDir = File(context.cacheDir, "aot-inpaint").apply { mkdirs() }
        var inpaintedTotal = 0
        var consecutiveFailures = 0

        for ((idx, entry) in targetEntries.withIndex()) {
            coroutineContext.ensureActive()
            val (fileName, streamFn) = entry
            val pageTranslation = pages[fileName] ?: continue
            notifier.onInpaintingProgress(
                manga = translation.manga,
                chapterName = translation.chapter.name,
                page = idx + 1,
                totalPages = targetEntries.size,
                chapterNumber = chapterNumber,
                chapterTotal = currentSessionTotal(),
            )
            val tempImg = File.createTempFile("aot-page-", ".img", scratchDir)
            try {
                streamFn().use { input ->
                    tempImg.outputStream().use { out ->
                        input.copyTo(out)
                    }
                }
                when (val res = aotInpaintClient.inpaintPage(tempImg, pageTranslation)) {
                    is AotInpaintResult.Success -> {
                        inpaintedTotal += res.inpaintedBlocks
                        consecutiveFailures = 0
                    }
                    is AotInpaintResult.Failure -> {
                        consecutiveFailures++
                        logcat(LogPriority.WARN) { "AOT-GAN page failure ($fileName): ${res.reason}" }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                consecutiveFailures++
                logcat(LogPriority.WARN, error) { "AOT-GAN page error ($fileName)" }
            } finally {
                tempImg.delete()
            }
            if (consecutiveFailures >= 3) {
                logcat(LogPriority.WARN) { "Aborting remaining AOT-GAN pages after 3 consecutive failures" }
                break
            }
        }
        return inpaintedTotal
    }

    private suspend fun applyHybridOpenCvInpaintingToPages(
        chapterPages: ChapterPages,
        pages: Map<String, PageTranslation>,
        configuredParallel: Int = TranslationConcurrencyController.AUTO_PARALLEL_VALUE,
    ): Int {
        val eligiblePages = chapterPages.pages.filter { (fileName, _) ->
            pages[fileName]?.blocks?.any(eu.kanade.translation.detection.OpenCvPageInpainter::isEligibleForLocalInpaint) == true
        }
        if (eligiblePages.isEmpty()) return 0
        if (!com.paddle.ocr.util.OpenCVUtils.init(context)) return 0

        val inpainted = AtomicInteger(0)
        val permitPool = TranslationConcurrencyController.AdaptivePermitPool {
            resolveEffectiveParallelPages(
                configuredParallel,
                TranslationConcurrencyController.captureSnapshot(context),
            )
        }
        coroutineScope {
            eligiblePages.map { (fileName, streamFn) ->
                async(Dispatchers.Default) {
                    val pageTranslation = pages[fileName] ?: return@async
                    permitPool.withPermit {
                        val cooldown = TranslationConcurrencyController.thermalCooldownMs(
                            TranslationConcurrencyController.captureSnapshot(context).thermalStatus,
                        )
                        if (cooldown > 0L) delay(cooldown)
                        val bitmap = runCatching {
                            streamFn().use { BitmapFactory.decodeStream(it) }
                        }.getOrNull() ?: return@withPermit
                        try {
                            inpainted.addAndGet(
                                TranslationConcurrencyController.withBackgroundPriority {
                                    eu.kanade.translation.detection.OpenCvPageInpainter.inpaintPage(bitmap, pageTranslation)
                                },
                            )
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }.awaitAll()
        }
        return inpainted.get()
    }

    /**
     * Fork: OCR, balloon layout, translation and cleanup of ONE page, for reading online chapters while
     * they translate (no download, no queue). Same steps as [translateChapter], minus chapter-wide work.
     * [ocrOverride] skips the OCR (the refined layout from the PC server); [reuse] maps source text to a
     * translation already paid for, so only new or changed text goes to the translator.
     */
    suspend fun translateLivePage(
        imageFile: File,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        mangaTitle: String,
        chapterName: String,
        pcServerEngine: PcServerOcrEngine?,
        /** Stitched image (see LivePageStitcher): the page itself is rows [ownTop, ownTop + ownHeight). */
        ownTop: Int = 0,
        ownHeight: Int? = null,
        previousLines: List<Pair<String, String>> = emptyList(),
        ocrOverride: OcrPage? = null,
        reuse: Map<String, String> = emptyMap(),
    ): LivePageResult = withContext(Dispatchers.IO) {
        val uni = UniFile.fromFile(imageFile) ?: return@withContext LivePageResult(null)
        val image = OcrImage(uni.uri) { imageFile.inputStream() }
        val ocrType = OcrEngineType.fromPref(translationPreferences.ocrEngine())
        val result = ocrOverride ?: if (pcServerEngine != null) {
            pcServerEngine.recognize(image)
        } else {
            ocrEngineManager.withEngine(ocrType, fromLang) { it.recognize(image) }
        }
        // Fork: the server will finish a better layout for this page; the caller polls for it
        val refine = result.refineId?.takeIf { ocrOverride == null && pcServerEngine != null }
        val units = HashMap<String, String>()
        fun done(page: PageTranslation?) = LivePageResult(page, refine, result.textCorrections, units)
        val blocks = result.blocks.map { block ->
            block.copy(text = normalizeTranslationText(block.text))
        }.filter { it.text.length > 1 && !TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) }
        if (blocks.isEmpty()) return@withContext done(null)

        val strict = ocrType == OcrEngineType.PADDLE_OCR || ocrType == OcrEngineType.AUTO_SMART
        val readingOrderMode = runCatching { translationPreferences.ocrReadingOrderMode().get() }.getOrDefault(0)
        val page = withContext(Dispatchers.Default) {
            analyzeAndConvertPage(
                tmpFile = uni,
                blocks = blocks,
                width = result.width,
                height = result.height,
                includeSoundEffects = translationPreferences.translateSoundEffects().get(),
                strictOcrGrouping = strict,
                balloons = result.balloons,
            ).also {
                applyServerLineStyles(it.blocks, blocks)
                it.serverPatches = result.patches
            }
        }
        if (page.blocks.isEmpty()) return@withContext done(null)

        // Stitched slices: text centred on this page is translated here; a neighbour's text that reaches
        // into this page is only erased (the neighbour draws it), so a balloon cut by the slice comes out whole.
        val pageTop = ownTop.toFloat()
        val pageBottom = (ownTop + (ownHeight ?: result.height)).toFloat()
        val stitched = ownHeight != null && (ownTop > 0 || ownHeight < result.height)
        val eraseOnly = mutableListOf<TranslationBlock>()
        if (stitched) {
            val (own, foreign) = page.blocks.partition { (it.y + it.height / 2f).let { cy -> cy >= pageTop && cy < pageBottom } }
            page.blocks = own.toMutableList()
            // only a neighbour's text that really reaches in (not one touching the edge by a few pixels)
            val reach = { b: TranslationBlock -> maxOf(12f, 0.1f * b.height) }
            foreign.filter { minOf(it.y + it.height, pageBottom) - maxOf(it.y, pageTop) >= reach(it) }.forEach {
                it.eraseOnly = true
                it.translation = ""
                eraseOnly += it
            }
            if (page.blocks.isEmpty() && eraseOnly.isEmpty()) return@withContext done(null)
        }

        val automatic = PageTranslation(page.blocks.filter(::isTranslatableBlock).toMutableList(), page.imgWidth, page.imgHeight)
        val manualCandidates = page.blocks.filterNot(::isTranslatableBlock)
            .filterNot { TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) }
        val comicContext = ComicTranslationContext(mangaTitle, chapterName, previousLines = previousLines)
        // Fork: translates only the blocks with no reusable translation; records every unit for a later refinement
        suspend fun translateUnits(targets: List<TranslationBlock>) {
            if (targets.isEmpty()) return
            val fresh = targets.filter { b ->
                val known = reuse[LiveRefinement.key(b.text)]
                if (known != null) b.translation = known
                known == null
            }
            if (fresh.isNotEmpty()) {
                ensureTextTranslator(fromLang, toLang, TranslationRequestOrigin.USER_ACTION).translate(
                    mutableMapOf(LIVE_PAGE_KEY to PageTranslation(fresh.toMutableList(), page.imgWidth, page.imgHeight)),
                    comicContext,
                )
            }
            targets.forEach { b -> if (b.translation.isNotBlank()) units[LiveRefinement.key(b.text)] = b.translation }
        }
        if (automatic.blocks.isNotEmpty()) {
            ensureTextTranslator(fromLang, toLang, TranslationRequestOrigin.USER_ACTION)
            // Fork: live pages never wait for AniList; the names reach the next pages once fetched.
            startGlossarySeeding(mangaTitle, fromLang, toLang)
            translateUnits(automatic.blocks)
            val balloons = result.balloons
            automatic.blocks = TranslationBlockGrouper.group(
                automatic.blocks,
                strict = strict,
                readingOrderMode = readingOrderMode,
                // lines in different server balloons stay apart here too (two joined balloons = two texts)
                sameBalloon = if (balloons.isEmpty()) null else { a, b -> ServerBalloonGeometry.sameBalloon(a, b, balloons) },
            )
        }
        val crossBalloon = mutableListOf<Pair<TranslationBlock, TranslationBlock>>()
        val absorbedBlocks = absorbSkippedFragments(automatic.blocks, crossBalloon)
        // blocks that took in a skipped fragment are translated again, whole, so the sentence isn't cut
        val merged = absorbedBlocks.filter { b -> automatic.blocks.none { it === b } }
        if (merged.isNotEmpty()) {
            val before = merged.map { it.translation }
            merged.forEach { it.translation = "" }
            runCatching { translateUnits(merged) }
            merged.forEachIndexed { i, b -> if (b.translation.isBlank()) b.translation = before[i] }
        }
        // Fork: a fragment whose neighbour sits in ANOTHER balloon is not absorbed: the translator likely put both
        // sentences in the neighbour's slot, so both are translated again, apart (one request; one each if needed).
        if (crossBalloon.isNotEmpty()) {
            val pairs = crossBalloon.filter { (frag, host) -> absorbedBlocks.any { it === frag } && absorbedBlocks.any { it === host } }
            val targets = pairs.flatMap { listOf(it.first, it.second) }.distinct()
            val before = targets.map { it.translation }
            targets.forEach { it.translation = "" }
            runCatching { translateUnits(targets) }
            for ((i, b) in targets.withIndex()) {
                if (b.translation.isBlank()) runCatching { translateUnits(listOf(b)) }
                if (b.translation.isBlank()) b.translation = before[i]
            }
        }
        val translatedBlocks = absorbedBlocks.filterNot {
            it.translation.isBlank() ||
                it.translation.contains("RTMTH", ignoreCase = true) ||
                TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) ||
                TranslationRecoveryPolicy.isWatermarkOrCredit(it.translation)
        }
        val combined = translatedBlocks + manualCandidates
        page.blocks = combined.sortedWith(TranslationBlockGrouper.resolveOrderComparator(combined, readingOrderMode))
            .toMutableList()
        TranslationLayoutCollisionResolver.resolveInPlace(page.blocks, page.imgWidth, page.imgHeight)
        runCatching { coverOriginalText(page.blocks) }
        markStylizedCaptions(page.blocks)
        runCatching { TranslationPageFontNormalizer.normalize(page.blocks) }
        page.blocks.addAll(eraseOnly)
        runCatching { eu.kanade.translation.detection.ServerPatchComposer.apply(page, ownTop, pageBottom.toInt()) }

        if (translationPreferences.hybridInpainting().get() &&
            page.blocks.any(eu.kanade.translation.detection.OpenCvPageInpainter::isEligibleForLocalInpaint) &&
            com.paddle.ocr.util.OpenCVUtils.init(context)
        ) {
            val bitmap = runCatching { imageFile.inputStream().use { BitmapFactory.decodeStream(it) } }.getOrNull()
            if (bitmap != null) {
                try {
                    runCatching { eu.kanade.translation.detection.OpenCvPageInpainter.inpaintPage(bitmap, page) }
                } finally {
                    bitmap.recycle()
                }
            }
        }
        TranslationCache.flush()
        if (stitched) cropToOwnPage(page, ownTop, ownHeight ?: result.height)
        done(page)
    }

    /**
     * Fork: stylized lettering drawn on the art (sound effects, logos, big tilted words) keeps the original
     * artwork; the translation is shown as a small caption next to it instead of replacing it.
     */
    private fun markStylizedCaptions(blocks: List<TranslationBlock>) {
        if (!translationPreferences.keepStylizedOriginal().get()) return
        for (block in blocks) {
            if (block.balloonDetected || block.translation.isBlank() || block.eraseOnly) continue
            // Only short pieces are effects/logos. Big narration lines ("WHEN THE DEMON KING'S FEAST BEGINS")
            // are lettering to translate in place, however large or stylish the font is.
            val letters = block.text.count { it.isLetter() }
            val words = block.text.split(' ', '\n').count { w -> w.any { it.isLetter() } }
            // sound effects are one word ("DOOM!!", "KOFF"); "NOT ANYMORE!!" is a line of dialogue
            // tilted handwriting that is speech ("I'll pay..", "See ya!") is translated in place, rotated
            // like the original; only a lone tilted word without speech marks is treated as an effect
            val speech = block.text.any { it in SPEECH_MARKS } || block.text.contains("..")
            val stylized = (block.regionType == TranslationBlock.REGION_TYPE_SFX && letters <= 10 && words <= 1) ||
                (kotlin.math.abs(block.angle) >= 8f && letters <= 10 && words <= 1 && !speech)
            if (!stylized) continue
            block.captionOnly = true
            block.aotPatchBase64 = null
            block.aotPatchRegion = null
        }
    }

    /**
     * Fork: moves a stitched page's blocks back to the page's own coordinates (see translateLivePage). A block
     * cut by the slice line keeps its whole area: the live translator copies it into the neighbour slice too,
     * so each slice draws its half and the balloon reads as one.
     */
    private fun cropToOwnPage(page: PageTranslation, top: Int, height: Int) {
        page.blocks = page.blocks.map { it.movedBy(-top.toFloat()) }.toMutableList()
        page.imgHeight = height.toFloat()
    }

    private fun analyzeAndConvertPage(
        tmpFile: UniFile,
        blocks: List<OcrTextBlock>,
        width: Int,
        height: Int,
        includeSoundEffects: Boolean,
        strictOcrGrouping: Boolean,
        balloons: List<OcrBalloon> = emptyList(),
    ): PageTranslation {
        if (blocks.isNotEmpty() && WebtoonBubbleAnalysisPlanner.shouldUseTiledAnalysis(width, height)) {
            val tiledTranslation = tryTiledPageAnalysis(
                tmpFile = tmpFile,
                blocks = blocks,
                width = width,
                height = height,
                includeSoundEffects = includeSoundEffects,
                strictOcrGrouping = strictOcrGrouping,
                balloons = balloons,
            )
            if (tiledTranslation != null) return tiledTranslation
        }

        val rawRegions = blocks.map { block -> TranslationRegion(block.x, block.y, block.width, block.height) }
        if (balloons.isNotEmpty()) {
            // Fork: the PC server already measured balloons and colors; the phone only decodes the page
            // when some text is outside every balloon (or the panel check is needed), usually never.
            val bitmap = lazy { decodeAnalysisBitmap(tmpFile, width, height) }
            val analyzer = lazy { bitmap.value?.let { SpeechBubbleAnalyzer(it, width, height, rawRegions) } }
            val barrier = lazy { bitmap.value?.let { eu.kanade.translation.recognizer.PanelBarrierDetector(it, width, height) } }
            return try {
                convertToPageTranslation(
                    blocks = blocks,
                    width = width,
                    height = height,
                    includeSoundEffects = includeSoundEffects,
                    strictOcrGrouping = strictOcrGrouping,
                    analyzeBlocks = { targets -> analyzer.value?.let { analyzeTranslationBlocks(targets, it) } },
                    panelBarrier = { a, b -> barrier.value?.hasBarrierBetween(a, b) == true },
                    balloons = balloons,
                )
            } finally {
                if (bitmap.isInitialized()) bitmap.value?.recycle()
            }
        }
        val analysisBitmap = decodeAnalysisBitmap(tmpFile, width, height)
        return try {
            val analyzer = analysisBitmap?.let { SpeechBubbleAnalyzer(it, width, height, rawRegions) }
            val barrierDetector = analysisBitmap?.let { eu.kanade.translation.recognizer.PanelBarrierDetector(it, width, height) }
            convertToPageTranslation(
                blocks = blocks,
                width = width,
                height = height,
                includeSoundEffects = includeSoundEffects,
                strictOcrGrouping = strictOcrGrouping,
                analyzeBlocks = analyzer?.let { a -> { targetBlocks -> analyzeTranslationBlocks(targetBlocks, a) } },
                panelBarrier = barrierDetector?.let { d -> d::hasBarrierBetween },
                balloons = balloons,
            )
        } finally {
            analysisBitmap?.recycle()
        }
    }

    private fun tryTiledPageAnalysis(
        tmpFile: UniFile,
        blocks: List<OcrTextBlock>,
        width: Int,
        height: Int,
        includeSoundEffects: Boolean,
        strictOcrGrouping: Boolean,
        balloons: List<OcrBalloon> = emptyList(),
    ): PageTranslation? {
        // Fork: slices end at blank rows when the strip has them, so no balloon is analyzed in halves
        val blankRows = eu.kanade.translation.recognizer.BlankRowSampler.measure({ tmpFile.openInputStream() }, width, height)
        val slices = WebtoonBubbleAnalysisPlanner.planSlices(width, height, blankRows = blankRows)
        if (slices.isEmpty()) return null
        val rawRegions = blocks.map { block -> TranslationRegion(block.x, block.y, block.width, block.height) }
        val decoder = runCatching {
            tmpFile.openInputStream().use { input ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(input)
                } else {
                    @Suppress("DEPRECATION")
                    BitmapRegionDecoder.newInstance(input, false)
                }
            }
        }.getOrNull() ?: return null

        val decodeOpts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        try {
            return convertToPageTranslation(
                blocks = blocks,
                width = width,
                height = height,
                includeSoundEffects = includeSoundEffects,
                strictOcrGrouping = strictOcrGrouping,
                analyzeBlocks = { targetBlocks ->
                    val blockRegions = targetBlocks.map { TranslationRegion(it.x, it.y, it.width, it.height) }
                    val assignments = WebtoonBubbleAnalysisPlanner.assignIndicesToSlices(slices, blockRegions)
                    for ((sliceIndex, indices) in assignments) {
                        val slice = slices[sliceIndex]
                        val sliceBitmap = runCatching {
                            decoder.decodeRegion(Rect(0, slice.top, width, slice.bottom), decodeOpts)
                        }.getOrNull() ?: continue
                        try {
                            val localRawRegions = WebtoonBubbleAnalysisPlanner.toSliceLocalRegions(rawRegions, slice)
                            val analyzer = SpeechBubbleAnalyzer(sliceBitmap, width, slice.height, localRawRegions)
                            for (blockIdx in indices) {
                                val block = targetBlocks[blockIdx]
                                val localBlock = WebtoonBubbleAnalysisPlanner.toSliceLocalBlock(block, slice)
                                val analysis = WebtoonBubbleAnalysisPlanner.shiftAnalysisToPage(
                                    analysis = analyzer.analyze(localBlock),
                                    slice = slice,
                                    pageWidth = width,
                                    pageHeight = height,
                                )
                                applyBubbleAnalysis(block, analysis)
                            }
                        } finally {
                            sliceBitmap.recycle()
                        }
                    }
                },
                balloons = balloons,
            )
        } finally {
            decoder.recycle()
        }
    }

    private fun convertToPageTranslation(
        blocks: List<OcrTextBlock>,
        width: Int,
        height: Int,
        includeSoundEffects: Boolean,
        strictOcrGrouping: Boolean,
        analyzeBlocks: ((List<TranslationBlock>) -> Unit)?,
        panelBarrier: ((TranslationBlock, TranslationBlock) -> Boolean)? = null,
        balloons: List<OcrBalloon> = emptyList(),
    ): PageTranslation {
        // Fork: with balloon outlines from the PC server, the color analysis still provides colors and
        // cleanup, but the text area and contour come from the real balloon shape.
        val analyze: ((List<TranslationBlock>) -> Unit)? = if (balloons.isEmpty() || analyzeBlocks == null) {
            analyzeBlocks
        } else {
            { targetBlocks ->
                val needPhone = targetBlocks.filter { block ->
                    val index = ServerBalloonGeometry.balloonOf(block, balloons)
                    index == null || balloons[index].backgroundColor == null
                }
                if (needPhone.isNotEmpty()) analyzeBlocks(needPhone)
                applyServerBalloons(targetBlocks, balloons, width, height)
            }
        }
        val sameBalloon: ((TranslationBlock, TranslationBlock) -> Boolean?)? =
            if (balloons.isEmpty()) null else { a, b -> ServerBalloonGeometry.sameBalloon(a, b, balloons) }
        val translation = PageTranslation(imgWidth = width.toFloat(), imgHeight = height.toFloat())
        for (block in blocks) {
            translation.blocks.add(
                TranslationBlock(
                    text = block.text, width = block.width, height = block.height,
                    symWidth = block.symbolWidth, symHeight = block.symbolHeight, angle = block.angle,
                    x = block.x, y = block.y,
                    dbnetCleanupMask = block.dbnetCleanupMask,
                    serverBalloon = block.balloonIndex,
                    serverPanel = block.panel,
                    readingOrder = block.readingOrder,
                ).withReliableSourceMetrics(),
            )
        }
        if (analyze == null) {
            applyServerLineHints(translation.blocks, blocks)
            if (!includeSoundEffects) {
                translation.blocks.removeAll { block ->
                    isLikelySoundEffect(block, width, height) || block.fontStyle == SERVER_SFX
                }
            }
            translation.blocks.removeAll { block -> TranslationRecoveryPolicy.isWatermarkOrCredit(block.text) }
            return translation
        }
        analyze(translation.blocks)
        val readingOrderMode = runCatching { translationPreferences.ocrReadingOrderMode().get() }.getOrDefault(0)
        translation.blocks = groupWithSelectiveReanalysis(
            blocks = translation.blocks,
            strict = strictOcrGrouping,
            readingOrderMode = readingOrderMode,
            panelBarrier = panelBarrier,
            analyzeBlocks = analyze,
            sameBalloon = sameBalloon,
        )
        keepAsidesInPlace(translation.blocks, width.toFloat())
        applyServerLineHints(translation.blocks, blocks)
        if (!includeSoundEffects) {
            translation.blocks.removeAll { block -> isLikelySoundEffect(block, width, height) || block.fontStyle == SERVER_SFX }
        }
        translation.blocks.removeAll { block -> TranslationRecoveryPolicy.isWatermarkOrCredit(block.text) }
        return translation
    }

    /**
     * Fork: the translator sometimes returns an empty slot for the first lines of a sentence split over two
     * OCR blocks ("HOW FAR WILL HE" / "TWIST HUMAN LIVES?!"), translating the whole sentence in the other one.
     * An empty block was dropped and its English stayed on the page; now it joins the translated block right
     * above or below it, so it is erased with it and the translation gets the whole area.
     */
    private fun absorbSkippedFragments(
        blocks: List<TranslationBlock>,
        /** Fork: receives (fragment, neighbour) pairs left apart because they sit in different server balloons. */
        crossBalloon: MutableList<Pair<TranslationBlock, TranslationBlock>>? = null,
    ): List<TranslationBlock> {
        if (blocks.none { it.translation.isBlank() }) return blocks
        fun gap(a: TranslationBlock, b: TranslationBlock) =
            (maxOf(a.y, b.y) - minOf(a.y + a.height, b.y + b.height)).coerceAtLeast(0f)
        fun rect(b: TranslationBlock) = TranslationRegion(b.x, b.y, b.width, b.height)
        fun union(a: TranslationRegion, b: TranslationRegion): TranslationRegion {
            val l = minOf(a.x, b.x)
            val t = minOf(a.y, b.y)
            return TranslationRegion(l, t, maxOf(a.x + a.width, b.x + b.width) - l, maxOf(a.y + a.height, b.y + b.height) - t)
        }
        val out = blocks.toMutableList()
        val absorbed = HashSet<Int>()
        for ((fragIndex, frag) in blocks.withIndex()) {
            if (frag.translation.isNotBlank() || frag.eraseOnly || frag.text.count(Char::isLetter) < 2) continue
            if (TranslationRecoveryPolicy.isWatermarkOrCredit(frag.text)) continue
            val hostIndex = out.indices
                .filter { i ->
                    val t = out[i]
                    i != fragIndex && i !in absorbed && t.translation.isNotBlank() && !t.eraseOnly && !t.captionOnly &&
                        t.balloonDetected == frag.balloonDetected
                }
                .filter { i ->
                    val t = out[i]
                    val overlapX = minOf(t.x + t.width, frag.x + frag.width) - maxOf(t.x, frag.x)
                    val line = maxOf(frag.symHeight, t.symHeight, 8f)
                    overlapX >= 0.4f * minOf(t.width, frag.width) && gap(t, frag) <= 1.6f * line
                }
                .minByOrNull { gap(out[it], frag) } ?: continue
            val host = out[hostIndex]
            // Fork: never join text of two different server balloons (two touching balloons drawn as one text)
            val fb = frag.serverBalloon
            val hb = host.serverBalloon
            if (fb != null && hb != null && fb != hb) {
                crossBalloon?.add(frag to host)
                continue
            }
            val area = union(rect(host), rect(frag))
            val above = frag.y < host.y
            out[hostIndex] = host.copy(
                text = if (above) frag.text + " " + host.text else host.text + " " + frag.text,
                x = area.x,
                y = area.y,
                width = area.width,
                height = area.height,
                sourceRegions = host.sourceRegions.ifEmpty { listOf(rect(host)) } +
                    frag.sourceRegions.ifEmpty { listOf(rect(frag)) },
                sourceCleanupRegions = host.sourceCleanupRegions + frag.sourceCleanupRegions,
                cleanupRegion = union(host.cleanupRegion ?: rect(host), frag.cleanupRegion ?: rect(frag)),
                layoutRegion = if (host.balloonDetected) {
                    host.layoutRegion
                } else {
                    union(host.layoutRegion ?: rect(host), frag.layoutRegion ?: rect(frag))
                },
                contourLeftFractions = if (host.balloonDetected) host.contourLeftFractions else emptyList(),
                contourRightFractions = if (host.balloonDetected) host.contourRightFractions else emptyList(),
                dbnetCleanupMask = null,
                serverBalloon = host.serverBalloon ?: frag.serverBalloon,
                readingOrder = listOfNotNull(host.readingOrder, frag.readingOrder).minOrNull(),
            )
            absorbed += fragIndex
        }
        return out
    }

    /** Fork: text area and contour from the balloon outline the PC server's segmentation model found. */
    private fun applyServerBalloons(blocks: List<TranslationBlock>, balloons: List<OcrBalloon>, width: Int, height: Int) {
        for (block in blocks) {
            val index = ServerBalloonGeometry.balloonOf(block, balloons)
            if (index == null) {
                keepLayoutAtLeastTextSize(block)
                continue
            }
            val layout = ServerBalloonGeometry.layout(
                balloons[index],
                width.toFloat(),
                height.toFloat(),
                anchorX = if (eu.kanade.translation.presentation.CronosExp.on("wall")) block.x + block.width / 2f else null,
            ) ?: continue
            if (isGutterNotBalloon(block, layout.region)) {
                // a white gap between panels read as a balloon: letter the text where it was instead
                layoutAroundText(block, width.toFloat())
                continue
            }
            val balloon = balloons[index]
            block.layoutRegion = layout.region
            if (balloon.kind == "caixa") {
                // rectangular box: the whole width is usable on every line
                block.contourLeftFractions = emptyList()
                block.contourRightFractions = emptyList()
            } else {
                block.contourLeftFractions = layout.leftFractions
                block.contourRightFractions = layout.rightFractions
            }
            block.balloonDetected = true
            // never smaller than the original text (the mask inset can make small boxes narrower than it)
            val region = layout.region
            if (region.x > block.x + 1f || region.y > block.y + 1f ||
                region.x + region.width < block.x + block.width - 1f || region.y + region.height < block.y + block.height - 1f
            ) {
                val left = minOf(region.x, block.x)
                val top = minOf(region.y, block.y)
                val right = maxOf(region.x + region.width, block.x + block.width)
                val bottom = maxOf(region.y + region.height, block.y + block.height)
                val grown = TranslationRegion(left, top, right - left, bottom - top)
                block.layoutRegion = grown
                // Fork: keep the balloon shape (the "walls" that narrow the lines at the curved top/bottom),
                // re-measured for the bigger area and never narrower than the original text.
                val left2 = block.contourLeftFractions
                val right2 = block.contourRightFractions
                if (left2.size >= 3 && left2.size == right2.size) {
                    val (l, r) = regrowContour(left2, right2, region, grown, block)
                    block.contourLeftFractions = l
                    block.contourRightFractions = r
                } else {
                    block.contourLeftFractions = emptyList()
                    block.contourRightFractions = emptyList()
                }
            }
            balloon.backgroundColor?.let { bg ->
                block.backgroundColor = bg
                block.foregroundColor = readableTextColor(bg, balloon.textColor)
            }
            if (block.regionType == TranslationBlock.REGION_TYPE_SFX || block.regionType == TranslationBlock.REGION_TYPE_LABEL) {
                block.regionType = TranslationBlock.REGION_TYPE_DIALOGUE
            }
            when (balloon.kind) {
                "grito" -> block.regionType = TranslationBlock.REGION_TYPE_SHOUT
                "caixa" -> block.regionType = TranslationBlock.REGION_TYPE_CAPTION
            }
            block.geometryVersion = CURRENT_TRANSLATION_GEOMETRY_VERSION
        }
    }

    /**
     * Fork: the text area of a balloon never smaller than the original text. Merging two pieces of one
     * balloon grew the text box but kept the first piece's area, so the translation came out tiny.
     */
    private fun coverOriginalText(blocks: List<TranslationBlock>) {
        for (block in blocks) {
            if (!block.balloonDetected || block.captionOnly) continue
            val layout = block.layoutRegion ?: continue
            if (layout.x <= block.x + 1f && layout.y <= block.y + 1f &&
                layout.x + layout.width >= block.x + block.width - 1f && layout.y + layout.height >= block.y + block.height - 1f
            ) continue
            val left = minOf(layout.x, block.x)
            val top = minOf(layout.y, block.y)
            val grown = TranslationRegion(
                left, top,
                maxOf(layout.x + layout.width, block.x + block.width) - left,
                maxOf(layout.y + layout.height, block.y + block.height) - top,
            )
            val l = block.contourLeftFractions
            val r = block.contourRightFractions
            if (l.size >= 3 && l.size == r.size) {
                val (nl, nr) = regrowContour(l, r, layout, grown, block)
                block.contourLeftFractions = nl
                block.contourRightFractions = nr
            }
            block.layoutRegion = grown
        }
    }

    /** Contour rows measured in [from] moved to the larger [to] area, widened to cover the original text. */
    private fun regrowContour(
        left: List<Float>,
        right: List<Float>,
        from: TranslationRegion,
        to: TranslationRegion,
        text: TranslationBlock,
    ): Pair<List<Float>, List<Float>> {
        val n = left.size
        val newLeft = ArrayList<Float>(n)
        val newRight = ArrayList<Float>(n)
        for (j in 0 until n) {
            val y = to.y + (j + 0.5f) / n * to.height
            val k = kotlin.math.round(((y - from.y) / from.height.coerceAtLeast(1f)) * n - 0.5f).toInt().coerceIn(0, n - 1)
            var lx = from.x + left[k] * from.width
            var rx = from.x + right[k] * from.width
            if (y >= text.y && y <= text.y + text.height) {
                lx = minOf(lx, text.x)
                rx = maxOf(rx, text.x + text.width)
            }
            val w = to.width.coerceAtLeast(1f)
            newLeft += ((lx - to.x) / w).coerceIn(0f, 1f)
            newRight += ((rx - to.x) / w).coerceIn(0f, 1f)
        }
        return newLeft to newRight
    }

    /**
     * Fork: the balloon detector sometimes takes the white gutter between webtoon panels for a balloon. That
     * "balloon" is a tall, narrow band far taller than the text, while real balloons are wider than tall.
     */
    private fun isGutterNotBalloon(block: TranslationBlock, region: TranslationRegion): Boolean {
        if (block.height <= 0f || region.width <= 0f) return false
        val tallBand = region.height > region.width * 1.6f
        val farTallerThanText = region.height > block.height * 3.5f && region.height > block.width * 1.5f
        return tallBand && farTallerThanText
    }

    /** Text with no balloon: the translation goes over the original text, with a little room around it. */
    /**
     * Fork: a mixed-case aside kept apart from the ALL-CAPS text of its balloon (see the grouper) is lettered
     * where it was written, small, instead of sharing the whole balloon with the main text.
     */
    private fun keepAsidesInPlace(blocks: List<TranslationBlock>, pageWidth: Float) {
        for (aside in blocks) {
            val balloon = aside.serverBalloon ?: continue
            val host = blocks.firstOrNull {
                it !== aside && it.serverBalloon == balloon && it.text.length > aside.text.length
            } ?: continue
            if (!TranslationBlockGrouper.differentLetteringCase(host.text, aside.text)) continue
            val padX = aside.width * 0.08f
            val padY = aside.height * 0.08f
            val left = (aside.x - padX).coerceAtLeast(0f)
            val right = (aside.x + aside.width + padX).coerceAtMost(pageWidth)
            aside.layoutRegion = TranslationRegion(left, aside.y - padY, right - left, aside.height + 2 * padY)
            aside.contourLeftFractions = emptyList()
            aside.contourRightFractions = emptyList()
        }
    }

    private fun layoutAroundText(block: TranslationBlock, pageWidth: Float) {
        val padX = block.width * 0.15f
        val padY = block.height * 0.2f
        val left = (block.x - padX).coerceAtLeast(0f)
        val right = (block.x + block.width + padX).coerceAtMost(pageWidth)
        block.layoutRegion = TranslationRegion(left, block.y - padY, right - left, block.height + 2 * padY)
        block.contourLeftFractions = emptyList()
        block.contourRightFractions = emptyList()
        block.balloonDetected = false
    }

    /**
     * Fork: lettering color and outline measured by the PC server, per OCR line, copied to the blocks made
     * from those lines. Inside balloons the color only replaces the automatic one when it stays readable.
     */
    private fun applyServerLineStyles(blocks: List<TranslationBlock>, lines: List<OcrTextBlock>) {
        val styled = lines.filter { it.textColor != null || it.outlineColor != null || it.outlineWidth != null }
        if (styled.isEmpty()) return
        for (block in blocks) {
            val sources = block.sourceRegions.ifEmpty { listOf(TranslationRegion(block.x, block.y, block.width, block.height)) }
            val mine = styled.filter { line ->
                val cx = line.x + line.width / 2f
                val cy = line.y + line.height / 2f
                sources.any { cx in it.x..(it.x + it.width) && cy in it.y..(it.y + it.height) }
            }
            if (mine.isEmpty()) continue
            val text = mine.mapNotNull { it.textColor }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            val outline = mine.mapNotNull { it.outlineColor }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            val bg = block.backgroundColor
            if (text != null) {
                block.foregroundColor = snapInk(if (bg != null) readableTextColor(bg, text) else text)
            }
            if (outline != null) block.outlineColor = snapInk(outline)
            // Fork: median outline thickness of the block's lines (used by "blend lettering")
            val widths = mine.mapNotNull { it.outlineWidth }.sorted()
            if (widths.isNotEmpty()) block.outlineWidthPx = widths[widths.size / 2]
        }
    }

    /**
     * Fork: per-line hints from the PC server, copied to the blocks made from those lines: sound effects
     * ("tipo": "sfx"), lettering style ("fonte_estilo") and gradient ink ("cor_topo"/"cor_base").
     */
    private fun applyServerLineHints(blocks: List<TranslationBlock>, lines: List<OcrTextBlock>) {
        val hinted = lines.filter { it.soundEffect || it.fontStyle != null || it.gradientTop != null || it.caption }
        if (hinted.isEmpty()) return
        for (block in blocks) {
            val sources = block.sourceRegions.ifEmpty { listOf(TranslationRegion(block.x, block.y, block.width, block.height)) }
            val mine = lines.filter { line ->
                val cx = line.x + line.width / 2f
                val cy = line.y + line.height / 2f
                sources.any { cx in it.x..(it.x + it.width) && cy in it.y..(it.y + it.height) }
            }
            if (mine.isEmpty()) continue
            // Fork: a title/logo the server could not erase cleanly (and left untouched): caption under it
            if (mine.count { it.caption } * 2 > mine.size) {
                block.captionOnly = true
                block.aotPatchBase64 = null
                block.aotPatchRegion = null
            }
            // Only the layout model's "tipo": "sfx" (a real sound-effect mask) makes a block a sound effect.
            // "fonte_estilo" only picks the font: a stylized line ("THAT'S WHEN I STRIKE!") classed "sfx" by
            // its look is still dialogue and was being dropped untranslated.
            if (mine.count { it.soundEffect } * 2 > mine.size) {
                block.fontStyle = SERVER_SFX
                block.regionType = TranslationBlock.REGION_TYPE_SFX
            } else {
                block.fontStyle = mine.mapNotNull { it.fontStyle }.filter { it != SERVER_SFX }
                    .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: block.fontStyle
            }
            // gradient: top color of the first line, bottom color of the last one
            val ordered = mine.sortedBy { it.y }
            block.gradientTopColor = ordered.firstNotNullOfOrNull { it.gradientTop }
            block.gradientBottomColor = ordered.lastOrNull { it.gradientBottom != null }?.gradientBottom
        }
    }

    /** Fork: a scan makes black lettering dark grey and white a bit dirty; grey-ish ink goes back to pure black/white. */
    private fun snapInk(c: Int): Int {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        if (maxOf(r, g, b) - minOf(r, g, b) > 40) return c // real color: keep it
        val luma = 0.299f * r + 0.587f * g + 0.114f * b
        return when {
            luma < 90f -> 0xFF000000.toInt()
            luma > 170f -> 0xFFFFFFFF.toInt()
            else -> c
        }
    }

    /** The original lettering color, unless it is too close to the balloon fill to read (then black or white). */
    private fun readableTextColor(background: Int, text: Int?): Int {
        fun luma(c: Int) = (0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF))
        // grey lettering on a black balloon read badly ("SITU-ATION!!"): demand clear contrast
        if (text != null && kotlin.math.abs(luma(text) - luma(background)) >= 150f) return text
        return if (luma(background) < 128f) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
    }

    /**
     * Text the balloon model did not place in a balloon (see-through balloons, captions, signs) keeps the
     * phone's own analysis, but that guess can come out smaller than the original lettering, which makes
     * the translation tiny. Never let the area shrink below the original text box.
     */
    private fun keepLayoutAtLeastTextSize(block: TranslationBlock) {
        val layout = block.layoutRegion ?: return
        if (layout.width >= block.width && layout.height >= block.height) return
        val left = minOf(layout.x, block.x)
        val top = minOf(layout.y, block.y)
        val right = maxOf(layout.x + layout.width, block.x + block.width)
        val bottom = maxOf(layout.y + layout.height, block.y + block.height)
        block.layoutRegion = TranslationRegion(left, top, right - left, bottom - top)
        block.contourLeftFractions = emptyList()
        block.contourRightFractions = emptyList()
    }

    private fun analyzeTranslationBlocks(blocks: List<TranslationBlock>, analyzer: SpeechBubbleAnalyzer) {
        blocks.forEach { block ->
            applyBubbleAnalysis(block, analyzer.analyze(block))
        }
    }

    private fun applyBubbleAnalysis(
        block: TranslationBlock,
        analysis: eu.kanade.translation.recognizer.SpeechBubbleAnalysis,
    ) {
        block.cleanupRegion = analysis.cleanupRegion
        block.layoutRegion = analysis.layoutRegion
        block.backgroundColor = analysis.backgroundColor
        block.foregroundColor = analysis.foregroundColor
        block.balloonDetected = analysis.balloonDetected
        block.regionType = analysis.regionType
        block.contourLeftFractions = analysis.contourLeftFractions
        block.contourRightFractions = analysis.contourRightFractions
        block.geometryVersion = CURRENT_TRANSLATION_GEOMETRY_VERSION
    }

    private fun isTranslatableBlock(block: TranslationBlock): Boolean {
        return TranslationRecoveryPolicy.isTranslatable(block)
    }

    private fun decodeAnalysisBitmap(file: UniFile, width: Int, height: Int): Bitmap? = runCatching {
        var sampleSize = 1
        while (true) {
            val sampledPixels = (width / sampleSize).toLong() * (height / sampleSize).toLong()
            val nextSampleSize = sampleSize * 2
            if (sampledPixels <= MAX_ANALYSIS_PIXELS || width / nextSampleSize < MIN_ANALYSIS_WIDTH) break
            sampleSize = nextSampleSize
        }
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
            inSampleSize =
                sampleSize
        }
        file.openInputStream().use { BitmapFactory.decodeStream(it, null, options) }
    }.getOrNull()

    private fun isLikelySoundEffect(block: TranslationBlock, pageWidth: Int, pageHeight: Int): Boolean {
        if (block.balloonDetected) return false
        val compactText = block.text.filterNot(Char::isWhitespace)
        if (compactText.length !in 1..12) return false
        val words = block.text.split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        if (words.size >= 2 || block.text.any { it in "?!.,\"'…" }) return false
        val glyphWidthRatio = block.symWidth / pageWidth.coerceAtLeast(1)
        val glyphHeightRatio = block.symHeight / pageHeight.coerceAtLeast(1)
        return glyphWidthRatio >= 0.045f || glyphHeightRatio >= 0.045f
    }

    private fun getChapterPages(chapterPath: UniFile): ChapterPages {
        if (chapterPath.isFile) {
            val reader = chapterPath.archiveReader(context)
            try {
                val pages = reader.useEntries { entries ->
                    entries.filter { it.isFile && ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! } }
                        .sortedWith { f1, f2 -> f1.name.compareToCaseInsensitiveNaturalOrder(f2.name) }
                        .map { entry -> Pair(entry.name) { reader.getInputStream(entry.name)!! } }.toList()
                }
                return ChapterPages(pages, reader)
            } catch (error: Throwable) {
                reader.close()
                throw error
            }
        } else {
            val pages = chapterPath.listFiles()!!.filter { ImageUtil.isImage(it.name) }
                .map { entry -> Pair(entry.name!!) { entry.openInputStream() } }.toList()
            return ChapterPages(pages)
        }
    }

    private class ChapterPages(
        val pages: List<Pair<String, () -> InputStream>>,
        private val closeable: Closeable? = null,
    ) : Closeable {
        override fun close() {
            closeable?.close()
        }
    }

    private fun areAllTranslationsFinished(): Boolean {
        val now = System.currentTimeMillis()
        return queueState.value.none {
            it.status.value <= Translation.State.TRANSLATING.value &&
                !isWaitingForFutureResume(it, now)
        }
    }

    private fun addToQueue(
        translation: Translation,
        origin: TranslationRequestOrigin = TranslationRequestOrigin.USER_ACTION,
    ) {
        synchronized(sessionLock) {
            if (_queueState.value.isEmpty() &&
                !isRunning
            ) {
                completedChaptersInSession = 0
                totalChaptersInSession = 0
            }
            totalChaptersInSession++
        }
        translation.status = Translation.State.QUEUE
        translation.updateProgress(
            stage = TranslationStage.QUEUED,
            completedPages = 0,
            totalPages = 0,
            progressPercent = null,
            resumeAtMs = null,
            detailMessage = null,
        )
        _queueState.update { it + translation }
        queueStore.upsert(
            PersistedTranslationJob(
                chapterId = translation.chapter.id,
                mangaId = translation.manga.id,
                mangaTitle = translation.manga.title,
                chapterName = translation.chapter.name,
                scanlator = translation.chapter.scanlator,
                sourceId = translation.source.id,
                fromLangName = translation.fromLang.name,
                toLangName = translation.toLang.name,
                origin = origin.name,
                state = PersistedTranslationState.PENDING,
            ),
        )
    }

    private fun removeFromQueue(translation: Translation) {
        autoResumeAttemptsByChapter.remove(translation.chapter.id)
        val isCompleted = translation.status == Translation.State.TRANSLATED ||
            translation.progress.stage == TranslationStage.COMPLETED
        _queueState.update {
            if (!isCompleted &&
                (translation.status == Translation.State.TRANSLATING || translation.status == Translation.State.QUEUE)
            ) {
                translation.status = Translation.State.NOT_TRANSLATED
                translation.updateProgress(TranslationStage.IDLE, 0, 0, null)
            }
            it - translation
        }
        if (!isCompleted) {
            queueStore.updateProgress(
                chapterId = translation.chapter.id,
                state = PersistedTranslationState.CANCELLED,
                resumeAtMs = null,
            )
        }
    }

    private inline fun removeFromQueueIf(predicate: (Translation) -> Boolean) {
        _queueState.update { queue ->
            val translations = queue.filter { predicate(it) }
            translations.forEach { translation ->
                autoResumeAttemptsByChapter.remove(translation.chapter.id)
                val isCompleted = translation.status == Translation.State.TRANSLATED ||
                    translation.progress.stage == TranslationStage.COMPLETED
                if (!isCompleted &&
                    (translation.status == Translation.State.TRANSLATING || translation.status == Translation.State.QUEUE)
                ) {
                    translation.status = Translation.State.NOT_TRANSLATED
                    translation.updateProgress(TranslationStage.IDLE, 0, 0, null)
                }
                if (!isCompleted) {
                    queueStore.updateProgress(
                        chapterId = translation.chapter.id,
                        state = PersistedTranslationState.CANCELLED,
                        resumeAtMs = null,
                    )
                }
            }
            queue - translations
        }
    }

    fun removeFromQueue(chapter: Chapter) {
        removeFromQueueIf { it.chapter.id == chapter.id }
    }
    fun removeFromQueue(manga: Manga) {
        removeFromQueueIf { it.manga.id == manga.id }
    }

    private fun internalClearQueue() {
        _queueState.update {
            it.forEach { translation ->
                if (translation.status == Translation.State.TRANSLATING ||
                    translation.status == Translation.State.QUEUE
                ) {
                    translation.status = Translation.State.NOT_TRANSLATED
                }
            }
            emptyList()
        }
        queueStore.clearPendingAndPaused()
        synchronized(sessionLock) {
            completedChaptersInSession = 0
            totalChaptersInSession = 0
        }
        notifier.dismissProgress()
    }

    fun onWorkerFinished() {
        synchronized(sessionLock) {
            completedChaptersInSession = 0
            totalChaptersInSession = _queueState.value.count { it.status == Translation.State.ERROR }
        }
        if (!isPaused) releaseOcrEngineAsync()
        notifier.dismissProgress()
    }

    private fun releaseOcrEngineAsync() {
        scope.launch {
            try {
                ocrEngineManager.release()
            } catch (error: Throwable) {
                logcat(LogPriority.ERROR, error)
            }
            if (activeInpaintJobs.get() == 0) {
                try {
                    aotInpaintClient.close()
                } catch (error: Throwable) {
                    logcat(LogPriority.ERROR, error)
                }
            }
        }
    }

    private fun currentSessionTotal(): Int = synchronized(sessionLock) {
        totalChaptersInSession.coerceAtLeast(completedChaptersInSession + 1)
    }

    private fun elapsedMs(startNanos: Long): Long = (System.nanoTime() - startNanos) / NANOS_PER_MILLISECOND

    internal companion object {
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val MAX_ANALYSIS_PIXELS = 6_000_000L
        const val MIN_ANALYSIS_WIDTH = 128
        const val WARM_OCR_MIN_AVAIL_BYTES = 600L * 1024L * 1024L

        /**
         * Pages sent to the PC OCR server at once. The server reads two at a time on the GPU; the third is
         * already uploaded and waiting, so the next page never waits on the network.
         */
        const val PC_SERVER_PAGES_IN_FLIGHT = 3

        /** Key of the single page handed to the translator by [translateLivePage]. */
        const val LIVE_PAGE_KEY = "live"

        /** Longest a chapter waits for AniList names before translating (the lookup itself runs during OCR). */
        const val GLOSSARY_SEED_MAX_WAIT_MS = 3_000L

        /** Engines that read the glossary prompt and return `__terms__`. */
        val GLOSSARY_LLM_ENGINES = setOf(
            TextTranslators.GEMINI,
            TextTranslators.GROQ,
            TextTranslators.DEEPSEEK,
            TextTranslators.CUSTOM_OPENAI,
        )
        const val MAX_AUTO_RESUME_ATTEMPTS = 3
        internal const val MIN_PARALLEL_PAGES = TranslationConcurrencyController.MIN_PARALLEL_PAGES
        internal const val MAX_PARALLEL_PAGES = TranslationConcurrencyController.MAX_PARALLEL_PAGES

        internal fun resolveEffectiveParallelPages(
            configured: Int,
            snapshot: TranslationConcurrencyController.DevicePressureSnapshot,
        ): Int = TranslationConcurrencyController.computeSafePermits(configured, snapshot)

        internal fun resolveEffectiveParallelPages(
            configured: Int,
            lowMemory: Boolean,
            availMemBytes: Long,
        ): Int {
            val snapshot = TranslationConcurrencyController.DevicePressureSnapshot(
                totalMemBytes = 8_192L * 1024L * 1024L,
                availMemBytes = availMemBytes,
                lowMemory = lowMemory,
                isLowRamDevice = false,
                heapUsedRatio = 0.25f,
                cpuCores = 8,
                thermalStatus = 0,
                lastTrimLevel = 0,
            )
            return TranslationConcurrencyController.computeSafePermits(configured, snapshot)
        }
    }
}

internal fun groupWithSelectiveReanalysis(
    blocks: MutableList<TranslationBlock>,
    strict: Boolean,
    readingOrderMode: Int,
    panelBarrier: ((TranslationBlock, TranslationBlock) -> Boolean)? = null,
    analyzeBlocks: (List<TranslationBlock>) -> Unit,
    sameBalloon: ((TranslationBlock, TranslationBlock) -> Boolean?)? = null,
): MutableList<TranslationBlock> {
    val preGroupInstances = Collections.newSetFromMap(IdentityHashMap<TranslationBlock, Boolean>()).apply {
        addAll(blocks)
    }
    val grouped = TranslationBlockGrouper.group(
        blocks = blocks,
        strict = strict,
        readingOrderMode = readingOrderMode,
        panelBarrier = panelBarrier,
        sameBalloon = sameBalloon,
    )
    val newlyMerged = grouped.filter { it !in preGroupInstances }
    if (newlyMerged.isNotEmpty()) {
        analyzeBlocks(newlyMerged)
    }
    return grouped
}

/** Fork: "fonte_estilo"/"tipo" value the PC server uses for sound effects. */
private const val SERVER_SFX = "sfx"

/** Fork: apostrophes and question marks show tilted lettering is speech, not a sound effect. */
private const val SPEECH_MARKS = "'\u2019?"
