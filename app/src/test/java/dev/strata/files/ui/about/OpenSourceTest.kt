package dev.strata.files.ui.about

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenSourceTest {
    /** Used only by tests, so not in the app. */
    private val testOnly = setOf("junit", "org.apache.sshd")

    @Test fun everyDependencyIsCredited() {
        val catalog = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "gradle/libs.versions.toml") }.first { it.isFile }
        val used = Regex("module = \"([^:\"]+):").findAll(catalog.readText()).map { it.groupValues[1] }.toSet() - testOnly
        assertTrue("no dependencies found in $catalog", used.size > 10)
        val credited = openSourceLibraries.flatMap { it.groups }
        assertEquals(emptyList<String>(), used.filter { g -> credited.none { g == it || g.startsWith("$it.") } })
    }

    @Test fun noLicenceFileIsEmpty() {
        val raw = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "app/src/main/res/raw") }.first { it.isDirectory }
        val files = raw.listFiles { f -> f.name.startsWith("licence_") || f.name.startsWith("notice_") }!!
        assertTrue(files.size > 10)
        assertEquals(emptyList<String>(), files.filter { it.readText().isBlank() }.map { it.name })
    }

    @Test fun everyEntryHasALicenceText() {
        assertTrue(openSourceLibraries.all { it.texts.isNotEmpty() && it.url.startsWith("https://") })
        assertEquals(openSourceLibraries.size, openSourceLibraries.map { it.name }.toSet().size)
    }
}
