package dev.strata.files.office

import dev.strata.files.templates.OfficeTemplate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OfficeReaderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun zip(name: String, parts: Map<String, String>): File {
        val f = tmp.newFile(name)
        ZipOutputStream(f.outputStream()).use { z ->
            parts.forEach { (path, text) ->
                z.putNextEntry(ZipEntry(path))
                z.write(text.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
        return f
    }

    private val rootRels = """<?xml version="1.0"?>
        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
          <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="%s"/>
        </Relationships>"""

    private val w = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\""

    @Test fun `word paragraphs, headings, formatting, lists and tables`() {
        val doc = """<?xml version="1.0"?>
            <w:document $w><w:body>
              <w:p><w:pPr><w:pStyle w:val="Heading2"/></w:pPr><w:r><w:t>Plan</w:t></w:r></w:p>
              <w:p><w:r><w:t xml:space="preserve">Hello </w:t></w:r><w:r><w:rPr><w:b/></w:rPr><w:t>bold</w:t></w:r>
                   <w:r><w:rPr><w:b w:val="0"/><w:i/></w:rPr><w:t> and italic</w:t></w:r></w:p>
              <w:p><w:pPr><w:numPr><w:ilvl w:val="0"/></w:numPr></w:pPr><w:r><w:t>item</w:t></w:r></w:p>
              <w:tbl><w:tr><w:tc><w:p><w:r><w:t>a</w:t></w:r></w:p></w:tc><w:tc><w:p><w:r><w:t>b</w:t></w:r></w:p><w:p><w:r><w:t>c</w:t></w:r></w:p></w:tc></w:tr>
                     <w:tr><w:tc><w:p><w:r><w:t>1</w:t></w:r></w:p></w:tc></w:tr></w:tbl>
            </w:body></w:document>"""
        val f = zip("a.docx", mapOf("_rels/.rels" to rootRels.format("word/document.xml"), "word/document.xml" to doc))
        val d = OfficeReader.read(f)
        assertEquals(OfficeKind.TEXT, d.kind)
        val blocks = d.sections.single().blocks
        val heading = blocks[0] as OfficeBlock.Paragraph
        assertEquals("Plan", heading.text)
        assertEquals(2, heading.heading)
        val body = blocks[1] as OfficeBlock.Paragraph
        assertEquals(listOf(OfficeRun("Hello "), OfficeRun("bold", bold = true), OfficeRun(" and italic", italic = true)), body.runs)
        assertTrue((blocks[2] as OfficeBlock.Paragraph).bullet)
        assertEquals(listOf(listOf("a", "b\nc"), listOf("1")), (blocks[3] as OfficeBlock.Table).rows)
        assertFalse(d.truncated)
    }

    @Test fun `excel sheets with shared, inline, number and boolean cells`() {
        val workbook = """<?xml version="1.0"?>
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheets><sheet name="Costs" sheetId="7" r:id="rId3"/><sheet name="Empty" sheetId="8" r:id="rId4"/></sheets>
            </workbook>"""
        val rels = """<?xml version="1.0"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId3" Type="x/worksheet" Target="worksheets/sheet1.xml"/>
              <Relationship Id="rId4" Type="x/worksheet" Target="/xl/worksheets/sheet2.xml"/>
              <Relationship Id="rId9" Type="x/sharedStrings" Target="sharedStrings.xml"/>
            </Relationships>"""
        val strings = """<?xml version="1.0"?>
            <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <si><t>Item</t></si><si><r><t>Pri</t></r><r><t>ce</t></r><rPh><t>ignored</t></rPh></si>
            </sst>"""
        val sheet = """<?xml version="1.0"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
              <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c></row>
              <row r="3"><c r="A3" t="inlineStr"><is><t>Tea</t></is></c><c r="C3"><v>2.5</v></c><c r="D3" t="b"><v>1</v></c></row>
            </sheetData></worksheet>"""
        val empty = """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData/></worksheet>"""
        val f = zip("b.xlsx", mapOf(
            "_rels/.rels" to rootRels.format("xl/workbook.xml"), "xl/workbook.xml" to workbook,
            "xl/_rels/workbook.xml.rels" to rels, "xl/sharedStrings.xml" to strings,
            "xl/worksheets/sheet1.xml" to sheet, "xl/worksheets/sheet2.xml" to empty,
        ))
        val d = OfficeReader.read(f)
        assertEquals(OfficeKind.SPREADSHEET, d.kind)
        assertEquals(listOf("Costs", "Empty"), d.sections.map { it.title })
        val table = d.sections[0].blocks.single() as OfficeBlock.Table
        assertEquals(listOf(listOf("Item", "Price"), emptyList(), listOf("Tea", "", "2.5", "TRUE")), table.rows)
        assertEquals(emptyList<List<String>>(), (d.sections[1].blocks.single() as OfficeBlock.Table).rows)
    }

    @Test fun `powerpoint slides in order with titles`() {
        val p = "xmlns:p=\"http://schemas.openxmlformats.org/presentationml/2006/main\" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\""
        val presentation = """<?xml version="1.0"?>
            <p:presentation $p xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <p:sldIdLst><p:sldId id="257" r:id="rId8"/><p:sldId id="256" r:id="rId7"/></p:sldIdLst>
            </p:presentation>"""
        val rels = """<?xml version="1.0"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId7" Type="x/slide" Target="slides/slide1.xml"/>
              <Relationship Id="rId8" Type="x/slide" Target="slides/slide2.xml"/>
            </Relationships>"""
        fun slide(title: String, body: String) = """<?xml version="1.0"?>
            <p:sld $p><p:cSld><p:spTree>
              <p:sp><p:nvSpPr><p:nvPr><p:ph type="title"/></p:nvPr></p:nvSpPr><p:txBody><a:p><a:r><a:t>$title</a:t></a:r></a:p></p:txBody></p:sp>
              <p:sp><p:nvSpPr><p:nvPr><p:ph idx="1"/></p:nvPr></p:nvSpPr><p:txBody><a:p><a:pPr lvl="1"/><a:r><a:rPr b="1"/><a:t>$body</a:t></a:r></a:p><a:p/></p:txBody></p:sp>
            </p:spTree></p:cSld></p:sld>"""
        val f = zip("c.pptx", mapOf(
            "_rels/.rels" to rootRels.format("ppt/presentation.xml"), "ppt/presentation.xml" to presentation,
            "ppt/_rels/presentation.xml.rels" to rels,
            "ppt/slides/slide1.xml" to slide("First", "one"), "ppt/slides/slide2.xml" to slide("Second", "two"),
        ))
        val d = OfficeReader.read(f)
        assertEquals(OfficeKind.PRESENTATION, d.kind)
        assertEquals(listOf("Slide 1", "Slide 2"), d.sections.map { it.title })
        // Slide order follows sldIdLst, not the part names.
        val first = d.sections[0].blocks.map { it as OfficeBlock.Paragraph }
        assertEquals(listOf("Second", "two"), first.map { it.text })
        assertEquals(1, first[0].heading)
        assertTrue(first[1].bullet)
        assertTrue(first[1].runs.single().bold)
    }

    @Test fun `opendocument text, sheets and slides`() {
        val ns = """xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"
            xmlns:table="urn:oasis:names:tc:opendocument:xmlns:table:1.0" xmlns:draw="urn:oasis:names:tc:opendocument:xmlns:drawing:1.0""""
        val odt = zip("d.odt", mapOf("content.xml" to """<?xml version="1.0"?>
            <office:document-content $ns><office:body><office:text>
              <text:h text:outline-level="2">Title</text:h>
              <text:p>a<text:s text:c="3"/>b<text:span>c</text:span><text:note><text:note-body><text:p>note</text:p></text:note-body></text:note></text:p>
              <text:list><text:list-item><text:p>item</text:p></text:list-item></text:list>
            </office:text></office:body></office:document-content>"""))
        val t = OfficeReader.read(odt).sections.single().blocks.map { it as OfficeBlock.Paragraph }
        assertEquals(listOf("Title", "a   bc", "item"), t.map { it.text })
        assertEquals(2, t[0].heading)
        assertTrue(t[2].bullet)

        val ods = zip("e.ods", mapOf("content.xml" to """<?xml version="1.0"?>
            <office:document-content $ns><office:body><office:spreadsheet>
              <table:table table:name="Money">
                <table:table-row><table:table-cell><text:p>x</text:p></table:table-cell><table:table-cell table:number-columns-repeated="2"><text:p>y</text:p></table:table-cell><table:table-cell table:number-columns-repeated="16380"/></table:table-row>
                <table:table-row table:number-rows-repeated="1048570"><table:table-cell table:number-columns-repeated="16384"/></table:table-row>
              </table:table>
              <table:table table:name="Two"><table:table-row><table:table-cell><text:p>z</text:p></table:table-cell></table:table-row></table:table>
            </office:spreadsheet></office:body></office:document-content>"""))
        val s = OfficeReader.read(ods)
        assertEquals(listOf("Money", "Two"), s.sections.map { it.title })
        assertEquals(listOf(listOf("x", "y", "y")), (s.sections[0].blocks.single() as OfficeBlock.Table).rows)

        val odp = zip("f.odp", mapOf("content.xml" to """<?xml version="1.0"?>
            <office:document-content $ns><office:body><office:presentation>
              <draw:page draw:name="p1"><draw:frame><draw:text-box><text:p>Hi</text:p></draw:text-box></draw:frame></draw:page>
              <draw:page draw:name="p2"/>
            </office:presentation></office:body></office:document-content>"""))
        val p = OfficeReader.read(odp)
        assertEquals(listOf("Slide 1", "Slide 2"), p.sections.map { it.title })
        assertEquals("Hi", (p.sections[0].blocks.single() as OfficeBlock.Paragraph).text)
    }

    @Test fun `blank templates open`() {
        OfficeTemplate.entries.forEach { template ->
            val f = tmp.newFile(template.fileName.replace(".", "-${template.ordinal}."))
            f.writeBytes(template.bytes())
            val d = OfficeReader.read(f)
            assertTrue(template.name, d.sections.isNotEmpty() || d.kind == OfficeKind.PRESENTATION)
        }
    }

    @Test fun `legacy, encrypted and broken files are refused plainly`() {
        val doc = tmp.newFile("old.doc").apply { writeBytes(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte())) }
        assertThrows(OfficeException::class.java) { OfficeReader.read(doc) }
        val encrypted = tmp.newFile("secret.docx").apply { writeBytes(byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0, 0, 0, 0)) }
        val e = assertThrows(OfficeException::class.java) { OfficeReader.read(encrypted) }
        assertTrue(e.message!!.contains("password"))
        val broken = zip("broken.docx", mapOf("word/document.xml" to "<w:document $w><w:body><w:p>"))
        assertThrows(OfficeException::class.java) { OfficeReader.read(broken) }
    }

    @Test fun `doctype declarations are refused`() {
        val doc = """<?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]>
            <w:document $w><w:body><w:p><w:r><w:t>&e;</w:t></w:r></w:p></w:body></w:document>"""
        val f = zip("x.docx", mapOf("word/document.xml" to doc))
        val d = runCatching { OfficeReader.read(f) }
        // Either refused outright or read without the file's contents.
        d.getOrNull()?.let { r -> assertFalse(r.sections.flatMap { it.blocks }.any { (it as? OfficeBlock.Paragraph)?.text?.contains("root") == true }) }
    }

    @Test fun `long documents are cut off and marked`() {
        val body = (1..(OfficeReader.MAX_BLOCKS + 10)).joinToString("") { "<w:p><w:r><w:t>$it</w:t></w:r></w:p>" }
        val f = zip("long.docx", mapOf("word/document.xml" to "<w:document $w><w:body>$body</w:body></w:document>"))
        val d = OfficeReader.read(f)
        assertTrue(d.truncated)
        assertEquals(OfficeReader.MAX_BLOCKS, d.sections.single().blocks.size)
    }

    @Test fun `column letters`() {
        assertEquals(0, Xlsx.columnOf("A1"))
        assertEquals(27, Xlsx.columnOf("AB12"))
        assertEquals(null, Xlsx.columnOf("12"))
    }
}
