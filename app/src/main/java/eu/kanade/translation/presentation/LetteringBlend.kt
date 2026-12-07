package eu.kanade.translation.presentation

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.PorterDuff
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asAndroidBitmap
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.roundToInt

/** Fork: the experimental "blend lettering into the art" setting (off by default). */
internal fun blendLetteringEnabled(): Boolean =
    runCatching { Injekt.get<TranslationPreferences>().blendLetteringIntoArt().get() }.getOrDefault(false)

/** Patch -> measured grain (grey levels; 0 = clean/unknown). Small values, keyed by the patch string. */
private val patchGrainCache: MutableMap<String, Float> = java.util.Collections.synchronizedMap(
    object : LinkedHashMap<String, Float>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Float>?): Boolean = size > 160
    },
)

/** Fork: grain already measured for this patch, or null when it still has to be measured. */
internal fun cachedPatchGrainStd(patchBase64: String): Float? = patchGrainCache[patchBase64]

/** Fork: decodes (cached) and measures a block's text-free patch once. Call off the UI thread. */
internal fun measurePatchGrain(patchBase64: String): Float {
    patchGrainCache[patchBase64]?.let { return it }
    val std = runCatching {
        decodeCachedAotPatch(patchBase64)?.asAndroidBitmap()?.let(::grainOf)
    }.getOrNull() ?: 0f
    patchGrainCache[patchBase64] = std
    return std
}

/** Centered crop of at most 256x256: enough samples, bounded cost. */
private fun grainOf(bitmap: Bitmap): Float? {
    if (bitmap.config == Bitmap.Config.HARDWARE) return null
    val w = minOf(bitmap.width, 256)
    val h = minOf(bitmap.height, 256)
    if (w < 3 || h < 3) return null
    val pixels = IntArray(w * h)
    bitmap.getPixels(pixels, 0, w, (bitmap.width - w) / 2, (bitmap.height - h) / 2, w, h)
    return LetteringBlendMath.estimateGrainStd(pixels, w, h)
}

private const val GRAIN_TILE = 128
private val grainNoise by lazy { LetteringBlendMath.grainNoise(GRAIN_TILE, 0x6E6F78L) }
private val grainTextures = arrayOfNulls<Bitmap>(LetteringBlendMath.GRAIN_LEVELS + 1)

/** White (lighter) and black (darker) specks, alpha = level strength x noise; one shared tile per level. */
private fun grainTexture(level: Int): Bitmap = synchronized(grainTextures) {
    grainTextures[level] ?: run {
        val strength = LetteringBlendMath.levelAlpha(level) * 255f
        val colors = IntArray(GRAIN_TILE * GRAIN_TILE) { i ->
            val v = grainNoise[i]
            val alpha = (kotlin.math.abs(v) * strength).roundToInt().coerceIn(0, 255)
            (alpha shl 24) or (if (v > 0f) 0xFFFFFF else 0x000000)
        }
        Bitmap.createBitmap(colors, GRAIN_TILE, GRAIN_TILE, Bitmap.Config.ARGB_8888).also { grainTextures[level] = it }
    }
}

/**
 * Fork: ink (flat or top->bottom gradient) with the grain tile laid over it (SRC_ATOP keeps the ink's
 * coverage), so no offscreen layer is needed and glyphs stay vector-sharp. Texels are page pixels.
 */
private class GrainInkBrush(private val top: Int, private val bottom: Int, private val level: Int) : ShaderBrush() {
    override fun createShader(size: Size): Shader {
        val height = size.height.takeIf { it.isFinite() && it > 0f } ?: 1f
        val ink = LinearGradient(0f, 0f, 0f, height, top, bottom, android.graphics.Shader.TileMode.CLAMP)
        val noise = BitmapShader(
            grainTexture(level),
            android.graphics.Shader.TileMode.REPEAT,
            android.graphics.Shader.TileMode.REPEAT,
        )
        return ComposeShader(ink, noise, PorterDuff.Mode.SRC_ATOP)
    }

    override fun equals(other: Any?): Boolean =
        other is GrainInkBrush && other.top == top && other.bottom == bottom && other.level == level

    override fun hashCode(): Int = (top * 31 + bottom) * 31 + level
}

/** Fork: grainy ink brush for a measured grain, or null when the background is clean (keep the plain ink). */
internal fun grainInkBrush(top: Int, bottom: Int, grainStd: Float?): Brush? {
    val level = LetteringBlendMath.grainLevel(LetteringBlendMath.grainAlpha(grainStd))
    return if (level == 0) null else GrainInkBrush(top, bottom, level)
}
