package eu.kanade.translation.live

import android.app.Application
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.ConcurrentHashMap

/**
 * Fork: translates every page of an online chapter from the chapter list, with no reader open (like a
 * download, with a page counter on the chapter's button). The result is the same live translation the reader
 * makes and shows; opening the chapter in the reader meanwhile hands the rest of the work to the reader.
 * Runs while the app is alive; a chapter left half done keeps the pages already translated.
 */
object WholeChapterTranslations {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = ConcurrentHashMap<Long, Job>()

    private val _progress = MutableStateFlow<Map<Long, LiveProgress>>(emptyMap())

    /** Chapter id -> how far its translation is, for chapters being translated from the list. */
    val progress: StateFlow<Map<Long, LiveProgress>> = _progress.asStateFlow()

    fun start(manga: Manga, chapter: Chapter) {
        if (running.containsKey(chapter.id)) return
        _progress.update { it + (chapter.id to LiveProgress(0, 0, 0)) }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val readerChapter = ReaderChapter(chapter)
            val work = CoroutineScope(coroutineContext + SupervisorJob(coroutineContext[Job]))
            try {
                val source = Injekt.get<SourceManager>().get(manga.source) as? HttpSource
                    ?: error("Fonte não é online")
                val loader = HttpPageLoader(readerChapter, source, canLoadAhead = { true })
                readerChapter.pageLoader = loader
                readerChapter.ref()
                // the loader starts fetching every page image as soon as it knows them
                val pages = loader.getPages()
                readerChapter.requestedPage = 0
                readerChapter.state = ReaderChapter.State.Loaded(pages)
                val translator = LiveReaderTranslator(
                    context = Injekt.get<Application>(),
                    scope = work,
                    onPageTranslated = {},
                    background = true,
                )
                val watcher = work.launch {
                    translator.progress.collect { p -> if (p != null) _progress.update { it + (chapter.id to p) } }
                }
                translator.attach(readerChapter, manga, forced = true, whole = true)
                translator.progress.first { it?.finished == true }
                watcher.cancel()
                translator.stop()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "Whole chapter translation failed: ${chapter.name}" }
            } finally {
                work.cancel()
                readerChapter.unref()
                running.remove(chapter.id)
                _progress.update { it - chapter.id }
            }
        }
        running[chapter.id] = job
        job.start()
    }

    fun stop(chapterId: Long) {
        running.remove(chapterId)?.cancel()
        _progress.update { it - chapterId }
    }

    /** The reader opened [chapterId]: stop here (it carries on there). True when it was being translated. */
    fun takeOver(chapterId: Long): Boolean {
        val job = running.remove(chapterId) ?: return false
        job.cancel()
        _progress.update { it - chapterId }
        return true
    }
}
