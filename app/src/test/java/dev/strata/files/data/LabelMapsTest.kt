package dev.strata.files.data

import dev.strata.files.vfs.VfsPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LabelMapsTest {
    private fun p(s: String) = VfsPath.local(s)

    @Test fun marksHoldFavouriteAndColours() {
        val m = LabelMark(0).withFavourite(true).with(LabelColor.RED, true).with(LabelColor.BLUE, true)
        assertTrue(m.favourite)
        assertEquals(listOf(LabelColor.RED, LabelColor.BLUE), m.colors)
        val off = m.with(LabelColor.RED, false).withFavourite(false)
        assertFalse(off.favourite)
        assertEquals(listOf(LabelColor.BLUE), off.colors)
        assertTrue(off.with(LabelColor.BLUE, false).isEmpty)
    }

    @Test fun movesCarryChildrenButNotLookAlikes() {
        val marks = mapOf(
            "file:///a/Photos" to 2,
            "file:///a/Photos/x.jpg" to 4,
            "file:///a/Photos2/y.jpg" to 8,
            "smb://nas/share/z" to 1,
        )
        val moved = LabelMaps.moved(marks, p("/a/Photos"), p("/b/Pictures"))
        assertEquals(
            mapOf("file:///b/Pictures" to 2, "file:///b/Pictures/x.jpg" to 4, "file:///a/Photos2/y.jpg" to 8, "smb://nas/share/z" to 1),
            moved,
        )
        assertTrue(LabelMaps.moved(marks, p("/nothing"), p("/else")) === marks)
    }

    @Test fun simultaneousMovesSwap() {
        val marks = mapOf("file:///d/a" to 2, "file:///d/b" to 4, "file:///d/b/c" to 8, "file:///d/z" to 16)
        assertEquals(
            mapOf("file:///d/b" to 2, "file:///d/a" to 4, "file:///d/a/c" to 8, "file:///d/z" to 16),
            LabelMaps.movedAll(marks, listOf(p("/d/a") to p("/d/b"), p("/d/b") to p("/d/a"))),
        )
    }

    @Test fun removeDropsTrees() {
        val marks = mapOf("file:///a/d" to 2, "file:///a/d/e" to 2, "file:///a/de" to 2)
        assertEquals(mapOf("file:///a/de" to 2), LabelMaps.removed(marks, listOf(p("/a/d"))))
    }

    @Test fun encodeDecodeRoundTripAndSkipJunk() {
        val marks = linkedMapOf("file:///a/tab\u0001name" to 3, "sftp://loc1/home/x y" to 16)
        assertEquals(marks, LabelMaps.decode(LabelMaps.encode(marks)))
        assertEquals(emptyMap<String, Int>(), LabelMaps.decode("garbage\n0\tfile:///x\n5\tnot a path\n\n"))
    }
}
