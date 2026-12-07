package eu.kanade.translation.model

import kotlin.math.abs

/**
 * Fork: neighbouring speech balloons lettered at the same size used to get visibly different translated
 * sizes, because each picked its own font ceiling from its OCR letter height. Per page, balloon dialogue
 * blocks whose source letter height is close to the page median (0.85x..1.18x) share that median as the
 * starting size; outliers (a whisper, a shout lettered bigger) keep their own.
 *
 * Only [TranslationBlock.pageFontSymHeight] is written, which only the renderer's font ceiling reads:
 * [TranslationBlock.symHeight] (cleanup masks, inpainting, geometry padding, grouping and
 * [TranslationRecoveryPolicy]) stays untouched. The renderer still shrinks text that does not fit.
 */
internal object TranslationPageFontNormalizer {
    const val LOWER_RATIO = 0.85f
    const val UPPER_RATIO = 1.18f
    private const val MIN_BLOCKS = 2

    fun normalize(blocks: List<TranslationBlock>) {
        val eligible = blocks.filter(::isEligible)
        val heights = eligible.map { it to it.withReliableSourceMetrics().symHeight }
            .filter { (_, height) -> height.isFinite() && height > 0f }
        // Recomputed from scratch each time (e.g. a chapter resumed from a checkpoint).
        blocks.forEach { it.pageFontSymHeight = null }
        if (heights.size < MIN_BLOCKS) return

        val median = median(heights.map { it.second })
        if (!median.isFinite() || median <= 0f) return
        for ((block, height) in heights) {
            val ratio = height / median
            if (ratio in LOWER_RATIO..UPPER_RATIO) block.pageFontSymHeight = median
        }
    }

    internal fun isEligible(block: TranslationBlock): Boolean {
        if (!block.balloonDetected || block.captionOnly || block.eraseOnly) return false
        if (block.translation.isBlank()) return false
        if (block.regionType == TranslationBlock.REGION_TYPE_SFX || block.regionType == TranslationBlock.REGION_TYPE_SHOUT) {
            return false
        }
        if (!block.angle.isFinite() || abs(block.angle) > 12f) return false
        return !TranslationRecoveryPolicy.isSidewaysLine(block)
    }

    internal fun median(values: List<Float>): Float {
        if (values.isEmpty()) return Float.NaN
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[middle] else (sorted[middle - 1] + sorted[middle]) / 2f
    }
}

/** Letter height the renderer sizes the translated text from (page-normalized when available). */
internal fun TranslationBlock.fontSourceSymHeight(): Float =
    pageFontSymHeight?.takeIf { it.isFinite() && it > 0f } ?: withReliableSourceMetrics().symHeight
