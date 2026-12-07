package eu.kanade.translation.model

import kotlin.math.max

const val CURRENT_TRANSLATION_GEOMETRY_VERSION = 2

/** Directional coverage; invalid or empty rectangles carry no geometric evidence. */
fun TranslationRegion.overlapFraction(other: TranslationRegion): Float {
    val area = validArea()
    if (area == 0.0 || other.validArea() == 0.0) return 0f
    return (intersectionArea(other) / area).toFloat().coerceIn(0f, 1f)
}

fun TranslationRegion.intersectionOverUnion(other: TranslationRegion): Float {
    val first = validArea()
    val second = other.validArea()
    if (first == 0.0 || second == 0.0) return 0f
    val intersection = intersectionArea(other)
    return (intersection / (first + second - intersection)).toFloat().coerceIn(0f, 1f)
}

private fun TranslationRegion.validArea(): Double =
    if (x.isFinite() && y.isFinite() && width.isFinite() && height.isFinite() && width > 0f && height > 0f) {
        width.toDouble() * height
    } else {
        0.0
    }

private fun TranslationRegion.intersectionArea(other: TranslationRegion): Double =
    (minOf(x.toDouble() + width, other.x.toDouble() + other.width) - maxOf(x, other.x)).coerceAtLeast(0.0) *
        (minOf(y.toDouble() + height, other.y.toDouble() + other.height) - maxOf(y, other.y)).coerceAtLeast(0.0)

/**
 * Conservative fallback used by old translation files and whenever a balloon
 * cannot be detected from the page pixels.
 */
fun TranslationBlock.defaultCleanupRegion(
    pageWidth: Float = Float.MAX_VALUE,
    pageHeight: Float = Float.MAX_VALUE,
): TranslationRegion {
    val horizontalPadding = max(symWidth * 4.0f, width * 0.24f)
    val verticalPadding = max(symHeight * 3.0f, height * 0.24f)
    return sourceRegion().expanded(horizontalPadding, verticalPadding, pageWidth, pageHeight)
}

/**
 * Gives the translated paragraph more of the balloon than the OCR glyph box.
 * The detected region replaces this fallback for newly translated chapters.
 */
fun TranslationBlock.defaultLayoutRegion(
    pageWidth: Float = Float.MAX_VALUE,
    pageHeight: Float = Float.MAX_VALUE,
): TranslationRegion {
    val sourceLen = text.count { !it.isWhitespace() }.coerceAtLeast(1)
    val transLen = translation.count { !it.isWhitespace() }
    val lengthFactor = if (transLen > 0) (transLen.toFloat() / sourceLen).coerceIn(1.0f, 1.6f) else 1.15f
    val horizontalPadding = max(symWidth * 4.4f, width * 0.28f)
    val verticalPadding = max(symHeight * (3.2f * lengthFactor), height * (0.26f * lengthFactor))
    return sourceRegion().expanded(horizontalPadding, verticalPadding, pageWidth, pageHeight)
}

/**
 * Geometry saved by the first Y9 build was too generous. Falling back to the
 * OCR bounds upgrades those existing chapter files without deleting them.
 */
/**
 * Fork: text cut by a webtoon slice line (stitched live translation). Such a block is stored on both slices
 * at its real place and drawn unclamped; each slice's view clips its own half, so the balloon reads as one.
 */
fun TranslationBlock.crossesPageEdge(pageHeight: Float): Boolean {
    if (layoutCustomized || layoutRegion == null) return false
    return (y < 0f || y + height > pageHeight) && y < pageHeight && y + height > 0f
}

fun TranslationBlock.resolvedLayoutRegion(pageWidth: Float, pageHeight: Float): TranslationRegion {
    if (crossesPageEdge(pageHeight)) return layoutRegion!!
    val base = layoutRegion
        ?.takeIf { geometryVersion >= CURRENT_TRANSLATION_GEOMETRY_VERSION }
        ?.clamped(pageWidth, pageHeight)
        ?: defaultLayoutRegion(pageWidth, pageHeight)

    // For rectangular narration boxes or free-form text where Portuguese translation is significantly
    // longer than the English source, expand downward slightly within page bounds to prevent clipping
    // unless the user has explicitly customized the text box geometry or a balloon background exists.
    if (!balloonDetected && backgroundColor == null && !layoutCustomized && translation.isNotBlank()) {
        val sourceLen = text.count { !it.isWhitespace() }.coerceAtLeast(1)
        val transLen = translation.count { !it.isWhitespace() }
        if (transLen > sourceLen * 1.35f) {
            val extraHeight = minOf(base.height * 0.18f, symHeight * 1.4f)
            val upShift = minOf(base.y, extraHeight * 0.45f)
            val newY = (base.y - upShift).coerceAtLeast(0f)
            val newHeight = minOf(pageHeight - newY, base.height + extraHeight)
            return TranslationRegion(base.x, newY, base.width, newHeight)
        }
    }
    return base
}

fun TranslationBlock.sourceRegion(): TranslationRegion = TranslationRegion(
    x = x,
    y = y,
    width = width.coerceAtLeast(1f),
    height = height.coerceAtLeast(1f),
)

/**
 * Applies user size and position adjustments solely to the translated text box
 * ([layoutRegion]) while keeping original OCR bounds ([x], [y]), [cleanupRegion],
 * [sourceCleanupRegions], [dbnetCleanupMask], and [aotPatchRegion] anchored
 * to the original printed text so the cleanup background never inflates.
 */
fun TranslationBlock.applyCustomizationGeometry(
    widthScale: Float,
    heightScale: Float,
    offsetX: Float,
    offsetY: Float,
) {
    if (widthScale == 1.0f && heightScale == 1.0f && offsetX == 0f && offsetY == 0f) return
    val currentLayout = layoutRegion ?: defaultLayoutRegion()
    val newWidth = (currentLayout.width * widthScale).coerceAtLeast(10f)
    val newHeight = (currentLayout.height * heightScale).coerceAtLeast(10f)
    val diffX = (newWidth - currentLayout.width) / 2f
    val diffY = (newHeight - currentLayout.height) / 2f
    val deltaX = currentLayout.width * offsetX
    val deltaY = currentLayout.height * offsetY
    val newX = (currentLayout.x - diffX + deltaX).coerceAtLeast(0f)
    val newY = (currentLayout.y - diffY + deltaY).coerceAtLeast(0f)
    layoutRegion = TranslationRegion(newX, newY, newWidth, newHeight)
    layoutCustomized = true
    geometryVersion = CURRENT_TRANSLATION_GEOMETRY_VERSION
}

fun TranslationRegion.expanded(
    horizontalPadding: Float,
    verticalPadding: Float,
    pageWidth: Float,
    pageHeight: Float,
): TranslationRegion {
    val safePageWidth = pageWidth.takeIf { it.isFinite() && it > 0f } ?: Float.MAX_VALUE
    val safePageHeight = pageHeight.takeIf { it.isFinite() && it > 0f } ?: Float.MAX_VALUE
    val left = (x - horizontalPadding / 2f).coerceAtLeast(0f)
    val top = (y - verticalPadding / 2f).coerceAtLeast(0f)
    val right = (x + width + horizontalPadding / 2f).coerceAtMost(safePageWidth)
    val bottom = (y + height + verticalPadding / 2f).coerceAtMost(safePageHeight)
    return TranslationRegion(
        x = left,
        y = top,
        width = (right - left).coerceAtLeast(1f),
        height = (bottom - top).coerceAtLeast(1f),
    )
}

fun TranslationRegion.clamped(pageWidth: Float, pageHeight: Float): TranslationRegion {
    val safePageWidth = pageWidth.takeIf { it.isFinite() && it >= 1f } ?: 1f
    val safePageHeight = pageHeight.takeIf { it.isFinite() && it >= 1f } ?: 1f
    val safeX = x.takeIf(Float::isFinite) ?: 0f
    val safeY = y.takeIf(Float::isFinite) ?: 0f
    val safeWidth = width.takeIf(Float::isFinite)?.coerceAtLeast(1f) ?: 1f
    val safeHeight = height.takeIf(Float::isFinite)?.coerceAtLeast(1f) ?: 1f

    val left = safeX.coerceIn(0f, safePageWidth - 1f)
    val top = safeY.coerceIn(0f, safePageHeight - 1f)
    val rawRight = (safeX + safeWidth).takeIf(Float::isFinite) ?: safePageWidth
    val rawBottom = (safeY + safeHeight).takeIf(Float::isFinite) ?: safePageHeight
    val right = rawRight.coerceIn(left + 1f, safePageWidth)
    val bottom = rawBottom.coerceIn(top + 1f, safePageHeight)
    return copy(
        x = left,
        y = top,
        width = right - left,
        height = bottom - top,
    )
}

fun TranslationRegion.inset(horizontalInset: Float, verticalInset: Float): TranslationRegion {
    val safeHorizontalInset = horizontalInset
        .coerceAtLeast(0f)
        .coerceAtMost(((width - 1f) / 2f).coerceAtLeast(0f))
    val safeVerticalInset = verticalInset
        .coerceAtLeast(0f)
        .coerceAtMost(((height - 1f) / 2f).coerceAtLeast(0f))
    return TranslationRegion(
        x = x + safeHorizontalInset,
        y = y + safeVerticalInset,
        width = (width - safeHorizontalInset * 2f).coerceAtLeast(1f),
        height = (height - safeVerticalInset * 2f).coerceAtLeast(1f),
    )
}
