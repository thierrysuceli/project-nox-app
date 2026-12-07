package eu.kanade.translation.presentation

import eu.kanade.translation.model.TranslationBlock
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class GradientInkTest {

    private fun block(top: Int?, bottom: Int?) = TranslationBlock(
        text = "HI", width = 10f, height = 10f, x = 0f, y = 0f, symHeight = 10f, symWidth = 5f, angle = 0f,
        gradientTopColor = top, gradientBottomColor = bottom,
    )

    @Test
    fun `clearly different colors make a gradient`() {
        assertEquals(0xFFFFCC00.toInt() to 0xFFCC2200.toInt(), gradientInk(block(0xFFFFCC00.toInt(), 0xFFCC2200.toInt())))
    }

    @Test
    fun `missing or near-identical colors stay flat`() {
        assertNull(gradientInk(block(null, 0xFF000000.toInt())))
        assertNull(gradientInk(block(0xFF101010.toInt(), 0xFF181818.toInt())))
    }
}
