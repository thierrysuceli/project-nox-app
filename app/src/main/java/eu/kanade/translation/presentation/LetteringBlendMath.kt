package eu.kanade.translation.presentation

import java.util.Random
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sqrt

/**
 * Fork: pure math of the experimental "blend lettering into the art" option (no Android types, unit-tested).
 * Grain = luminance noise of the text-free background under the block; outline = width measured by the server.
 */
internal object LetteringBlendMath {

    /** Below this (grey levels) the page is clean digital art: no grain, the text stays crisp. */
    const val MIN_GRAIN_STD = 3f

    /** Grain overlay never moves the ink's luminance by more than this fraction. */
    const val MAX_GRAIN_ALPHA = 0.10f

    /** Grain strengths are quantized to this many textures (1..GRAIN_LEVELS, 0 = none). */
    const val GRAIN_LEVELS = 10

    /** 3x3 windows spanning more than this are art lines/borders/halftone dots, not grain. */
    private const val EDGE_RANGE = 100

    /** Saturated ink clips the noise; those pixels don't count. */
    private const val MIN_LUMA = 40

    private const val MIN_SAMPLES = 64

    /**
     * Fork: scan grain of a text-free crop ([argb] row-major, [width] x [height]) in grey levels (0..255):
     * RMS of each pixel's distance to its 3x3 mean, over flat windows only, corrected for the mean's own
     * share of the noise. Null when there are too few flat pixels to tell.
     */
    fun estimateGrainStd(argb: IntArray, width: Int, height: Int): Float? {
        if (width < 3 || height < 3 || argb.size < width * height) return null
        val luma = IntArray(width * height) { i ->
            val c = argb[i]
            if ((c ushr 24) < 128) {
                -1
            } else {
                (299 * ((c shr 16) and 0xFF) + 587 * ((c shr 8) and 0xFF) + 114 * (c and 0xFF)) / 1000
            }
        }
        var sumSq = 0.0
        var count = 0
        for (y in 1 until height - 1) {
            for (x in 1 until width - 1) {
                val center = luma[y * width + x]
                if (center < MIN_LUMA) continue
                var sum = 0
                var lo = 255
                var hi = 0
                var valid = true
                for (dy in -1..1) {
                    val row = (y + dy) * width
                    for (dx in -1..1) {
                        val v = luma[row + x + dx]
                        if (v < 0) {
                            valid = false
                            break
                        }
                        sum += v
                        if (v < lo) lo = v
                        if (v > hi) hi = v
                    }
                    if (!valid) break
                }
                if (!valid || hi - lo > EDGE_RANGE) continue
                val r = center - sum / 9.0
                sumSq += r * r
                count++
            }
        }
        if (count < MIN_SAMPLES) return null
        // var(x - mean9) = 8/9 var(x) for independent noise
        return sqrt(sumSq / count * 9.0 / 8.0).toFloat()
    }

    /** Overlay strength for a measured grain: 0 (none) when unknown or clean, capped at [MAX_GRAIN_ALPHA]. */
    fun grainAlpha(grainStd: Float?): Float {
        if (grainStd == null || !grainStd.isFinite() || grainStd < MIN_GRAIN_STD) return 0f
        return (grainStd / 255f * 2.5f).coerceAtMost(MAX_GRAIN_ALPHA)
    }

    /** [grainAlpha] quantized to a texture level, 0 = no grain. */
    fun grainLevel(alpha: Float): Int {
        if (!alpha.isFinite() || alpha <= 0f) return 0
        return ceil(alpha / MAX_GRAIN_ALPHA * GRAIN_LEVELS - 1e-4f).toInt().coerceIn(1, GRAIN_LEVELS)
    }

    /** Overlay alpha of a texture level. */
    fun levelAlpha(level: Int): Float = MAX_GRAIN_ALPHA * level.coerceIn(0, GRAIN_LEVELS) / GRAIN_LEVELS

    /**
     * Fork: tileable noise ([size] x [size], values in -1..1, deterministic for a [seed]): gaussian texels
     * lightly softened (wrap-around 3x3) like a scan's grain, so it doesn't look like digital static.
     */
    fun grainNoise(size: Int, seed: Long): FloatArray {
        val rnd = Random(seed)
        val raw = FloatArray(size * size) { (rnd.nextGaussian().toFloat() / 2.5f).coerceIn(-1f, 1f) }
        val out = FloatArray(size * size)
        var maxAbs = 0f
        for (y in 0 until size) {
            for (x in 0 until size) {
                var acc = 0f
                for (dy in -1..1) {
                    val yy = (y + dy + size) % size
                    val wy = if (dy == 0) 2f else 1f
                    for (dx in -1..1) {
                        val xx = (x + dx + size) % size
                        val wx = if (dx == 0) 2f else 1f
                        acc += raw[yy * size + xx] * wx * wy
                    }
                }
                val v = 0.5f * raw[y * size + x] + 0.5f * acc / 16f
                out[y * size + x] = v
                if (abs(v) > maxAbs) maxAbs = abs(v)
            }
        }
        if (maxAbs > 0f) for (i in out.indices) out[i] /= maxAbs
        return out
    }

    /**
     * Fork: stroke width (rendered px) matching the original outline. [contornoPx] is the visible outline
     * thickness in page pixels; the text is drawn in page-pixel units (the page scale is applied by the
     * block's layer), so only the font shrink ([fontPx] vs the original [sourceFontPx]) rescales it. A
     * centered stroke shows half its width outside the glyph, hence x2. Null = keep the default width.
     */
    fun matchedOutlineStrokePx(
        contornoPx: Float?,
        fontPx: Float,
        sourceFontPx: Float,
        minPx: Float,
        maxPx: Float,
    ): Float? {
        if (contornoPx == null || !contornoPx.isFinite() || contornoPx <= 0f) return null
        if (!fontPx.isFinite() || fontPx <= 0f) return null
        val ratio = if (sourceFontPx.isFinite() && sourceFontPx > 0f) (fontPx / sourceFontPx).coerceIn(0.5f, 1f) else 1f
        return (2f * contornoPx * ratio).coerceIn(minPx, maxOf(minPx, maxPx))
    }
}
