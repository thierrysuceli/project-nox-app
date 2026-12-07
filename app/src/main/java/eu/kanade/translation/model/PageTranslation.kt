package eu.kanade.translation.model

import eu.kanade.translation.detection.DbnetCleanupMask
import kotlinx.serialization.Serializable

@Serializable
data class PageTranslation(
    var blocks: MutableList<TranslationBlock> = mutableListOf(),
    var imgWidth: Float = 0f,
    var imgHeight: Float = 0f,
    /** Fork: text-free pieces of the page from the PC OCR server; turned into block patches, then cleared. */
    var serverPatches: List<ServerPatch> = emptyList(),
) {
    companion object {
        val EMPTY = PageTranslation()
    }
}

@Serializable
data class TranslationBlock(
    var text: String,
    var translation: String = "",
    var width: Float,
    var height: Float,
    var x: Float,
    var y: Float,
    var symHeight: Float,
    var symWidth: Float,
    val angle: Float,
    var cleanupRegion: TranslationRegion? = null,
    var layoutRegion: TranslationRegion? = null,
    var backgroundColor: Int? = null,
    var foregroundColor: Int? = null,
    var balloonDetected: Boolean = false,
    var geometryVersion: Int = 1,
    // Preserve the OCR footprints when several fragments become one paragraph.
    // Empty in older files and in blocks which have never been grouped.
    val sourceRegions: List<TranslationRegion> = emptyList(),
    // Safe erasers measured for those footprints before grouping/reanalysis.
    val sourceCleanupRegions: List<TranslationRegion> = emptyList(),
    val dbnetCleanupMask: DbnetCleanupMask? = null,
    var aotPatchBase64: String? = null,
    var aotPatchRegion: TranslationRegion? = null,
    var layoutCustomized: Boolean = false,
    var regionType: String = REGION_TYPE_DIALOGUE,
    var contourLeftFractions: List<Float> = emptyList(),
    var contourRightFractions: List<Float> = emptyList(),
    var overflowRequiresInspector: Boolean = false,
    /** Fork: outline color of the original lettering (drawn around the translation); null = automatic. */
    var outlineColor: Int? = null,
    /** Fork: text owned by the neighbouring page (stitched webtoon slices): erase it here, draw nothing. */
    var eraseOnly: Boolean = false,
    /** Fork: keep the original artwork (stylized SFX/logo) and show the translation as a small caption. */
    var captionOnly: Boolean = false,
    /**
     * Fork: page-median source letter height shared by same-sized balloons (see TranslationPageFontNormalizer).
     * Read only by the renderer's font ceiling; null = use this block's own [symHeight].
     */
    var pageFontSymHeight: Float? = null,
    /** Fork: PC server hints: balloon index on the page, panel index and global reading order of the first line. */
    var serverBalloon: Int? = null,
    var serverPanel: Int? = null,
    var readingOrder: Int? = null,
    /** Fork: lettering style from the PC server ("grito", "manuscrita", "narracao", "sfx", "normal"); null = unknown. */
    var fontStyle: String? = null,
    /** Fork: top/bottom ink colors (ARGB) of gradient lettering; drawn as a vertical gradient when both are set. */
    var gradientTopColor: Int? = null,
    var gradientBottomColor: Int? = null,
    /** Fork: visible outline thickness of the original lettering, in page pixels ("contorno_px"); null = unknown. */
    var outlineWidthPx: Float? = null,
) {
    companion object {
        const val REGION_TYPE_DIALOGUE = "DIALOGUE"
        const val REGION_TYPE_CAPTION = "CAPTION"
        const val REGION_TYPE_SFX = "SFX"
        const val REGION_TYPE_SHOUT = "SHOUT"
        const val REGION_TYPE_THOUGHT = "THOUGHT"
        const val REGION_TYPE_LABEL = "LABEL"
    }
}

/** A piece of the page, in page pixels, with the original text already erased (PNG, base64). */
@Serializable
data class ServerPatch(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val png: String,
)

/**
 * A page-space rectangle stored alongside OCR data.
 *
 * [TranslationBlock.cleanupRegion] is intentionally separate from
 * [TranslationBlock.layoutRegion]: erasing should remain close to the original
 * glyphs, while translated text can use the larger free area of the balloon.
 */
/** Fork: the same block moved down by [dy] page pixels (up when negative), e.g. into a neighbour slice. */
fun TranslationBlock.movedBy(dy: Float): TranslationBlock {
    fun TranslationRegion.moved() = copy(y = y + dy)
    return copy(
        y = y + dy,
        cleanupRegion = cleanupRegion?.moved(),
        layoutRegion = layoutRegion?.moved(),
        sourceRegions = sourceRegions.map { it.moved() },
        sourceCleanupRegions = sourceCleanupRegions.map { it.moved() },
        dbnetCleanupMask = null,
        aotPatchRegion = aotPatchRegion?.moved(),
    )
}

@Serializable
data class TranslationRegion(
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
)
