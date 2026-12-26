package dev.strata.files.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Test

class VideoPictureTest {
    // A 1280x720 video on a 1080x2400 portrait screen: laid out at 1080x607.5.
    private fun scale(size: PictureSize, videoW: Float = 1280f, videoH: Float = 720f) =
        pictureScale(size, 1080f, 607.5f, 1080f, 2400f, videoW, videoH)

    private fun check(x: Float, y: Float, s: PictureScale) {
        assertEquals(x, s.x, 0.001f)
        assertEquals(y, s.y, 0.001f)
    }

    @Test fun `each size scales the fitted picture`() {
        check(1f, 1f, scale(PictureSize.FIT))
        check(2400f / 607.5f, 2400f / 607.5f, scale(PictureSize.CROP))
        check(1f, 2400f / 607.5f, scale(PictureSize.STRETCH))
        check(1280f / 1080f, 720f / 607.5f, scale(PictureSize.ORIGINAL))
    }

    @Test fun `an unknown video size or layout changes nothing`() {
        check(1f, 1f, scale(PictureSize.ORIGINAL, 0f, 0f))
        check(1f, 1f, pictureScale(PictureSize.CROP, 0f, 0f, 1080f, 2400f, 1280f, 720f))
    }

    @Test fun `the button goes through every size and back`() {
        assertEquals(PictureSize.entries + PictureSize.FIT, generateSequence(PictureSize.FIT) { it.next }.take(5).toList())
    }

    @Test fun `panning stops at the picture's edges`() {
        assertEquals(500f, clampPan(900f, 2000f, 1000f), 0f)
        assertEquals(-500f, clampPan(-900f, 2000f, 1000f), 0f)
        assertEquals(0f, clampPan(200f, 800f, 1000f), 0f)
    }

    @Test fun `the point under the fingers stays put while zooming`() {
        // The picture point at 100 from the middle, zoomed twice: the pan moves back by as much as the point moved out.
        assertEquals(-100f, panAround(0f, 100f, 2f), 0f)
        assertEquals(0f, panAround(-100f, 100f, 0.5f), 0f)
    }
}
