package dev.strata.files.media

import org.junit.Assert.assertEquals
import org.junit.Test

class CropMathTest {
    private fun assertRect(expected: NRect, actual: NRect) {
        listOf(expected.left to actual.left, expected.top to actual.top, expected.right to actual.right, expected.bottom to actual.bottom)
            .forEach { (e, a) -> assertEquals("$expected vs $actual", e, a, 1e-5f) }
    }

    @Test
    fun mapsCropBackThroughTurnsAndMirror() {
        assertRect(NRect.FULL, CropMath.toSource(NRect.FULL, 90, flip = true))
        // A 2:1 image turned clockwise: its left half becomes the top half.
        assertRect(NRect(0f, 0f, 0.5f, 1f), CropMath.toSource(NRect(0f, 0f, 1f, 0.5f), 90, flip = false))
        // Turned 180: top-left quarter shown is the stored bottom-right quarter.
        assertRect(NRect(0.5f, 0.5f, 1f, 1f), CropMath.toSource(NRect(0f, 0f, 0.5f, 0.5f), 180, flip = false))
        // Mirrored only: left strip shown is the stored right strip.
        assertRect(NRect(0.8f, 0f, 1f, 1f), CropMath.toSource(NRect(0f, 0f, 0.2f, 1f), 0, flip = true))
        // Four quarter turns are none; -90 is 270.
        val r = NRect(0.1f, 0.2f, 0.4f, 0.9f)
        assertRect(r, CropMath.toSource(r, 360, flip = false))
        assertRect(CropMath.toSource(r, 270, false), CropMath.toSource(r, -90, false))
        // Turn 270 sends a stored point (sx, sy) to (sy, 1 - sx): the shown top strip is the stored right strip.
        assertRect(NRect(0.75f, 0f, 1f, 1f), CropMath.toSource(NRect(0f, 0f, 1f, 0.25f), 270, flip = false))
    }

    @Test
    fun fitsRatiosAndSamples() {
        assertRect(NRect(0.25f, 0f, 0.75f, 1f), CropMath.fit(1f, 200, 100))
        assertRect(NRect(0f, 0.125f, 1f, 0.875f), CropMath.fit(4f / 3f, 100, 100))
        assertEquals(100 to 200, CropMath.turned(200, 100, 90))
        assertEquals(1, CropMath.sampleSize(4000, 3000, 16_000_000))
        assertEquals(2, CropMath.sampleSize(8000, 6000, 16_000_000))
        assertEquals(4, CropMath.sampleSize(16000, 12000, 16_000_000))
    }
}
