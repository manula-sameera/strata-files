package dev.strata.files.ui.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerDragTest {
    private fun kind(downX: Float, dx: Float, dy: Float) = dragKind(downX, dx, dy, width = 1000, slop = 10)

    @Test fun `vertical drags pick brightness on the left and volume on the right`() {
        assertEquals(DragKind.Brightness, kind(100f, 5f, -60f))
        assertEquals(DragKind.Brightness, kind(499f, 0f, 60f))
        assertEquals(DragKind.Volume, kind(500f, 0f, 60f))
        assertEquals(DragKind.Volume, kind(900f, -5f, -60f))
    }

    @Test fun `sideways drags seek from either half`() {
        assertEquals(DragKind.Seek, kind(100f, 60f, 5f))
        assertEquals(DragKind.Seek, kind(900f, -60f, 5f))
    }

    @Test fun `taps and diagonal drags change nothing`() {
        assertNull(kind(100f, 3f, 4f))
        assertNull(kind(100f, 0f, 20f))
        assertNull(kind(100f, 60f, 50f))
    }

    @Test fun `dragging up raises the level and it stops at the ends`() {
        assertEquals(0.75f, dragLevel(0.5f, -100f, 400f), 0.001f)
        assertEquals(0.25f, dragLevel(0.5f, 100f, 400f), 0.001f)
        assertEquals(1f, dragLevel(0.9f, -400f, 400f), 0f)
        assertEquals(0f, dragLevel(0.1f, 400f, 400f), 0f)
    }

    @Test fun `turning back at the top responds at once`() {
        val top = dragLevel(0.9f, -4000f, 400f)
        assertEquals(0.9f, dragLevel(top, 40f, 400f), 0.001f)
    }
}
