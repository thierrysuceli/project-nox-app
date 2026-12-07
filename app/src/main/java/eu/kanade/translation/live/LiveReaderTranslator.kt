package eu.kanade.translation.live

import android.content.Context
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.movedBy
import eu.kanade.translation.presentation.prewarmCleanupPatches
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.recognizer.online.PcServerOcrEngine
import eu.kanade.translation.translator.TextTranslatorLanguage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Fork: translates an online chapter while it is being read. As each page image reaches the reader's cache,
 * it is read (PC server or phone OCR), fitted to its balloons, translated and drawn over the page. Pages near
 * the one being read go first. Results are kept per chapter, so reopening the chapter costs nothing.
 *
 * Only pages near the one being read are translated (a long chapter is not translated all at once) unless
 * the whole chapter was asked for; work pauses while the reader is in the background, and closing the reader
 * or changing chapter cancels it.
 */
class LiveReaderTranslator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onPageTranslated: (ReaderPage) -> Unit,
    private val translationManager: TranslationManager = Injekt.get(),
    private val preferences: TranslationPreferences = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    /** Fork: translating a chapter from the chapter list, with no reader open ([WholeChapterTranslations]). */
    private val background: Boolean = false,
) {
    private var session: Session? = null

    private val _progress = MutableStateFlow<LiveProgress?>(null)

    /** Fork: how far the current chapter is (pages done, failed, total, whether the work ended). */
    val progress: StateFlow<LiveProgress?> = _progress.asStateFlow()

    private val _waitingPage = MutableStateFlow<Int?>(null)

    /** 1-based number of the page the reader is waiting on before showing it, or null when not waiting. */
    val waitingPage: StateFlow<Int?> = _waitingPage.asStateFlow()

    /** The reader chose to read without waiting for the first translated page. */
    fun skipWaiting() {
        _waitingPage.value = null
    }

    /** The reader left the screen: stop sending pages, keep what is already translated. */
    fun pause() {
        session?.cancel(settle = false)
    }

    /** The reader is visible again: carry on from the page being read. */
    fun resume() {
        session?.takeIf { !it.isActive }?.start()
    }

    /**
     * Starts translating [chapter] if it is an online chapter; downloaded chapters use their saved translation.
     * [forced] = the reader was opened with the chapter's live-translate button (otherwise the "always" setting).
     */
    fun attach(chapter: ReaderChapter, manga: Manga, forced: Boolean = false, whole: Boolean = false) {
        val chapterId = chapter.chapter.id ?: return
        val pages = chapter.pages ?: return
        // Fork: the reader takes over a chapter being translated from the chapter list, and keeps doing all of it
        val takenOver = !background && WholeChapterTranslations.takeOver(chapterId)
        if (chapter.pageLoader !is HttpPageLoader || !(forced || takenOver || preferences.liveTranslateOnline().get())) {
            stop()
            return
        }
        val current = session
        if (current != null && current.chapterId == chapterId && current.pages === pages) return
        current?.cancel()
        session = Session(chapterId, chapter, pages, manga, whole || takenOver).also { it.start() }
    }

    fun onPageSelected(page: ReaderPage) {
        val current = session ?: return
        if (page.chapter.chapter.id == current.chapterId) current.focus.value = page.index
    }

    fun stop() {
        session?.cancel()
        session = null
        _waitingPage.value = null
        _progress.value = null
    }

    private inner class Session(
        val chapterId: Long,
        val chapter: ReaderChapter,
        val pages: List<ReaderPage>,
        val manga: Manga,
        private val askedWhole: Boolean,
    ) {
        val focus = MutableStateFlow(chapter.requestedPage.coerceIn(0, (pages.size - 1).coerceAtLeast(0)))
        private val lock = Any()
        private val claimed = HashSet<Int>()
        private val failed = HashSet<Int>()

        /** Page index -> result shown (own blocks plus the neighbours' cut balloons); empty = no text. */
        private val results = ConcurrentHashMap<Int, PageTranslation>()
        private var job: Job? = null

        /** Fork: page index -> the page's own result, before the neighbours' cut balloons are added. */
        private val own = HashMap<Int, PageTranslation>()

        /** Parts of cut balloons for a slice: target page index -> (page they come from -> piece). */
        private val incoming = HashMap<Int, MutableMap<Int, Spill>>()

        /** Fork: limits the pages polling the server for a refined layout at the same time. */
        private val refineSlots = Semaphore(LiveRefinement.MAX_CONCURRENT)

        /** Fork: every page of the chapter, not only the ones near the page being read (setting or cloud dialog). */
        @Volatile private var wholeChapter = false

        /** Page the reader is held on until it is translated (the page the chapter opened at). */
        @Volatile private var waitIndex: Int? = null

        val isActive: Boolean get() = job?.isActive == true

        fun start() {
            synchronized(lock) { claimed.clear() } // pages being read when it was paused go back in line
            job = scope.launch(Dispatchers.IO) {
                val source = sourceManager.get(manga.source)
                val fromLang = TextRecognizerLanguage.fromPref(preferences.translateFromLanguage(), source?.lang)
                val toLang = TextTranslatorLanguage.fromPref(preferences.translateToLanguage())
                val cacheFile = LiveTranslationCache.file(context, chapterId, fromLang, toLang)
                val wholeMarker = LiveTranslationCache.wholeChapterFile(cacheFile)
                wholeChapter = askedWhole || preferences.liveTranslateWholeChapter().get() || wholeMarker.exists()
                // Fork: a version picked in the cloud dialog replaces what was translated here before
                swapInChosenPack(cacheFile)
                if (results.isEmpty()) restore(cacheFile)
                // Fork: nothing here yet: someone may have shared this chapter already (no OCR, no translation)
                if (results.isEmpty() && CloudPacks.configured()) {
                    val pack = runCatching {
                        val key = CloudPacks.keysFor(manga, chapter.chapter.url).chapter
                        CloudPacks.downloadBest(key)?.let { TranslationPack.decode(it, pages.size) }
                    }.onFailure {
                        if (it is CancellationException) throw it
                        logcat(LogPriority.WARN, it) { "Cloud pack download failed" }
                    }.getOrNull()
                    if (pack != null && results.isEmpty()) {
                        logcat(LogPriority.INFO) { "Cloud pack found: ${pack.size} pages" }
                        load(pack)
                        save(cacheFile)
                    }
                }
                report()
                val usePcServer = OcrEngineType.fromPref(preferences.ocrEngine()) == OcrEngineType.PC_SERVER
                if (waitIndex == null && !resumedOnce) {
                    resumedOnce = true
                    val first = focus.value
                    if (first in pages.indices && !results.containsKey(first)) {
                        waitIndex = first
                        _waitingPage.value = first + 1
                    }
                }
                val pcServer = if (usePcServer) {
                    PcServerOcrEngine(context, fromLang, preferences)
                } else {
                    null
                }
                // The PC server reads two pages at a time and a third waits uploaded; the phone engine reads one.
                val workers = if (pcServer != null) PC_SERVER_WORKERS else 1
                try {
                    coroutineScope {
                        val refinements = this
                        repeat(workers) { worker ->
                            launch {
                                // The first page travels alone so it shows up sooner; the others follow it.
                                if (worker > 0) {
                                    withTimeoutOrNull(FIRST_PAGE_HEAD_START_MS) { while (results.isEmpty()) delay(100) }
                                }
                                work(fromLang, toLang, pcServer, cacheFile, refinements)
                                if (allSettled()) wholeMarker.delete() // the whole chapter was asked for and is done
                            }
                        }
                    }
                    report(finished = true)
                } finally {
                    withContext(NonCancellable) { pcServer?.release() }
                }
            }
        }

        private var resumedOnce = false

        fun cancel(settle: Boolean = true) {
            job?.cancel()
            if (settle) settleWait(force = true)
        }

        /** Lets the reader show the page once the awaited page is done (translated, textless or failed). */
        private fun settleWait(index: Int? = null, force: Boolean = false) {
            val target = waitIndex ?: return
            if (force || index == target) {
                waitIndex = null
                if (session === this) _waitingPage.value = null
            }
        }

        private suspend fun restore(cacheFile: File) {
            if (!cacheFile.exists()) return
            val saved = runCatching {
                Json.decodeFromString<Map<String, PageTranslation>>(cacheFile.readText())
            }.getOrNull() ?: return
            load(saved)
        }

        /** Shows saved results (page index as text -> result) as if they had just been translated. */
        private suspend fun load(saved: Map<String, PageTranslation>) {
            for ((key, translation) in saved) {
                val index = key.toIntOrNull()?.takeIf { it in pages.indices } ?: continue
                synchronized(lock) { own[index] = translation }
                results[index] = translation
                if (translation.blocks.isNotEmpty()) show(pages[index], translation)
            }
            report()
        }

        /** Fork: publishes how far this chapter is, for the chapter list's counter. */
        private fun report(finished: Boolean = false) {
            if (session !== this) return
            val failedCount = synchronized(lock) { failed.size }
            _progress.value = LiveProgress(results.size, failedCount, pages.size, finished)
        }

        private suspend fun work(
            fromLang: TextRecognizerLanguage,
            toLang: TextTranslatorLanguage,
            pcServer: PcServerOcrEngine?,
            cacheFile: File,
            refinements: CoroutineScope,
        ) {
            while (true) {
                val page = claimNext()
                if (page == null) {
                    if (allSettled()) return
                    delay(IDLE_RETRY_MS) // nothing left near the page being read: wait for the reader to move on
                    continue
                }
                // Fork: far pages the reader isn't loading are fetched here when the whole chapter is wanted
                if (wholeChapter && (page.status == Page.State.Queue || page.status is Page.State.Error)) {
                    (chapter.pageLoader as? HttpPageLoader)?.loadQuietly(page)
                }
                val ready = withTimeoutOrNull(WAIT_FOR_IMAGE_MS) {
                    page.statusFlow.first { it == Page.State.Ready || it is Page.State.Error }
                }
                when {
                    ready == null -> {
                        // The image isn't loading yet (far from the page being read): try another page.
                        release(page.index, failed = false)
                        delay(IDLE_RETRY_MS)
                        continue
                    }
                    ready is Page.State.Error -> {
                        release(page.index, failed = true)
                        settleWait(page.index)
                        continue
                    }
                }
                val done = try {
                    translate(page, fromLang, toLang, pcServer)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logcat(LogPriority.WARN, e) { "Live translation failed for page ${page.index}" }
                    release(page.index, failed = true)
                    report()
                    settleWait(page.index)
                    continue
                }
                val shown = publish(page.index, done.result.page ?: PageTranslation(), done.stitch)
                release(page.index, failed = false)
                settleWait(page.index)
                for ((index, translation) in shown) {
                    if (index == page.index && translation.blocks.isEmpty()) continue
                    show(pages[index], translation)
                }
                save(cacheFile)
                report()
                // Fork: the server is finishing a better layout for this page: fetch it and swap it in silently
                val refineId = done.result.refineId
                val kept = done.keptFile
                if (refineId != null && pcServer != null && kept != null) {
                    refinements.launch {
                        refine(page, kept, refineId, done, fromLang, toLang, pcServer, cacheFile)
                    }.invokeOnCompletion { kept.delete() } // also when cancelled before it started
                } else {
                    kept?.delete()
                }
            }
        }

        /**
         * Stores [translation] as page [index]'s own result, hands its cut balloons to the neighbour slices
         * (replacing what this page sent them before) and recomposes the pages involved. Returns the pages to
         * show again, with what to show.
         */
        private fun publish(index: Int, translation: PageTranslation, stitch: LivePageStitcher.Stitch?): List<Pair<Int, PageTranslation>> {
            val outgoing = if (stitch != null) spillsOf(index, translation, stitch) else emptyMap()
            return synchronized(lock) {
                own[index] = translation
                for (target in listOf(index - 1, index + 1)) {
                    val spill = outgoing[target]
                    if (spill != null) {
                        incoming.getOrPut(target) { HashMap() }[index] = spill
                    } else {
                        incoming[target]?.remove(index)
                    }
                }
                listOf(index, index - 1, index + 1).mapNotNull { i ->
                    if (i !in pages.indices) return@mapNotNull null
                    val base = own[i] ?: return@mapNotNull null
                    val composed = incoming[i].orEmpty().values.fold(base) { acc, spill -> withSpill(acc, spill) }
                    // a neighbour with nothing new from this page keeps its result object (no redraw)
                    if (i != index && outgoing[i] == null && !hadSpillFrom(i, index)) {
                        return@mapNotNull null
                    }
                    results[i] = composed
                    i to composed
                }.also { sentBefore[index] = outgoing.keys }
            }
        }

        /** Neighbours page index sent a cut balloon to last time (so a refinement that drops it redraws them). */
        private val sentBefore = HashMap<Int, Set<Int>>()

        private fun hadSpillFrom(target: Int, origin: Int): Boolean = sentBefore[origin]?.contains(target) == true

        /**
         * Fork: polls the PC server for the refined layout of [page] (2, 4, 8, 15 s after it was shown), re-runs
         * the page with it reusing the translations already paid for, and swaps it in only if something visible
         * changed. Stops when the session ends (chapter closed, translation off) or the reader moved far away.
         */
        private suspend fun refine(
            page: ReaderPage,
            file: File,
            refineId: String,
            first: Translated,
            fromLang: TextRecognizerLanguage,
            toLang: TextTranslatorLanguage,
            pcServer: PcServerOcrEngine,
            cacheFile: File,
        ) {
            try {
                var refined: eu.kanade.translation.recognizer.OcrPage? = null
                for (wait in LiveRefinement.POLL_DELAYS_MS) {
                    delay(wait)
                    if (!stillWanted(page.index)) return
                    refined = refineSlots.withPermit {
                        try {
                            pcServer.refine(refineId, first.result.textCorrections)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Throwable) {
                            logcat(LogPriority.WARN, e) { "Live refine poll failed for page ${page.index}" }
                            null
                        }
                    }
                    if (refined != null) break
                }
                val ocr = refined ?: return
                if (!stillWanted(page.index)) return
                val again = refineSlots.withPermit {
                    translationManager.translateLivePage(
                        imageFile = file,
                        fromLang = fromLang,
                        toLang = toLang,
                        mangaTitle = manga.title,
                        chapterName = chapter.chapter.name,
                        pcServerEngine = pcServer,
                        ownTop = first.stitch?.top ?: 0,
                        ownHeight = first.stitch?.height,
                        previousLines = previousLines(page.index),
                        ocrOverride = ocr,
                        reuse = first.result.translations,
                    )
                }
                val refinedPage = again.page ?: PageTranslation()
                val before = synchronized(lock) { own[page.index] }
                if (!LiveRefinement.meaningfullyChanged(before, refinedPage)) return
                // patches decoded before the swap, so the original text never shows through for a moment
                runCatching { prewarmCleanupPatches(refinedPage) }
                val shown = publish(page.index, refinedPage, first.stitch)
                for ((index, translation) in shown) show(pages[index], translation)
                save(cacheFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "Live refinement failed for page ${page.index}" }
            }
        }

        /** The page is still near the one being read (refining a page left far behind is wasted work). */
        private fun stillWanted(index: Int): Boolean {
            if (wholeChapter) return true
            val at = focus.value
            return index in (at - REFINE_KEEP_BEHIND)..(at + PAGES_AHEAD)
        }

        private suspend fun translate(
            page: ReaderPage,
            fromLang: TextRecognizerLanguage,
            toLang: TextTranslatorLanguage,
            pcServer: PcServerOcrEngine?,
        ): Translated {
            val stream = page.stream ?: return Translated(LivePageResult(null), null, null)
            val file = File(context.cacheDir, "$PAGES_DIR/$chapterId-${page.index}.img")
            file.parentFile?.mkdirs()
            var keep: File? = null
            try {
                // neighbour slices glued above/below, so a balloon cut by the slice line is read whole
                val previous = pages.getOrNull(page.index - 1)?.takeIf { it.status == Page.State.Ready }
                val next = pages.getOrNull(page.index + 1)?.let { awaitNeighbour(it) }
                val stitch = runCatching { LivePageStitcher.write(page, previous, next, file) }.getOrElse {
                    stream().use { input -> file.outputStream().use { input.copyTo(it) } }
                    null
                }
                val translation = translationManager.translateLivePage(
                    imageFile = file,
                    fromLang = fromLang,
                    toLang = toLang,
                    mangaTitle = manga.title,
                    chapterName = chapter.chapter.name,
                    pcServerEngine = pcServer,
                    ownTop = stitch?.top ?: 0,
                    ownHeight = stitch?.height,
                    previousLines = previousLines(page.index),
                )
                // Fork: the image stays until the refined layout arrives (it is read again then)
                if (translation.refineId != null && pcServer != null) {
                    val refineFile = File(file.parentFile, "$chapterId-${page.index}-refine.img")
                    refineFile.delete()
                    if (file.renameTo(refineFile)) keep = refineFile
                }
                return Translated(translation, stitch, keep)
            } finally {
                if (keep == null) file.delete()
            }
        }

        /**
         * Balloons of this page cut by the slice line, moved into the neighbour slice's coordinates, so each
         * slice draws its own part of the translation (a slice can't draw outside itself).
         */
        private fun spillsOf(index: Int, page: PageTranslation, stitch: LivePageStitcher.Stitch): Map<Int, Spill> {
            val height = stitch.height.toFloat()
            val drawn = page.blocks.filter { !it.eraseOnly && !it.captionOnly && it.translation.isNotBlank() }
            val up = drawn.filter { it.y < 0f && it.y + it.height > 0f }
            val down = drawn.filter { it.y < height && it.y + it.height > height }
            return buildMap {
                if (up.isNotEmpty() && stitch.previousHeight != null) {
                    val h = stitch.previousHeight.toFloat()
                    put(index - 1, Spill(up.map { it.movedBy(h) }, stitch.width.toFloat(), h))
                }
                if (down.isNotEmpty() && stitch.nextHeight != null) {
                    put(index + 1, Spill(down.map { it.movedBy(-height) }, stitch.width.toFloat(), stitch.nextHeight.toFloat()))
                }
            }
        }

        /**
         * Lines already translated on the pages right before [index] (reading order), sent to the translator
         * as context so a page is not translated as if it stood alone.
         */
        private fun previousLines(index: Int): List<Pair<String, String>> {
            val lines = ArrayList<Pair<String, String>>()
            for (i in maxOf(0, index - CONTEXT_PAGES) until index) {
                val done = results[i] ?: continue
                done.blocks
                    .filter { !it.eraseOnly && it.translation.isNotBlank() && it.text.any(Char::isLetter) }
                    .sortedWith(compareBy({ it.y }, { it.x }))
                    .forEach { lines += oneLine(it.text) to oneLine(it.translation) }
            }
            return lines.takeLast(CONTEXT_LINES)
        }

        private fun oneLine(text: String): String = text.split('\n', '\r').joinToString(" ").trim().take(140)

        /** The next slice if it is loaded or loading (the reader preloads it); null when it is not coming soon. */
        private suspend fun awaitNeighbour(page: ReaderPage): ReaderPage? {
            when (page.status) {
                Page.State.Ready -> return page
                is Page.State.Error, Page.State.Queue -> return null
                else -> Unit
            }
            val state = withTimeoutOrNull(NEIGHBOUR_WAIT_MS) {
                page.statusFlow.first { it == Page.State.Ready || it is Page.State.Error }
            }
            return page.takeIf { state == Page.State.Ready }
        }

        /**
         * Next page to translate: the page being read, then the next [PAGES_AHEAD], then the [PAGES_BEHIND]
         * before it. Pages further away wait until the reader gets near them.
         */
        private fun claimNext(): ReaderPage? = synchronized(lock) {
            if (pages.isEmpty()) return null
            val start = focus.value.coerceIn(0, pages.lastIndex)
            val order = if (wholeChapter) {
                (start..pages.lastIndex) + (start - 1 downTo 0)
            } else {
                (start..minOf(pages.lastIndex, start + PAGES_AHEAD)) +
                    (start - 1 downTo maxOf(0, start - PAGES_BEHIND))
            }
            val pending = order.filter { it !in claimed && it !in failed && !results.containsKey(it) }
            if (pending.isEmpty()) return null
            val pick = pending.firstOrNull { pages[it].status == Page.State.Ready } ?: pending.first()
            claimed.add(pick)
            pages[pick]
        }

        private fun allSettled(): Boolean = synchronized(lock) {
            pages.indices.all { it in failed || results.containsKey(it) }
        }

        private fun release(index: Int, failed: Boolean) {
            synchronized(lock) {
                claimed.remove(index)
                if (failed) this.failed.add(index)
            }
        }

        private suspend fun show(page: ReaderPage, translation: PageTranslation) {
            withContext(Dispatchers.Main) {
                page.translation = translation
                onPageTranslated(page)
            }
        }

        /** Fork: the cloud version picked for this chapter, if any, becomes its translation here. */
        private suspend fun swapInChosenPack(cacheFile: File) {
            val chosen = LiveTranslationCache.chosenPackFile(cacheFile)
            if (!chosen.exists()) return
            val pack = runCatching { TranslationPack.decode(chosen.readBytes(), pages.size) }.getOrNull()
            chosen.delete()
            if (pack == null) return
            synchronized(lock) {
                own.clear()
                incoming.clear()
                sentBefore.clear()
            }
            results.clear()
            load(pack)
            save(cacheFile)
        }

        private val fileLock = Any()

        /** Writes a temp file and swaps it in, so a crash or a read mid-write never sees half a file. */
        private fun save(cacheFile: File) {
            synchronized(fileLock) {
                runCatching {
                    cacheFile.parentFile?.mkdirs()
                    val snapshot: Map<String, PageTranslation> = results.mapKeys { it.key.toString() }
                    val tmp = File(cacheFile.path + ".tmp")
                    tmp.writeText(Json.encodeToString(snapshot))
                    if (!tmp.renameTo(cacheFile)) {
                        cacheFile.delete()
                        tmp.renameTo(cacheFile)
                    }
                    // Fork: the chapter's page count, needed to share it as a pack from the chapter list
                    LiveTranslationCache.pageCountFile(cacheFile).writeText(pages.size.toString())
                }
            }
        }
    }

    /** Fork: one page's live result, where it sat in the stitched image, and the image kept for refinement. */
    private class Translated(val result: LivePageResult, val stitch: LivePageStitcher.Stitch?, val keptFile: File?)

    /** Translated blocks for a neighbouring slice, already in its coordinates, and that slice's size. */
    private class Spill(val blocks: List<TranslationBlock>, val width: Float, val height: Float)

    /**
     * [target] with a cut balloon's part added. The neighbour's erase-only copy of that text goes away (the
     * spilled block brings the whole cleanup patch), and a piece delivered before is not added twice.
     */
    private fun withSpill(target: PageTranslation, spill: Spill): PageTranslation {
        fun overlaps(a: TranslationBlock, b: TranslationBlock): Boolean {
            val w = minOf(a.x + a.width, b.x + b.width) - maxOf(a.x, b.x)
            val h = minOf(a.y + a.height, b.y + b.height) - maxOf(a.y, b.y)
            if (w <= 0f || h <= 0f) return false
            val smaller = minOf(a.width * a.height, b.width * b.height).coerceAtLeast(1f)
            return w * h >= smaller * 0.5f
        }
        val kept = target.blocks.filterNot { old ->
            spill.blocks.any { new ->
                (old.eraseOnly && overlaps(old, new)) ||
                    (old.text == new.text && kotlin.math.abs(old.x - new.x) < 1f && kotlin.math.abs(old.y - new.y) < 1f) ||
                    // Fork: the same balloon delivered before from an older layout (e.g. a saved, pre-refinement page)
                    (!old.eraseOnly && LiveRefinement.key(old.text) == LiveRefinement.key(new.text) && overlaps(old, new))
            }
        }
        return target.copy(
            blocks = (kept + spill.blocks).toMutableList(),
            imgWidth = target.imgWidth.takeIf { it > 0f } ?: spill.width,
            imgHeight = target.imgHeight.takeIf { it > 0f } ?: spill.height,
        )
    }

    private companion object {
        private const val FIRST_PAGE_HEAD_START_MS = 4_000L
        const val PAGES_DIR = "nox_live_pages"
        const val PC_SERVER_WORKERS = 3
        const val WAIT_FOR_IMAGE_MS = 5_000L
        const val IDLE_RETRY_MS = 500L
        const val PAGES_AHEAD = 10
        const val NEIGHBOUR_WAIT_MS = 4_000L
        const val PAGES_BEHIND = 3
        const val REFINE_KEEP_BEHIND = 5
        const val CONTEXT_PAGES = 3
        const val CONTEXT_LINES = 24
    }
}

/** Fork: pages of a chapter done (translated or without text), failed and in all; [finished] once the work ended. */
data class LiveProgress(val done: Int, val failed: Int, val total: Int, val finished: Boolean = false)
