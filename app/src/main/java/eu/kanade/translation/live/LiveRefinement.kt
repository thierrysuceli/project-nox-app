package eu.kanade.translation.live

import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import kotlin.math.abs

/** Fork: one live page's outcome, plus what a later refinement of its layout needs. */
data class LivePageResult(
    val page: PageTranslation?,
    /** Set when the PC server will finish a better layout for this page (poll it with this id). */
    val refineId: String? = null,
    /** Raw OCR text -> vision-model correction, re-applied to the refined lines. */
    val textCorrections: Map<String, String> = emptyMap(),
    /** [LiveRefinement.key] of every text sent to the translator -> its translation, reused by the refinement. */
    val translations: Map<String, String> = emptyMap(),
)

/**
 * Fork: "arrives with a small error, then fixes itself". The page is shown with the server's quick layout;
 * the better layout that arrives seconds later replaces it silently, only when it really changes something.
 */
object LiveRefinement {

    /** Poll times after the page was shown (2, 4, 8 and 15 s). */
    val POLL_DELAYS_MS = longArrayOf(2_000L, 2_000L, 4_000L, 7_000L)

    /** Pages refined at the same time; the others wait their turn. */
    const val MAX_CONCURRENT = 2

    /** Boxes moving less than this (page px) don't count as a change. */
    const val MOVE_TOLERANCE_PX = 4f

    /** Reuse key of a source text: case, spacing and line breaks don't matter. */
    fun key(text: String): String = text.trim().replace(WHITESPACE, " ").lowercase()

    /**
     * True when [new] differs from [old] in a way the reader would see: blocks added or removed, text or
     * translation changed, a box (text, layout or cleanup area) moved more than [tolerance] px, or another style.
     */
    fun meaningfullyChanged(old: PageTranslation?, new: PageTranslation?, tolerance: Float = MOVE_TOLERANCE_PX): Boolean {
        val a = old?.blocks.orEmpty().sortedWith(order)
        val b = new?.blocks.orEmpty().sortedWith(order)
        if (a.size != b.size) return true
        for (i in a.indices) {
            val x = a[i]
            val y = b[i]
            if (key(x.text) != key(y.text) || x.translation.trim() != y.translation.trim()) return true
            if (x.eraseOnly != y.eraseOnly || x.captionOnly != y.captionOnly || x.balloonDetected != y.balloonDetected) return true
            if (x.regionType != y.regionType || x.fontStyle != y.fontStyle) return true
            if (x.gradientTopColor != y.gradientTopColor || x.gradientBottomColor != y.gradientBottomColor) return true
            if (moved(TranslationRegion(x.x, x.y, x.width, x.height), TranslationRegion(y.x, y.y, y.width, y.height), tolerance)) return true
            if (moved(x.layoutRegion, y.layoutRegion, tolerance) || moved(x.cleanupRegion, y.cleanupRegion, tolerance)) return true
        }
        return false
    }

    private fun moved(a: TranslationRegion?, b: TranslationRegion?, tolerance: Float): Boolean {
        if (a == null || b == null) return (a == null) != (b == null)
        return abs(a.x - b.x) > tolerance || abs(a.y - b.y) > tolerance ||
            abs(a.x + a.width - b.x - b.width) > tolerance || abs(a.y + a.height - b.y - b.height) > tolerance
    }

    private val order = compareBy<TranslationBlock>({ it.y }, { it.x }, { it.text })
    private val WHITESPACE = Regex("\\s+")
}
