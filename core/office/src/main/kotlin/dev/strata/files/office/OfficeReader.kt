package dev.strata.files.office

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipException
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory

/**
 * Reads the content of Office Open XML (docx, xlsx, pptx) and OpenDocument (odt, ods, odp) files for the built-in
 * document viewer. Both are zip packages of XML parts, read here with SAX: paragraphs with bold / italic /
 * underline, headings, lists and tables; spreadsheet cells as text; the text of each slide. Layout, images,
 * charts, formulas and number formats are not shown.
 *
 * The old binary formats (doc, xls, ppt) are not zip packages and are refused with [OfficeException].
 * Every part is read through a size cap and the output is limited, so a crafted file can't exhaust memory.
 */
object OfficeReader {
    /** Extensions [read] understands. */
    val EXTENSIONS = setOf("docx", "docm", "xlsx", "xlsm", "pptx", "pptm", "odt", "ods", "odp")

    fun canRead(name: String): Boolean = name.substringAfterLast('.', "").lowercase() in EXTENSIONS

    /** Largest XML part read, uncompressed. */
    internal const val MAX_PART_BYTES = 64L * 1024 * 1024
    internal const val MAX_BLOCKS = 20_000
    internal const val MAX_ROWS = 5_000
    internal const val MAX_COLUMNS = 200
    internal const val MAX_SLIDES = 1_000

    fun read(file: File, name: String = file.name): OfficeDocument {
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in EXTENSIONS) throw OfficeException("This type of document can't be shown here")
        val zip = try {
            ZipFile(file)
        } catch (e: ZipException) {
            // Password-protected Office files are encrypted containers, not zip packages.
            throw OfficeException("This document is password protected or damaged")
        }
        return zip.use {
            when (ext) {
                "docx", "docm" -> Docx.read(Package(it))
                "xlsx", "xlsm" -> Xlsx.read(Package(it))
                "pptx", "pptm" -> Pptx.read(Package(it))
                else -> Odf.read(Package(it), ext)
            }
        }
    }
}

/** The parts of one open package. */
internal class Package(private val zip: ZipFile) {
    fun has(part: String) = zip.getEntry(part.removePrefix("/")) != null

    fun parse(part: String, handler: DefaultHandler) {
        val entry = zip.getEntry(part.removePrefix("/")) ?: throw OfficeException("This document is damaged")
        Capped(zip.getInputStream(entry), OfficeReader.MAX_PART_BYTES).use { input ->
            try {
                parser().parse(InputSource(input), handler)
            } catch (e: Exception) {
                // Parsers may wrap what a handler or the stream threw: look through the causes.
                val chain = generateSequence<Throwable>(e) { it.cause }.take(8).toList()
                chain.firstOrNull { it is Limit }?.let { throw it }
                chain.firstOrNull { it is OfficeException }?.let { throw it }
                if (chain.any { it is TooLarge }) throw OfficeException("This document is too large to show")
                throw OfficeException("This document is damaged")
            }
        }
    }

    /**
     * Targets of a part's relationships by id, as package paths. [part] is like `word/document.xml`; its
     * relationships are in `word/_rels/document.xml.rels`.
     */
    fun relationships(part: String): Map<String, String> {
        val dir = part.substringBeforeLast('/', "")
        val rels = (if (dir.isEmpty()) "" else "$dir/") + "_rels/" + part.substringAfterLast('/') + ".rels"
        if (!has(rels)) return emptyMap()
        val out = LinkedHashMap<String, String>()
        parse(rels, object : DefaultHandler() {
            override fun startElement(uri: String, localName: String, qName: String, a: Attributes) {
                if (localName != "Relationship" || a.getValue("TargetMode") == "External") return
                val id = a.getValue("Id") ?: return
                val target = a.getValue("Target") ?: return
                out[id] = resolve(dir, target)
            }
        })
        return out
    }

    private fun resolve(dir: String, target: String): String {
        if (target.startsWith("/")) return target.removePrefix("/")
        val parts = (if (dir.isEmpty()) emptyList() else dir.split('/')).toMutableList()
        for (seg in target.split('/')) when (seg) {
            "", "." -> Unit
            ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
            else -> parts += seg
        }
        return parts.joinToString("/")
    }

    private fun parser() = SAXParserFactory.newInstance().apply {
        isNamespaceAware = true
        isValidating = false
        // No DTDs and no external entities: an office part never needs them.
        listOf(
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
            "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
        ).forEach { (feature, value) -> runCatching { setFeature(feature, value) } }
    }.newSAXParser()
}

/** Thrown inside a handler to stop parsing when an output limit is reached; what was read is kept. */
internal class Limit : RuntimeException() {
    override fun fillInStackTrace(): Throwable = this
}

/** Fails once more than [max] bytes have been read: guards against zip bombs. */
private class Capped(input: InputStream, private val max: Long) : FilterInputStream(input) {
    private var count = 0L

    override fun read(): Int {
        val b = super.read()
        if (b >= 0) add(1)
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        val n = super.read(b, off, len)
        if (n > 0) add(n.toLong())
        return n
    }

    private fun add(n: Long) {
        count += n
        if (count > max) throw TooLarge()
    }
}

private class TooLarge : IOException("part too large")

/** Builds runs and paragraphs; text arrives in pieces through [text]. */
internal class ParagraphBuilder {
    private val runs = mutableListOf<OfficeRun>()
    private val current = StringBuilder()
    var bold = false
    var italic = false
    var underline = false

    fun text(s: CharSequence) { current.append(s) }

    /** Ends the run being built (formatting may change after it). */
    fun endRun() {
        if (current.isNotEmpty()) {
            val last = runs.lastOrNull()
            if (last != null && last.bold == bold && last.italic == italic && last.underline == underline) {
                runs[runs.size - 1] = last.copy(text = last.text + current)
            } else {
                runs += OfficeRun(current.toString(), bold, italic, underline)
            }
            current.setLength(0)
        }
        bold = false; italic = false; underline = false
    }

    fun plain(): String = runs.joinToString("") { it.text } + current

    fun finish(heading: Int, bullet: Boolean): OfficeBlock.Paragraph {
        endRun()
        val p = OfficeBlock.Paragraph(runs.toList(), heading, bullet)
        runs.clear()
        return p
    }
}

/** Collects blocks up to [OfficeReader.MAX_BLOCKS]. */
internal class Blocks {
    val list = mutableListOf<OfficeBlock>()
    var truncated = false

    fun add(b: OfficeBlock) {
        if (list.size >= OfficeReader.MAX_BLOCKS) { truncated = true; throw Limit() }
        list += b
    }
}

/** Collects table rows and cells, bounded to [OfficeReader.MAX_ROWS] by [OfficeReader.MAX_COLUMNS]. */
internal class TableBuilder {
    val rows = mutableListOf<MutableList<String>>()
    var truncated = false

    /** Starts a row; false (and nothing more is kept) once the table has [OfficeReader.MAX_ROWS] rows. */
    fun row(): Boolean {
        if (rows.size >= OfficeReader.MAX_ROWS) { truncated = true; return false }
        rows += mutableListOf<String>()
        return true
    }

    /** Puts [text] in column [column] of the last row (0-based), padding the gap with empty cells. */
    fun cell(text: String, column: Int = rows.lastOrNull()?.size ?: 0) {
        if (truncated && rows.size >= OfficeReader.MAX_ROWS) return
        if (rows.isEmpty()) row()
        if (column >= OfficeReader.MAX_COLUMNS) { truncated = true; return }
        val row = rows.last()
        while (row.size < column) row += ""
        if (row.size == column) row += text else row[column] = text
    }

    /** Rows without trailing empty cells, and without trailing empty rows. */
    fun build(): OfficeBlock.Table {
        val trimmed = rows.map { r -> r.dropLastWhile { it.isBlank() } }.dropLastWhile { it.isEmpty() }
        return OfficeBlock.Table(trimmed)
    }
}

internal fun Attributes.byLocal(name: String): String? {
    for (i in 0 until length) if (getLocalName(i) == name) return getValue(i)
    return null
}

/** OOXML on/off properties: `<w:b/>` and `<w:b w:val="1"/>` are on, `w:val="0"` / `"false"` / `"none"` off. */
internal fun Attributes.isOn(attr: String = "val"): Boolean = when (byLocal(attr)?.lowercase()) {
    null, "1", "true", "on" -> true
    else -> false
}

/** Runs [block] and treats [Limit] as the normal end of a capped read. */
internal inline fun capped(block: () -> Unit) {
    try { block() } catch (_: Limit) { }
}
