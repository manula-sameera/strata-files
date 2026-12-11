package dev.strata.files.ui.main

import dev.strata.files.vfs.VfsPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TabsTest {
    private val home = VfsPath.local("/home")
    private val other = VfsPath.local("/other")

    @Test fun initialTabsAreHomeAndFolder() {
        val tabs = initialTabs(home)
        assertEquals(listOf(0L, 1L), tabs.map { it.id })
        assertEquals(listOf(TabKind.HOME, TabKind.FOLDER), tabs.map { it.kind })
        assertTrue(tabs.all { it.dir == home })
        assertFalse(tabs[0].loading)
        assertTrue(tabs[1].loading)
    }

    @Test fun singleInstanceKindsFocusExisting() {
        for (kind in listOf(TabKind.HOME, TabKind.RECENT, TabKind.NETWORK, TabKind.TOOLS)) {
            val (once, id1) = initialTabs(home).focusOrAdd(kind, 5, home)
            val (twice, id2) = once.focusOrAdd(kind, 6, home)
            assertEquals(once, twice)
            assertEquals(id1, id2)
            assertEquals(1, twice.count { it.kind == kind })
        }
    }

    @Test fun newSingleInstanceTabIsAddedAndActive() {
        val (tabs, id) = initialTabs(home).focusOrAdd(TabKind.TOOLS, 5, home)
        assertEquals(5L, id)
        assertEquals(TabKind.TOOLS, tabs.last().kind)
    }

    @Test fun analyzerReplacesDir() {
        val (a, _) = initialTabs(home).focusOrAdd(TabKind.ANALYZER, 5, home)
        val (b, id) = a.focusOrAdd(TabKind.ANALYZER, 6, other)
        assertEquals(5L, id)
        assertEquals(1, b.count { it.kind == TabKind.ANALYZER })
        assertEquals(other, b.first { it.kind == TabKind.ANALYZER }.dir)
    }

    @Test fun folderAlwaysAppends() {
        val (tabs, id) = initialTabs(home).focusOrAdd(TabKind.FOLDER, 7, other)
        assertEquals(7L, id)
        assertEquals(3, tabs.size)
        assertEquals(other, tabs.last().dir)
    }

    @Test fun closingLastTabIsNull() {
        assertNull(listOf(Tab(0, TabKind.HOME, home)).closing(0, 0))
    }

    @Test fun closingMiddleActivatesLeftNeighbour() {
        val tabs = listOf(Tab(0, TabKind.HOME, home), Tab(1, TabKind.FOLDER, home), Tab(2, TabKind.FOLDER, home))
        val (rest, active) = tabs.closing(1, 1)!!
        assertEquals(listOf(0L, 2L), rest.map { it.id })
        assertEquals(0L, active)
    }

    @Test fun closingFirstActivatesNewFirst() {
        val tabs = listOf(Tab(0, TabKind.HOME, home), Tab(1, TabKind.FOLDER, home))
        val (rest, active) = tabs.closing(0, 0)!!
        assertEquals(listOf(1L), rest.map { it.id })
        assertEquals(1L, active)
    }

    @Test fun closingInactiveKeepsActive() {
        val tabs = listOf(Tab(0, TabKind.HOME, home), Tab(1, TabKind.FOLDER, home), Tab(2, TabKind.FOLDER, home))
        assertEquals(2L, tabs.closing(0, 2)!!.second)
    }

    @Test fun swipeRules() {
        assertFalse(swipeAllowed(selectionEmpty = false, textFieldFocused = false))
        assertFalse(swipeAllowed(selectionEmpty = true, textFieldFocused = true))
        assertTrue(swipeAllowed(selectionEmpty = true, textFieldFocused = false))
    }

    @Test fun focusFolderOrAddFocusesExistingFolderWithSameDir() {
        val tabs = initialTabs(home) + Tab(5, TabKind.RECENT, home)
        val (out, active) = tabs.focusFolderOrAdd(home, 9)
        assertEquals(tabs, out)
        assertEquals(1L, active)
    }

    @Test fun focusFolderOrAddAppendsWhenDirDiffers() {
        val tabs = initialTabs(home)
        val (out, active) = tabs.focusFolderOrAdd(other, 9)
        assertEquals(3, out.size)
        assertEquals(Tab(9, TabKind.FOLDER, other), out.last())
        assertEquals(9L, active)
    }
}
