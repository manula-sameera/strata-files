package dev.strata.files.syntax

/** A run of inline text with its styles; [link] is the target when the run is a link. */
data class MdRun(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val strike: Boolean = false,
    val link: String? = null,
)

sealed interface MdBlock {
    data class Heading(val level: Int, val runs: List<MdRun>) : MdBlock
    data class Paragraph(val runs: List<MdRun>) : MdBlock
    data class Quote(val blocks: List<MdBlock>) : MdBlock
    /** [items] each hold their inline text; [checked] is non-null for task list items (`- [x]`). */
    data class ListBlock(val ordered: Boolean, val start: Int, val items: List<MdListItem>) : MdBlock
    data class Code(val language: String, val text: String) : MdBlock
    data class Table(val header: List<List<MdRun>>, val rows: List<List<List<MdRun>>>) : MdBlock
    data object Rule : MdBlock
}

data class MdListItem(val runs: List<MdRun>, val checked: Boolean?, val depth: Int)

/**
 * A small CommonMark-ish reader for the editor's preview: ATX and setext headings, paragraphs, block quotes, bullet,
 * numbered and task lists (nesting by indent), fenced and indented code, GFM tables, rules, and inline bold,
 * italic, strikethrough, code, links and autolinks. HTML is shown as text, never run.
 */
object Markdown {
    private val ATX = Regex("^ {0,3}(#{1,6})(?:[ \t]+(.*?))?(?:[ \t]+#+)?[ \t]*$")
    private val FENCE = Regex("^ {0,3}(```+|~~~+)\\s*([^`\\s]*).*$")
    private val RULE = Regex("^ {0,3}((\\*[ \t]*){3,}|(-[ \t]*){3,}|(_[ \t]*){3,})$")
    private val BULLET = Regex("^( *)([-*+])[ \t]+(.*)$")
    private val ORDERED = Regex("^( *)(\\d{1,9})[.)][ \t]+(.*)$")
    private val TASK = Regex("^\\[([ xX])][ \t]+(.*)$")
    private val TABLE_SEP = Regex("^\\s*\\|?\\s*:?-+:?\\s*(\\|\\s*:?-+:?\\s*)*\\|?\\s*$")

    fun parse(text: String): List<MdBlock> = blocks(text.replace("\r\n", "\n").replace('\r', '\n').split('\n'))

    private fun blocks(lines: List<String>): List<MdBlock> {
        val out = mutableListOf<MdBlock>()
        val para = mutableListOf<String>()
        fun flush() {
            if (para.isNotEmpty()) out += MdBlock.Paragraph(inline(para.joinToString("\n") { it.trim() }))
            para.clear()
        }
        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val fence = FENCE.matchEntire(line)
            when {
                line.isBlank() -> flush()
                fence != null -> {
                    flush()
                    val marker = fence.groupValues[1]
                    val body = mutableListOf<String>()
                    i++
                    while (i < lines.size && !lines[i].trimStart().startsWith(marker)) body += lines[i++]
                    out += MdBlock.Code(fence.groupValues[2], body.joinToString("\n"))
                }
                ATX.matches(line) -> {
                    flush()
                    val m = ATX.matchEntire(line)!!
                    out += MdBlock.Heading(m.groupValues[1].length, inline(m.groupValues[2].trim()))
                }
                // Setext: a paragraph line followed by === or ---.
                para.isNotEmpty() && line.trim().let { t -> t.isNotEmpty() && (t.all { it == '=' } || t.all { it == '-' }) } -> {
                    val level = if (line.trim()[0] == '=') 1 else 2
                    out += MdBlock.Heading(level, inline(para.joinToString(" ") { it.trim() }))
                    para.clear()
                }
                RULE.matches(line) -> { flush(); out += MdBlock.Rule }
                line.trimStart().startsWith(">") -> {
                    flush()
                    val body = mutableListOf<String>()
                    while (i < lines.size && lines[i].trimStart().startsWith(">")) {
                        body += lines[i].trimStart().removePrefix(">").removePrefix(" ")
                        i++
                    }
                    out += MdBlock.Quote(blocks(body))
                    continue
                }
                BULLET.matches(line) || ORDERED.matches(line) -> {
                    flush()
                    val ordered = ORDERED.matches(line)
                    val start = ORDERED.matchEntire(line)?.groupValues?.get(2)?.toIntOrNull() ?: 1
                    val items = mutableListOf<MdListItem>()
                    while (i < lines.size) {
                        val l = lines[i]
                        val m = BULLET.matchEntire(l) ?: ORDERED.matchEntire(l)
                        // A top-level item of the other kind (bullets vs numbers) starts a new list.
                        if (m != null && m.groupValues[1].isEmpty() && ORDERED.matches(l) != ordered && items.isNotEmpty()) break
                        if (m != null) {
                            val task = TASK.matchEntire(m.groupValues[3])
                            items += MdListItem(
                                inline(task?.groupValues?.get(2) ?: m.groupValues[3]),
                                task?.let { it.groupValues[1] != " " },
                                m.groupValues[1].length / 2,
                            )
                        } else if (l.isNotBlank() && l.startsWith("  ") && items.isNotEmpty()) {
                            // A continuation line belongs to the item above.
                            val last = items.removeAt(items.size - 1)
                            items += last.copy(runs = last.runs + MdRun(" ") + inline(l.trim()))
                        } else {
                            break
                        }
                        i++
                    }
                    out += MdBlock.ListBlock(ordered, start, items)
                    continue
                }
                para.isEmpty() && line.startsWith("    ") -> {
                    val body = mutableListOf<String>()
                    while (i < lines.size && (lines[i].startsWith("    ") || lines[i].isBlank())) body += lines[i++].removePrefix("    ")
                    out += MdBlock.Code("", body.joinToString("\n").trimEnd('\n'))
                    continue
                }
                para.isEmpty() && '|' in line && i + 1 < lines.size && TABLE_SEP.matches(lines[i + 1]) && '-' in lines[i + 1] -> {
                    val header = cells(line).map(::inline)
                    i += 2
                    val rows = mutableListOf<List<List<MdRun>>>()
                    while (i < lines.size && '|' in lines[i] && lines[i].isNotBlank()) rows += cells(lines[i++]).map(::inline)
                    out += MdBlock.Table(header, rows)
                    continue
                }
                else -> para += line
            }
            i++
        }
        flush()
        return out
    }

    private fun cells(line: String): List<String> {
        val t = line.trim().removePrefix("|").removeSuffix("|")
        val out = mutableListOf<String>()
        val cell = StringBuilder()
        var k = 0
        while (k < t.length) {
            val c = t[k]
            if (c == '\\' && k + 1 < t.length && t[k + 1] == '|') { cell.append('|'); k += 2; continue }
            if (c == '|') { out += cell.toString().trim(); cell.setLength(0) } else cell.append(c)
            k++
        }
        out += cell.toString().trim()
        return out
    }

    /** Inline spans. Delimiters that don't close are kept as text. */
    fun inline(text: String): List<MdRun> {
        val out = mutableListOf<MdRun>()
        parseInline(text, MdRun(""), out)
        // Merge neighbours with the same style.
        val merged = mutableListOf<MdRun>()
        for (r in out) {
            val last = merged.lastOrNull()
            if (last != null && last.copy(text = "") == r.copy(text = "")) merged[merged.size - 1] = last.copy(text = last.text + r.text) else merged += r
        }
        return merged.filter { it.text.isNotEmpty() }
    }

    private fun parseInline(text: String, style: MdRun, out: MutableList<MdRun>) {
        val buf = StringBuilder()
        fun emit() { if (buf.isNotEmpty()) { out += style.copy(text = buf.toString()); buf.setLength(0) } }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c == '\\' && i + 1 < text.length && text[i + 1] in "\\`*_{}[]()#+-.!|~<>" -> { buf.append(text[i + 1]); i += 2 }
                c == '`' -> {
                    val ticks = text.substring(i).takeWhile { it == '`' }
                    val end = text.indexOf(ticks, i + ticks.length)
                    if (end < 0) { buf.append(ticks); i += ticks.length } else {
                        emit()
                        out += style.copy(text = text.substring(i + ticks.length, end).trim(' '), code = true)
                        i = end + ticks.length
                    }
                }
                c == '[' -> {
                    val close = matching(text, i, '[', ']')
                    val paren = if (close > 0 && close + 1 < text.length && text[close + 1] == '(') text.indexOf(')', close + 2) else -1
                    if (paren < 0) { buf.append(c); i++ } else {
                        emit()
                        val target = text.substring(close + 2, paren).trim().substringBefore(' ').removeSurrounding("<", ">")
                        parseInline(text.substring(i + 1, close), style.copy(link = target), out)
                        i = paren + 1
                    }
                }
                c == '<' && text.indexOf('>', i).let { e -> e > 0 && text.substring(i + 1, e).let { u -> u.startsWith("http://") || u.startsWith("https://") || u.startsWith("mailto:") } } -> {
                    emit()
                    val e = text.indexOf('>', i)
                    val url = text.substring(i + 1, e)
                    out += style.copy(text = url, link = url)
                    i = e + 1
                }
                (c == '*' || c == '_' || c == '~') -> {
                    val run = text.substring(i).takeWhile { it == c }
                    val n = if (c == '~') 2 else minOf(run.length, 3)
                    if (c == '~' && run.length < 2) { buf.append(c); i++; continue }
                    val marker = c.toString().repeat(n)
                    // Underscores inside words (snake_case) are not emphasis.
                    val intraword = c == '_' && i > 0 && text[i - 1].isLetterOrDigit()
                    val end = if (intraword || i + n >= text.length || text[i + n].isWhitespace()) -1 else text.indexOf(marker, i + n)
                    if (end < 0 || end == i + n) { buf.append(run); i += run.length } else {
                        emit()
                        val inner = text.substring(i + n, end)
                        val next = when {
                            c == '~' -> style.copy(strike = true)
                            n == 3 -> style.copy(bold = true, italic = true)
                            n == 2 -> style.copy(bold = true)
                            else -> style.copy(italic = true)
                        }
                        parseInline(inner, next, out)
                        i = end + n
                    }
                }
                else -> { buf.append(c); i++ }
            }
        }
        emit()
    }

    private fun matching(text: String, open: Int, o: Char, cl: Char): Int {
        var depth = 0
        for (k in open until text.length) {
            if (text[k] == '\\') continue
            if (text[k] == o) depth++ else if (text[k] == cl && --depth == 0) return k
        }
        return -1
    }
}
