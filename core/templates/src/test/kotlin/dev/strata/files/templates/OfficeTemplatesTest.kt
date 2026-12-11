package dev.strata.files.templates

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.ByteArrayInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

class OfficeTemplatesTest {
    private class Part(val entry: ZipEntry, val data: ByteArray)

    private fun parts(bytes: ByteArray): LinkedHashMap<String, Part> {
        val out = LinkedHashMap<String, Part>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                out[e.name] = Part(e, z.readBytes())
            }
        }
        return out
    }

    private fun xml(data: ByteArray): Element =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
            .parse(ByteArrayInputStream(data)).documentElement

    private fun Element.all(local: String): List<Element> {
        val list = getElementsByTagNameNS("*", local)
        return (0 until list.length).map { list.item(it) as Element }
    }

    /** Resolves a relationship target against the folder of the part that owns the .rels file. */
    private fun resolve(relsPath: String, target: String): String {
        val owner = relsPath.removeSuffix(".rels").replace("_rels/", "")
        val base = owner.substringBeforeLast('/', "").split('/').filter { it.isNotEmpty() }.toMutableList()
        if (relsPath == "_rels/.rels") base.clear()
        for (seg in target.split('/')) {
            when (seg) {
                ".." -> base.removeAt(base.lastIndex)
                ".", "" -> {}
                else -> base += seg
            }
        }
        return base.joinToString("/")
    }

    private fun checkOoxml(t: OfficeTemplate, mainType: String) {
        val p = parts(t.bytes())
        p.values.forEach { xml(it.data) } // every part is well-formed XML
        val types = xml(p.getValue("[Content_Types].xml").data)
        val overrides = types.all("Override").associate { it.getAttribute("PartName").removePrefix("/") to it.getAttribute("ContentType") }
        overrides.keys.forEach { assertTrue("$t: override for missing $it", it in p) }
        p.keys.filter { it.endsWith(".xml") && it != "[Content_Types].xml" }.forEach { assertTrue("$t: no content type for $it", it in overrides) }
        assertTrue(overrides.values.contains(mainType))
        for ((name, part) in p.filter { it.key.endsWith(".rels") }) {
            for (rel in xml(part.data).all("Relationship")) {
                val target = resolve(name, rel.getAttribute("Target"))
                assertTrue("$t: $name points to missing $target", target in p)
            }
        }
        val root = resolve("_rels/.rels", xml(p.getValue("_rels/.rels").data).all("Relationship").single().getAttribute("Target"))
        assertEquals(mainType, overrides[root])
    }

    @Test
    fun wordExcelPowerPoint() {
        checkOoxml(OfficeTemplate.DOCX, "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml")
        checkOoxml(OfficeTemplate.XLSX, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml")
        checkOoxml(OfficeTemplate.PPTX, "application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml")
    }

    @Test
    fun presentationIdsAndTheme() {
        val p = parts(OfficeTemplate.PPTX.bytes())
        val pres = xml(p.getValue("ppt/presentation.xml").data)
        assertTrue(pres.all("sldMasterId").single().getAttribute("id").toLong() >= 2147483648L)
        assertTrue(pres.all("sldId").single().getAttribute("id").toLong() >= 256)
        val theme = xml(p.getValue("ppt/theme/theme1.xml").data)
        assertEquals(12, theme.all("clrScheme").single().childNodes.length)
        listOf("fillStyleLst", "lnStyleLst", "effectStyleLst", "bgFillStyleLst").forEach {
            assertEquals(it, 3, theme.all(it).single().childNodes.length)
        }
    }

    @Test
    fun openDocumentHasStoredMimetypeFirst() {
        for (t in listOf(OfficeTemplate.ODT, OfficeTemplate.ODS, OfficeTemplate.ODP)) {
            val bytes = t.bytes()
            val p = parts(bytes)
            // The mimetype is readable at offset 38 (30-byte header + "mimetype") without unzipping.
            val mime = String(p.getValue("mimetype").data, Charsets.US_ASCII)
            assertTrue(mime, mime.startsWith("application/vnd.oasis.opendocument."))
            assertEquals(mime, String(bytes, 38, mime.length, Charsets.US_ASCII))
            assertEquals("mimetype", p.keys.first())
            assertEquals(ZipEntry.STORED, p.getValue("mimetype").entry.method)
            val manifest = xml(p.getValue("META-INF/manifest.xml").data)
            val declared = manifest.all("file-entry").associate { it.getAttributeNS("urn:oasis:names:tc:opendocument:xmlns:manifest:1.0", "full-path") to it }
            assertEquals(String(p.getValue("mimetype").data), declared.getValue("/").getAttributeNS("urn:oasis:names:tc:opendocument:xmlns:manifest:1.0", "media-type"))
            declared.keys.filter { it != "/" }.forEach { assertTrue("$t lists missing $it", it in p) }
            p.filterKeys { it.endsWith(".xml") }.values.forEach { xml(it.data) }
        }
    }

    @Test
    fun findsTemplateByName() {
        assertEquals(OfficeTemplate.DOCX, OfficeTemplate.forName("Report.DOCX"))
        assertEquals(OfficeTemplate.ODS, OfficeTemplate.forName("budget.ods"))
        assertNull(OfficeTemplate.forName("notes.txt"))
        assertNotNull(OfficeTemplate.entries.map { it.fileName }.toSet().takeIf { it.size == 6 })
    }
}
