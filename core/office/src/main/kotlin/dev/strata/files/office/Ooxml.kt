package dev.strata.files.office

import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/** Word: the main document part, found through the package relationships (`word/document.xml` by default). */
internal object Docx {
    fun read(pkg: Package): OfficeDocument {
        val main = mainPart(pkg) ?: throw OfficeException("This document is damaged")
        val blocks = Blocks()
        val handler = Handler(blocks)
        capped { pkg.parse(main, handler) }
        return OfficeDocument(OfficeKind.TEXT, listOf(OfficeSection(null, blocks.list)), blocks.truncated || handler.tableTruncated)
    }

    private fun mainPart(pkg: Package): String? =
        rootTarget(pkg, "officeDocument") ?: "word/document.xml".takeIf(pkg::has)

    /**
     * Paragraphs (`w:p`) of runs (`w:r`) of text (`w:t`), headings from the paragraph style, lists from `w:numPr`,
     * tables (`w:tbl`). A nested table's text goes into its outer cell.
     */
    private class Handler(private val blocks: Blocks) : DefaultHandler() {
        private val para = ParagraphBuilder()
        private var inText = false
        private var heading = 0
        private var bullet = false
        private var inRunProps = false
        private var tableDepth = 0
        private var table: TableBuilder? = null
        private val cell = StringBuilder()
        var tableTruncated = false

        override fun startElement(uri: String, localName: String, qName: String, a: Attributes) {
            when (localName) {
                "p" -> { heading = 0; bullet = false }
                "pStyle" -> heading = headingLevel(a.byLocal("val").orEmpty())
                "outlineLvl" -> a.byLocal("val")?.toIntOrNull()?.let { if (it in 0..8 && heading == 0) heading = it + 1 }
                "numPr" -> bullet = true
                "rPr" -> inRunProps = true
                "b" -> if (inRunProps) para.bold = a.isOn()
                "i" -> if (inRunProps) para.italic = a.isOn()
                "u" -> if (inRunProps) para.underline = a.byLocal("val") != "none"
                "t" -> inText = true
                "tab" -> if (!inRunProps) para.text("\t")
                "br", "cr" -> para.text("\n")
                "tbl" -> {
                    tableDepth++
                    if (tableDepth == 1) table = TableBuilder()
                }
                "tr" -> if (tableDepth == 1) table?.row()
                "tc" -> if (tableDepth == 1) cell.setLength(0)
            }
        }

        override fun endElement(uri: String, localName: String, qName: String) {
            when (localName) {
                "rPr" -> inRunProps = false
                "t" -> inText = false
                "r" -> para.endRun()
                "p" -> {
                    if (tableDepth > 0) {
                        val text = para.finish(0, false).text
                        if (cell.isNotEmpty() && text.isNotEmpty()) cell.append('\n')
                        cell.append(text)
                    } else {
                        blocks.add(para.finish(heading, bullet))
                    }
                }
                "tc" -> if (tableDepth == 1) table?.cell(cell.toString())
                "tbl" -> {
                    if (tableDepth == 1) table?.let { t ->
                        if (t.truncated) tableTruncated = true
                        blocks.add(t.build())
                    }
                    tableDepth--
                    if (tableDepth == 0) table = null
                }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (inText) para.text(String(ch, start, length))
        }

        private fun headingLevel(style: String): Int {
            val s = style.lowercase()
            return when {
                s == "title" -> 1
                s.startsWith("heading") -> s.removePrefix("heading").toIntOrNull()?.coerceIn(1, 6) ?: 0
                else -> 0
            }
        }
    }
}

/** Excel: sheets in workbook order, shared strings and inline strings as text, numbers as stored. */
internal object Xlsx {
    fun read(pkg: Package): OfficeDocument {
        val workbook = rootTarget(pkg, "officeDocument") ?: "xl/workbook.xml".takeIf(pkg::has)
            ?: throw OfficeException("This document is damaged")
        val rels = pkg.relationships(workbook)
        val sheets = mutableListOf<Pair<String, String>>() // name to rel id
        pkg.parse(workbook, object : DefaultHandler() {
            override fun startElement(uri: String, localName: String, qName: String, a: Attributes) {
                if (localName == "sheet") {
                    val id = a.relationshipId() ?: return
                    sheets += (a.byLocal("name") ?: "Sheet ${sheets.size + 1}") to id
                }
            }
        })
        val shared = rels.values.firstOrNull { it.endsWith("sharedStrings.xml") }
            ?: "xl/sharedStrings.xml".takeIf(pkg::has)
        val strings = shared?.let { sharedStrings(pkg, it) } ?: emptyList()
        var truncated = false
        val sections = sheets.mapNotNull { (name, id) ->
            val part = rels[id]?.takeIf(pkg::has) ?: return@mapNotNull null
            val table = TableBuilder()
            capped { pkg.parse(part, SheetHandler(table, strings)) }
            if (table.truncated) truncated = true
            OfficeSection(name, listOf(table.build()))
        }
        return OfficeDocument(OfficeKind.SPREADSHEET, sections, truncated)
    }

    /** `<si>` items; phonetic guides (`<rPh>`) are skipped. */
    private fun sharedStrings(pkg: Package, part: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var inText = false
        var phonetic = false
        capped {
            pkg.parse(part, object : DefaultHandler() {
                override fun startElement(uri: String, localName: String, qName: String, a: Attributes) {
                    when (localName) {
                        "si" -> current.setLength(0)
                        "rPh" -> phonetic = true
                        "t" -> inText = !phonetic
                    }
                }

                override fun endElement(uri: String, localName: String, qName: String) {
                    when (localName) {
                        "si" -> { out += current.toString(); if (out.size > 1_000_000) throw Limit() }
                        "rPh" -> phonetic = false
                        "t" -> inText = false
                    }
                }

                override fun characters(ch: CharArray, start: Int, length: Int) {
                    if (inText) current.append(ch, start, length)
                }
            })
        }
        return out
    }

    private class SheetHandler(private val table: TableBuilder, private val strings: List<String>) : DefaultHandler() {
        private var row = -1
        private var column = 0
        private var type: String? = null
        private val value = StringBuilder()
        private var capture = false

        override fun startElement(uri: String, localName: String, qName: String, a: Attributes) {
            when (localName) {
                "row" -> {
                    val r = a.byLocal("r")?.toIntOrNull()?.minus(1) ?: (row + 1)
                    // Rows can skip numbers: empty rows between keep the sheet's shape.
                    while (row < r) {
                        if (!table.row()) throw Limit()
                        row++
                    }
                    column = 0
                }
                "c" -> {
                    column = a.byLocal("r")?.let(::columnOf) ?: column
                    type = a.byLocal("t")
                    value.setLength(0)
                }
                "v", "t" -> capture = true
            }
        }

        override fun endElement(uri: String, localName: String, qName: String) {
            when (localName) {
                "v", "t" -> capture = false
                "c" -> {
                    val raw = value.toString()
                    val text = when (type) {
                        "s" -> raw.trim().toIntOrNull()?.let { strings.getOrNull(it) }.orEmpty()
                        "b" -> if (raw.trim() == "1") "TRUE" else "FALSE"
                        else -> raw
                    }
                    if (row < 0) { table.row(); row = 0 }
                    if (text.isNotEmpty()) table.cell(text, column)
                    column++
                }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (capture) value.append(ch, start, length)
        }
    }

    /** `B12` → 1. */
    internal fun columnOf(ref: String): Int? {
        var n = 0
        var any = false
        for (ch in ref) {
            if (ch in 'A'..'Z') { n = n * 26 + (ch - 'A' + 1); any = true } else if (ch in 'a'..'z') { n = n * 26 + (ch - 'a' + 1); any = true } else break
            if (n > 20_000) return null
        }
        return if (any) n - 1 else null
    }
}

/** PowerPoint: slides in presentation order, each as its text; title placeholders become headings. */
internal object Pptx {
    fun read(pkg: Package): OfficeDocument {
        val presentation = rootTarget(pkg, "officeDocument") ?: "ppt/presentation.xml".takeIf(pkg::has)
            ?: throw OfficeException("This document is damaged")
        val rels = pkg.relationships(presentation)
        val ids = mutableListOf<String>()
        pkg.parse(presentation, object : DefaultHandler() {
            override fun startElement(uri: String, localName: String, qName: String, a: Attributes) {
                if (localName == "sldId") a.relationshipId()?.let { ids += it }
            }
        })
        val truncated = ids.size > OfficeReader.MAX_SLIDES
        var anyTruncated = truncated
        val sections = ids.take(OfficeReader.MAX_SLIDES).mapIndexedNotNull { i, id ->
            val part = rels[id]?.takeIf(pkg::has) ?: return@mapIndexedNotNull null
            val blocks = Blocks()
            capped { pkg.parse(part, SlideHandler(blocks)) }
            if (blocks.truncated) anyTruncated = true
            OfficeSection("Slide ${i + 1}", blocks.list)
        }
        return OfficeDocument(OfficeKind.PRESENTATION, sections, anyTruncated)
    }

    /** DrawingML text: `a:p` / `a:r` / `a:t`, `a:rPr` attributes for formatting, `a:tbl` tables. */
    private class SlideHandler(private val blocks: Blocks) : DefaultHandler() {
        private val para = ParagraphBuilder()
        private var inText = false
        private var title = false
        private var bullet = false
        private var tableDepth = 0
        private var table: TableBuilder? = null
        private val cell = StringBuilder()

        override fun startElement(uri: String, localName: String, qName: String, a: Attributes) {
            when (localName) {
                "sp" -> title = false
                "ph" -> title = a.byLocal("type").let { it == "title" || it == "ctrTitle" }
                "p" -> bullet = false
                "pPr" -> bullet = (a.byLocal("lvl")?.toIntOrNull() ?: 0) > 0
                "buChar", "buAutoNum" -> bullet = true
                "rPr" -> {
                    para.bold = a.byLocal("b")?.let { it == "1" || it == "true" } ?: false
                    para.italic = a.byLocal("i")?.let { it == "1" || it == "true" } ?: false
                    para.underline = a.byLocal("u")?.let { it != "none" } ?: false
                }
                "t" -> inText = true
                "br" -> para.text("\n")
                "tbl" -> { tableDepth++; if (tableDepth == 1) table = TableBuilder() }
                "tr" -> if (tableDepth == 1) table?.row()
                "tc" -> if (tableDepth == 1) cell.setLength(0)
            }
        }

        override fun endElement(uri: String, localName: String, qName: String) {
            when (localName) {
                "t" -> inText = false
                "r", "fld" -> para.endRun()
                "p" -> {
                    if (tableDepth > 0) {
                        val text = para.finish(0, false).text
                        if (cell.isNotEmpty() && text.isNotEmpty()) cell.append('\n')
                        cell.append(text)
                    } else {
                        val p = para.finish(if (title) 1 else 0, bullet && !title)
                        if (p.text.isNotBlank()) blocks.add(p)
                    }
                }
                "tc" -> if (tableDepth == 1) table?.cell(cell.toString())
                "tbl" -> {
                    if (tableDepth == 1) table?.let { blocks.add(it.build()) }
                    tableDepth--
                    if (tableDepth == 0) table = null
                }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (inText) para.text(String(ch, start, length))
        }
    }
}

/** `r:id`, told apart from plain `id` attributes by its relationships namespace (transitional or strict). */
private fun Attributes.relationshipId(): String? {
    for (i in 0 until length) if (getLocalName(i) == "id" && getURI(i).endsWith("relationships")) return getValue(i)
    return null
}

/** The target of the package's root relationship whose type ends with `/[type]`. */
private fun rootTarget(pkg: Package, type: String): String? {
    if (!pkg.has("_rels/.rels")) return null
    var found: String? = null
    pkg.parse("_rels/.rels", object : DefaultHandler() {
        override fun startElement(uri: String, localName: String, qName: String, a: Attributes) {
            if (localName == "Relationship" && found == null && a.getValue("Type")?.endsWith("/$type") == true) {
                found = a.getValue("Target")?.removePrefix("/")
            }
        }
    })
    return found?.takeIf(pkg::has)
}
