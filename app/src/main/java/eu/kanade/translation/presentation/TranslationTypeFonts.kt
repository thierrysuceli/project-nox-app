package eu.kanade.translation.presentation

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.toFontFamily
import eu.kanade.tachiyomi.R
import eu.kanade.translation.model.TranslationBlock

/**
 * Fork: one bundled font per kind of lettering, closer to how scanlations letter a page: shouts in a heavy
 * comic font, narration/system boxes in a clean one, sound effects in a playful one. Dialogue keeps the
 * font chosen in the settings.
 */
internal object TranslationTypeFonts {
    private val shout by lazy { Font(resId = R.font.manga_master_bb, weight = FontWeight.Bold).toFontFamily() }
    private val box by lazy { Font(resId = R.font.balsamiq_sans, weight = FontWeight.Bold).toFontFamily() }
    private val effect by lazy { Font(resId = R.font.comic_spice, weight = FontWeight.Bold).toFontFamily() }

    /** Fork: Balsamiq Sans is drawn to look hand-sketched; the regular weight reads as handwriting. */
    private val handwritten by lazy { Font(resId = R.font.balsamiq_sans, weight = FontWeight.Normal).toFontFamily() }

    /** [fontStyle] = the PC server's "fonte_estilo" (only "manuscrita" needs a font of its own here). */
    fun familyFor(regionType: String, dialogue: FontFamily, fontStyle: String? = null): FontFamily = when {
        fontStyle == "manuscrita" -> handwritten
        fontStyle == "grito" -> shout
        fontStyle == "narracao" -> box
        regionType == TranslationBlock.REGION_TYPE_SHOUT -> shout
        regionType == TranslationBlock.REGION_TYPE_CAPTION -> box
        regionType == TranslationBlock.REGION_TYPE_SFX -> effect
        else -> dialogue
    }
}
