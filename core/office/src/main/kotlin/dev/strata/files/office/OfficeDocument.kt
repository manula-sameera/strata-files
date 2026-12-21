package dev.strata.files.office

import java.io.IOException

/** What a document is laid out as: flowing text, sheets of cells, or slides. */
enum class OfficeKind { TEXT, SPREADSHEET, PRESENTATION }

/** A read-only view of an office file's content: its text, tables, sheets and slides, without the page layout. */
data class OfficeDocument(
    val kind: OfficeKind,
    /** The body for a text document; one per sheet or slide otherwise. */
    val sections: List<OfficeSection>,
    /** True when the file was larger than the reader shows and the rest was left out. */
    val truncated: Boolean = false,
)

/** A sheet, a slide, or the whole body of a text document ([title] null). */
data class OfficeSection(val title: String?, val blocks: List<OfficeBlock>)

sealed interface OfficeBlock {
    /** [heading] is 0 for body text, else the outline level (1 is the largest). */
    data class Paragraph(val runs: List<OfficeRun>, val heading: Int = 0, val bullet: Boolean = false) : OfficeBlock {
        val text: String get() = runs.joinToString("") { it.text }
    }

    /** Cells as plain text; rows may be shorter than [columns]. */
    data class Table(val rows: List<List<String>>) : OfficeBlock {
        val columns: Int get() = rows.maxOfOrNull { it.size } ?: 0
    }
}

data class OfficeRun(val text: String, val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false)

/** A file the reader can't show; the message is short and fit for the user. */
class OfficeException(message: String) : IOException(message)
