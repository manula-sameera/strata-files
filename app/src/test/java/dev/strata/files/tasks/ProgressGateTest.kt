package dev.strata.files.tasks

import dev.strata.files.vfs.OperationProgress
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressGateTest {
    private fun p(done: Long, total: Long = 1000) = OperationProgress(bytesDone = done, bytesTotal = total)

    @Test fun firstUpdatePasses() = assertTrue(ProgressGate(100).shouldEmit(1, p(10), nowMs = 0))

    @Test fun updatesInsideTheIntervalAreDropped() {
        val g = ProgressGate(100)
        assertTrue(g.shouldEmit(1, p(10), 1_000))
        assertFalse(g.shouldEmit(1, p(20), 1_050))
        assertTrue(g.shouldEmit(1, p(30), 1_100))
    }

    @Test fun completionAlwaysPasses() {
        val g = ProgressGate(100)
        assertTrue(g.shouldEmit(1, p(10), 1_000))
        assertTrue(g.shouldEmit(1, p(1000), 1_001))
    }

    @Test fun tasksAreGatedSeparately() {
        val g = ProgressGate(100)
        assertTrue(g.shouldEmit(1, p(10), 1_000))
        assertTrue(g.shouldEmit(2, p(10), 1_001))
    }

    @Test fun aForgottenTaskStartsOver() {
        val g = ProgressGate(100)
        assertTrue(g.shouldEmit(1, p(10), 1_000))
        g.forget(1)
        assertTrue(g.shouldEmit(1, p(20), 1_010))
    }
}
