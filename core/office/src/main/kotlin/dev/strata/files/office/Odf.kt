package dev.strata.files.office

import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/**
 * OpenDocument text, spreadsheets and presentations: everything is in `content.xml`. Headings are `text:h`,
 * paragraphs `text:p`, lists `text:list-item`; tables are `table:table` (one per sheet in a spreadsheet);
 * slides are `draw:page`. Bold and italic come from automatic styles, which are not resolved: text is plain.
 */
internal object Odf {
    private const val TEXT_NS = "urn:oasis:names:tc:opendocument:xmlns:text:1.0"
    private const val TABLE_NS = "urn:oasis:names:tc:opendocument:xmlns:table:1.0"
    private const val DRAW_NS = "urn:oasis:names:tc:opendocument:xmlns:drawing:1.0"

    /** A cell repeated more than this (spreadsheets pad rows to the sheet's width) is kept only once if empty. */
    private const val MAX_REPEAT = 1_000

    fun read(pkg: Package, extension: String): OfficeDocument {
        if (!pkg.has("content.xml")) throw OfficeException("This document is damaged")
        val kind = when (extension) {
            "ods" -> OfficeKind.SPREADSHEET
            "odp" -> OfficeKind.PRESENTATION
            else -> OfficeKind.TEXT
        }
        val handler = Handler(kind)
        capped { pkg.parse("content.xml", handler) }
        handler.flushSection()
        val sections = if (kind == OfficeKind.TEXT) listOf(OfficeSection(null, handler.body.list)) else handler.sections
        return OfficeDocument(kind, sections, handler.truncated || handler.body.truncated)
    }

    private class Handler(private val kind: OfficeKind) : DefaultHandler() {
        val sections = mutableListOf<OfficeSection>()
        var body = Blocks()
        var truncated = false
        private var sectionTitle: String? = null

        private val para = ParagraphBuilder()
        private var paraDepth = 0
        private var heading = 0
        private var listDepth = 0
        private var inNote = 0

        private var tableDepth = 0
        private var table: TableBuilder? = null
        private val cell = StringBuilder()
        private var cellRepeat = 1
        private var rowRepeat = 1

        override fun startElement(uri: String, localName: String, qName: String, a: Attributes) {
            when (uri) {
                TEXT_NS -> when (localName) {
                    "h" -> { paraDepth++; heading = a.getValue(TEXT_NS, "outline-level")?.toIntOrNull()?.coerceIn(1, 6) ?: 1 }
                    "p" -> { paraDepth++; if (paraDepth == 1) heading = 0 }
                    "list-item" -> listDepth++
                    "s" -> if (paraDepth > 0) para.text(" ".repeat((a.getValue(TEXT_NS, "c")?.toIntOrNull() ?: 1).coerceIn(1, 100)))
                    "tab" -> if (paraDepth > 0) para.text("\t")
                    "line-break" -> if (paraDepth > 0) para.text("\n")
                    "note", "tracked-changes" -> inNote++
                }
                TABLE_NS -> when (localName) {
                    "table" -> {
                        tableDepth++
                        if (tableDepth == 1) {
                            if (kind == OfficeKind.SPREADSHEET) startSection(a.getValue(TABLE_NS, "name"))
                            table = TableBuilder()
                        }
                    }
                    "table-row" -> if (tableDepth == 1) {
                        rowRepeat = (a.getValue(TABLE_NS, "number-rows-repeated")?.toIntOrNull() ?: 1).coerceAtLeast(1)
                        if (table?.row() == false) throw Limit()
                    }
                    "table-cell", "covered-table-cell" -> if (tableDepth == 1) {
                        cell.setLength(0)
                        cellRepeat = (a.getValue(TABLE_NS, "number-columns-repeated")?.toIntOrNull() ?: 1).coerceAtLeast(1)
                    }
                }
                DRAW_NS -> if (localName == "page" && kind == OfficeKind.PRESENTATION) {
                    startSection(null)
                }
            }
        }

        override fun endElement(uri: String, localName: String, qName: String) {
            when (uri) {
                TEXT_NS -> when (localName) {
                    "h", "p" -> {
                        paraDepth--
                        if (paraDepth == 0) endParagraph()
                    }
                    "span", "a" -> Unit
                    "list-item" -> listDepth--
                    "note", "tracked-changes" -> inNote--
                }
                TABLE_NS -> when (localName) {
                    "table-cell", "covered-table-cell" -> if (tableDepth == 1) {
                        val text = cell.toString()
                        val times = if (text.isEmpty()) 1 else cellRepeat.coerceAtMost(MAX_REPEAT)
                        repeat(times) { table?.cell(text) }
                    }
                    "table-row" -> if (tableDepth == 1) {
                        // A repeated row with content is copied (bounded); empty filler rows are kept once.
                        val t = table
                        val last = t?.rows?.lastOrNull()
                        if (t != null && last != null && last.any { it.isNotEmpty() }) {
                            repeat((rowRepeat - 1).coerceAtMost(MAX_REPEAT)) {
                                if (!t.row()) throw Limit()
                                last.forEach { v -> t.cell(v) }
                            }
                        }
                    }
                    "table" -> {
                        if (tableDepth == 1) table?.let {
                            if (it.truncated) truncated = true
                            body.add(it.build())
                        }
                        tableDepth--
                        if (tableDepth == 0) table = null
                    }
                }
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (paraDepth > 0 && inNote == 0) para.text(String(ch, start, length))
        }

        private fun endParagraph() {
            val p = para.finish(heading, listDepth > 0)
            heading = 0
            if (inNote > 0) return
            if (tableDepth > 0) {
                if (cell.isNotEmpty() && p.text.isNotEmpty()) cell.append('\n')
                cell.append(p.text)
            } else if (kind != OfficeKind.PRESENTATION || p.text.isNotBlank()) {
                body.add(p)
            }
        }

        private fun startSection(title: String?) {
            flushSection()
            sectionTitle = title ?: "${if (kind == OfficeKind.PRESENTATION) "Slide" else "Sheet"} ${sections.size + 1}"
        }

        /** Ends the sheet or slide being read (if any). */
        fun flushSection() {
            val title = sectionTitle ?: return
            sections += OfficeSection(title, body.list.toList())
            if (body.truncated) truncated = true
            body = Blocks()
            sectionTitle = null
        }
    }
}
