package dev.strata.files.templates

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Empty office documents written from scratch: Office Open XML (Word, Excel, PowerPoint) and OpenDocument
 * (Writer, Calc, Impress). Each holds only the parts its format requires, so office apps open it as a blank
 * document, spreadsheet or presentation.
 */
enum class OfficeTemplate(val extension: String, val label: String, val defaultName: String) {
    DOCX("docx", "Word document", "Document"),
    XLSX("xlsx", "Excel spreadsheet", "Spreadsheet"),
    PPTX("pptx", "PowerPoint presentation", "Presentation"),
    ODT("odt", "OpenDocument text", "Document"),
    ODS("ods", "OpenDocument spreadsheet", "Spreadsheet"),
    ODP("odp", "OpenDocument presentation", "Presentation");

    val fileName: String get() = "$defaultName.$extension"

    /** The finished file. */
    fun bytes(): ByteArray = when (this) {
        DOCX -> Ooxml.docx()
        XLSX -> Ooxml.xlsx()
        PPTX -> Ooxml.pptx()
        ODT -> Odf.build("application/vnd.oasis.opendocument.text", "text", "<text:p/>")
        ODS -> Odf.build(
            "application/vnd.oasis.opendocument.spreadsheet", "spreadsheet",
            "<table:table table:name=\"Sheet1\"><table:table-column/><table:table-row><table:table-cell/></table:table-row></table:table>",
        )
        ODP -> Odf.build(
            "application/vnd.oasis.opendocument.presentation", "presentation",
            "<draw:page draw:name=\"page1\" draw:master-page-name=\"Default\"/>",
            styles = Odf.PRESENTATION_STYLES,
        )
    }

    companion object {
        /** The template matching a file name's extension, if any. */
        fun forName(name: String): OfficeTemplate? {
            val ext = name.substringAfterLast('.', "").lowercase()
            return entries.firstOrNull { it.extension == ext }
        }
    }
}

internal class Zip {
    private val buffer = ByteArrayOutputStream()
    private val zip = ZipOutputStream(buffer)

    fun add(name: String, text: String) = add(name, text.toByteArray(Charsets.UTF_8), stored = false)

    /** ODF wants `mimetype` first and uncompressed so tools can sniff it at a fixed offset. */
    fun add(name: String, data: ByteArray, stored: Boolean) {
        val e = ZipEntry(name)
        if (stored) {
            e.method = ZipEntry.STORED
            e.size = data.size.toLong()
            e.compressedSize = data.size.toLong()
            e.crc = CRC32().apply { update(data) }.value
        }
        zip.putNextEntry(e)
        zip.write(data)
        zip.closeEntry()
    }

    fun finish(): ByteArray {
        zip.close()
        return buffer.toByteArray()
    }
}

internal object Ooxml {
    private const val XML = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
    private const val REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val PKG_REL = "http://schemas.openxmlformats.org/package/2006/relationships"
    private const val CT = "http://schemas.openxmlformats.org/package/2006/content-types"
    private const val A = "http://schemas.openxmlformats.org/drawingml/2006/main"
    private const val P = "http://schemas.openxmlformats.org/presentationml/2006/main"
    private const val OFFICE_DOC = "$REL/officeDocument"

    private fun contentTypes(vararg overrides: Pair<String, String>) = XML +
        "<Types xmlns=\"$CT\">" +
        "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
        overrides.joinToString("") { (part, type) -> "<Override PartName=\"$part\" ContentType=\"$type\"/>" } +
        "</Types>"

    private fun rels(vararg rels: Triple<String, String, String>) = XML +
        "<Relationships xmlns=\"$PKG_REL\">" +
        rels.joinToString("") { (id, type, target) -> "<Relationship Id=\"$id\" Type=\"$type\" Target=\"$target\"/>" } +
        "</Relationships>"

    fun docx(): ByteArray = Zip().apply {
        add("[Content_Types].xml", contentTypes("/word/document.xml" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"))
        add("_rels/.rels", rels(Triple("rId1", OFFICE_DOC, "word/document.xml")))
        add(
            "word/document.xml",
            XML + "<w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body><w:p/>" +
                "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/>" +
                "<w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" w:left=\"1440\" w:header=\"708\" w:footer=\"708\" w:gutter=\"0\"/>" +
                "</w:sectPr></w:body></w:document>",
        )
    }.finish()

    fun xlsx(): ByteArray = Zip().apply {
        add(
            "[Content_Types].xml",
            contentTypes(
                "/xl/workbook.xml" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml",
                "/xl/worksheets/sheet1.xml" to "application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml",
            ),
        )
        add("_rels/.rels", rels(Triple("rId1", OFFICE_DOC, "xl/workbook.xml")))
        add(
            "xl/workbook.xml",
            XML + "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"$REL\">" +
                "<sheets><sheet name=\"Sheet1\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>",
        )
        add("xl/_rels/workbook.xml.rels", rels(Triple("rId1", "$REL/worksheet", "worksheets/sheet1.xml")))
        add("xl/worksheets/sheet1.xml", XML + "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData/></worksheet>")
    }.finish()

    private const val EMPTY_TREE = "<p:cSld><p:spTree><p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>" +
        "<p:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"0\" cy=\"0\"/><a:chOff x=\"0\" y=\"0\"/><a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr>" +
        "</p:spTree></p:cSld>"

    private const val NS = "xmlns:a=\"$A\" xmlns:r=\"$REL\" xmlns:p=\"$P\""

    fun pptx(): ByteArray = Zip().apply {
        val pml = "application/vnd.openxmlformats-officedocument.presentationml"
        add(
            "[Content_Types].xml",
            contentTypes(
                "/ppt/presentation.xml" to "$pml.presentation.main+xml",
                "/ppt/slideMasters/slideMaster1.xml" to "$pml.slideMaster+xml",
                "/ppt/slideLayouts/slideLayout1.xml" to "$pml.slideLayout+xml",
                "/ppt/slides/slide1.xml" to "$pml.slide+xml",
                "/ppt/theme/theme1.xml" to "application/vnd.openxmlformats-officedocument.theme+xml",
            ),
        )
        add("_rels/.rels", rels(Triple("rId1", OFFICE_DOC, "ppt/presentation.xml")))
        add(
            "ppt/presentation.xml",
            XML + "<p:presentation $NS saveSubsetFonts=\"1\">" +
                "<p:sldMasterIdLst><p:sldMasterId id=\"2147483648\" r:id=\"rId1\"/></p:sldMasterIdLst>" +
                "<p:sldIdLst><p:sldId id=\"256\" r:id=\"rId2\"/></p:sldIdLst>" +
                "<p:sldSz cx=\"12192000\" cy=\"6858000\"/><p:notesSz cx=\"6858000\" cy=\"9144000\"/>" +
                "</p:presentation>",
        )
        add(
            "ppt/_rels/presentation.xml.rels",
            rels(
                Triple("rId1", "$REL/slideMaster", "slideMasters/slideMaster1.xml"),
                Triple("rId2", "$REL/slide", "slides/slide1.xml"),
                Triple("rId3", "$REL/theme", "theme/theme1.xml"),
            ),
        )
        add(
            "ppt/slideMasters/slideMaster1.xml",
            XML + "<p:sldMaster $NS>$EMPTY_TREE" +
                "<p:clrMap bg1=\"lt1\" tx1=\"dk1\" bg2=\"lt2\" tx2=\"dk2\" accent1=\"accent1\" accent2=\"accent2\" accent3=\"accent3\" " +
                "accent4=\"accent4\" accent5=\"accent5\" accent6=\"accent6\" hlink=\"hlink\" folHlink=\"folHlink\"/>" +
                "<p:sldLayoutIdLst><p:sldLayoutId id=\"2147483649\" r:id=\"rId1\"/></p:sldLayoutIdLst>" +
                "</p:sldMaster>",
        )
        add(
            "ppt/slideMasters/_rels/slideMaster1.xml.rels",
            rels(Triple("rId1", "$REL/slideLayout", "../slideLayouts/slideLayout1.xml"), Triple("rId2", "$REL/theme", "../theme/theme1.xml")),
        )
        add(
            "ppt/slideLayouts/slideLayout1.xml",
            XML + "<p:sldLayout $NS type=\"blank\" preserve=\"1\">" + EMPTY_TREE.replace("<p:cSld>", "<p:cSld name=\"Blank\">") +
                "<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>",
        )
        add("ppt/slideLayouts/_rels/slideLayout1.xml.rels", rels(Triple("rId1", "$REL/slideMaster", "../slideMasters/slideMaster1.xml")))
        add("ppt/slides/slide1.xml", XML + "<p:sld $NS>$EMPTY_TREE<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>")
        add("ppt/slides/_rels/slide1.xml.rels", rels(Triple("rId1", "$REL/slideLayout", "../slideLayouts/slideLayout1.xml")))
        add("ppt/theme/theme1.xml", theme())
    }.finish()

    /** The smallest complete DrawingML theme: colour, font and format schemes. */
    private fun theme(): String {
        fun srgb(name: String, hex: String) = "<a:$name><a:srgbClr val=\"$hex\"/></a:$name>"
        val colors = "<a:clrScheme name=\"Strata\">" +
            "<a:dk1><a:sysClr val=\"windowText\" lastClr=\"000000\"/></a:dk1><a:lt1><a:sysClr val=\"window\" lastClr=\"FFFFFF\"/></a:lt1>" +
            srgb("dk2", "1F2937") + srgb("lt2", "E5E7EB") + srgb("accent1", "3A5F90") + srgb("accent2", "6E5676") +
            srgb("accent3", "2D5B41") + srgb("accent4", "7A4A33") + srgb("accent5", "7D2E47") + srgb("accent6", "5B5A3A") +
            srgb("hlink", "3A5F90") + srgb("folHlink", "6E5676") + "</a:clrScheme>"
        fun fontSet(face: String) = "<a:latin typeface=\"$face\"/><a:ea typeface=\"\"/><a:cs typeface=\"\"/>"
        val fonts = "<a:fontScheme name=\"Strata\"><a:majorFont>${fontSet("Calibri Light")}</a:majorFont>" +
            "<a:minorFont>${fontSet("Calibri")}</a:minorFont></a:fontScheme>"
        val fill = "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>"
        val line = "<a:ln w=\"6350\"><a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill></a:ln>"
        val effect = "<a:effectStyle><a:effectLst/></a:effectStyle>"
        val formats = "<a:fmtScheme name=\"Strata\">" +
            "<a:fillStyleLst>${fill.repeat(3)}</a:fillStyleLst>" +
            "<a:lnStyleLst>${line.repeat(3)}</a:lnStyleLst>" +
            "<a:effectStyleLst>${effect.repeat(3)}</a:effectStyleLst>" +
            "<a:bgFillStyleLst>${fill.repeat(3)}</a:bgFillStyleLst>" +
            "</a:fmtScheme>"
        return XML + "<a:theme xmlns:a=\"$A\" name=\"Strata\"><a:themeElements>$colors$fonts$formats</a:themeElements></a:theme>"
    }
}

internal object Odf {
    private const val NS = "xmlns:office=\"urn:oasis:names:tc:opendocument:xmlns:office:1.0\" " +
        "xmlns:style=\"urn:oasis:names:tc:opendocument:xmlns:style:1.0\" " +
        "xmlns:text=\"urn:oasis:names:tc:opendocument:xmlns:text:1.0\" " +
        "xmlns:table=\"urn:oasis:names:tc:opendocument:xmlns:table:1.0\" " +
        "xmlns:draw=\"urn:oasis:names:tc:opendocument:xmlns:drawing:1.0\" " +
        "xmlns:fo=\"urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0\" " +
        "xmlns:presentation=\"urn:oasis:names:tc:opendocument:xmlns:presentation:1.0\""

    /** A presentation's pages need a master page to refer to. */
    const val PRESENTATION_STYLES = "<office:master-styles><style:master-page style:name=\"Default\"/></office:master-styles>"

    fun build(mime: String, body: String, content: String, styles: String = ""): ByteArray = Zip().apply {
        add("mimetype", mime.toByteArray(Charsets.US_ASCII), stored = true)
        add(
            "META-INF/manifest.xml",
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<manifest:manifest xmlns:manifest=\"urn:oasis:names:tc:opendocument:xmlns:manifest:1.0\" manifest:version=\"1.3\">" +
                "<manifest:file-entry manifest:full-path=\"/\" manifest:version=\"1.3\" manifest:media-type=\"$mime\"/>" +
                "<manifest:file-entry manifest:full-path=\"content.xml\" manifest:media-type=\"text/xml\"/>" +
                "<manifest:file-entry manifest:full-path=\"styles.xml\" manifest:media-type=\"text/xml\"/>" +
                "</manifest:manifest>",
        )
        add(
            "content.xml",
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
                "<office:document-content $NS office:version=\"1.3\"><office:body><office:$body>$content</office:$body></office:body></office:document-content>",
        )
        add(
            "styles.xml",
            "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<office:document-styles $NS office:version=\"1.3\">$styles</office:document-styles>",
        )
    }.finish()
}
