package eu.kanade.translation.presentation

import eu.kanade.translation.model.TranslationBlock

/**
 * Fork: gradient lettering ("cor_topo"/"cor_base" from the PC server). The two ink colors (ARGB) when both
 * are known and clearly different; null = draw the translation in one flat color.
 */
internal fun gradientInk(block: TranslationBlock): Pair<Int, Int>? {
    val top = block.gradientTopColor ?: return null
    val bottom = block.gradientBottomColor ?: return null
    val dr = ((top shr 16) and 0xFF) - ((bottom shr 16) and 0xFF)
    val dg = ((top shr 8) and 0xFF) - ((bottom shr 8) and 0xFF)
    val db = (top and 0xFF) - (bottom and 0xFF)
    return if (dr * dr + dg * dg + db * db >= MIN_GRADIENT_DISTANCE_SQUARED) top to bottom else null
}

/** About 60 RGB steps apart: below that a gradient is scan noise, not a lettering effect. */
private const val MIN_GRADIENT_DISTANCE_SQUARED = 60 * 60
