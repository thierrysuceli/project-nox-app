package eu.kanade.translation.presentation

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.roundToInt

class LetteringBlendMathTest {

    private fun grey(v: Int): Int {
        val c = v.coerceIn(0, 255)
        return (0xFF shl 24) or (c shl 16) or (c shl 8) or c
    }

    private fun noisyPaper(w: Int, h: Int, base: Int, sigma: Double, seed: Long = 7L): IntArray {
        val rnd = Random(seed)
        return IntArray(w * h) { grey((base + rnd.nextGaussian() * sigma).roundToInt()) }
    }

    @Test
    fun `grain of a noisy scan is measured close to its real strength`() {
        val std = LetteringBlendMath.estimateGrainStd(noisyPaper(120, 120, 225, 10.0), 120, 120)
        assertNotNull(std)
        assertTrue(abs(std!! - 10f) < 1.5f, "measured $std")
    }

    @Test
    fun `clean digital background has no grain`() {
        val flat = IntArray(100 * 100) { grey(250) }
        val std = LetteringBlendMath.estimateGrainStd(flat, 100, 100)
        assertEquals(0f, std!!, 0.01f)
        assertEquals(0f, LetteringBlendMath.grainAlpha(std))
    }

    @Test
    fun `art lines and balloon borders don't count as grain`() {
        val w = 120
        val h = 120
        val px = noisyPaper(w, h, 230, 6.0)
        // thick black strokes every 20 px, like a balloon border or hatching
        for (y in 0 until h) for (x in 0 until w) if (x % 20 < 3 || y % 30 < 2) px[y * w + x] = grey(10)
        val std = LetteringBlendMath.estimateGrainStd(px, w, h)!!
        assertTrue(abs(std - 6f) < 1.5f, "measured $std")
    }

    @Test
    fun `transparent or tiny crops give no estimate`() {
        assertNull(LetteringBlendMath.estimateGrainStd(IntArray(50 * 50), 50, 50))
        assertNull(LetteringBlendMath.estimateGrainStd(IntArray(4) { grey(200) }, 2, 2))
    }

    @Test
    fun `grain strength is skipped when tiny and capped at ten percent`() {
        assertEquals(0f, LetteringBlendMath.grainAlpha(null))
        assertEquals(0f, LetteringBlendMath.grainAlpha(2f))
        assertEquals(0f, LetteringBlendMath.grainAlpha(Float.NaN))
        val mild = LetteringBlendMath.grainAlpha(6f)
        assertTrue(mild > 0f && mild < LetteringBlendMath.MAX_GRAIN_ALPHA)
        assertEquals(LetteringBlendMath.MAX_GRAIN_ALPHA, LetteringBlendMath.grainAlpha(40f))
    }

    @Test
    fun `grain levels quantize upward and never exceed the cap`() {
        assertEquals(0, LetteringBlendMath.grainLevel(0f))
        assertEquals(1, LetteringBlendMath.grainLevel(0.004f))
        assertEquals(LetteringBlendMath.GRAIN_LEVELS, LetteringBlendMath.grainLevel(0.10f))
        assertEquals(LetteringBlendMath.GRAIN_LEVELS, LetteringBlendMath.grainLevel(5f))
        for (level in 0..LetteringBlendMath.GRAIN_LEVELS) {
            assertTrue(LetteringBlendMath.levelAlpha(level) <= LetteringBlendMath.MAX_GRAIN_ALPHA + 1e-6f)
        }
    }

    @Test
    fun `noise tile is deterministic, bounded and centered`() {
        val a = LetteringBlendMath.grainNoise(64, 42L)
        val b = LetteringBlendMath.grainNoise(64, 42L)
        assertTrue(a.contentEquals(b))
        assertTrue(a.all { it in -1f..1f })
        assertEquals(1f, a.maxOf { abs(it) }, 1e-5f)
        assertTrue(abs(a.average()) < 0.05)
    }

    @Test
    fun `outline matches the original thickness, shrinking with the font`() {
        // 3 px ring around 30 px letters drawn at the same size -> 6 px centered stroke
        assertEquals(6f, LetteringBlendMath.matchedOutlineStrokePx(3f, 30f, 30f, 1f, 10f)!!, 1e-4f)
        // translation drawn at 2/3 of the original size -> 4 px
        assertEquals(4f, LetteringBlendMath.matchedOutlineStrokePx(3f, 20f, 30f, 1f, 10f)!!, 1e-4f)
        // never shrinks below half, never grows when the translation is bigger
        assertEquals(3f, LetteringBlendMath.matchedOutlineStrokePx(3f, 5f, 30f, 1f, 10f)!!, 1e-4f)
        assertEquals(6f, LetteringBlendMath.matchedOutlineStrokePx(3f, 60f, 30f, 1f, 10f)!!, 1e-4f)
    }

    @Test
    fun `outline width is clamped and falls back when unknown`() {
        assertEquals(10f, LetteringBlendMath.matchedOutlineStrokePx(20f, 30f, 30f, 2f, 10f)!!, 1e-4f)
        assertEquals(2f, LetteringBlendMath.matchedOutlineStrokePx(0.2f, 30f, 30f, 2f, 10f)!!, 1e-4f)
        assertNull(LetteringBlendMath.matchedOutlineStrokePx(null, 30f, 30f, 2f, 10f))
        assertNull(LetteringBlendMath.matchedOutlineStrokePx(0f, 30f, 30f, 2f, 10f))
        assertNull(LetteringBlendMath.matchedOutlineStrokePx(Float.NaN, 30f, 30f, 2f, 10f))
        // unknown source size: no rescale
        assertEquals(6f, LetteringBlendMath.matchedOutlineStrokePx(3f, 30f, 0f, 1f, 10f)!!, 1e-4f)
    }
}
