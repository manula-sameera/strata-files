package dev.strata.files.syntax

/** JSON (and JSON with comments): keys, strings, numbers, `true`/`false`/`null`. */
object JsonLexer : Lexer {
    override fun tokenize(text: CharSequence): List<Token> {
        val out = TokenSink()
        val t = text
        var i = 0
        while (i < t.length) {
            val c = t[i]
            when {
                c == '"' -> {
                    var j = i + 1
                    while (j < t.length && t[j] != '"' && t[j] != '\n') j += if (t[j] == '\\') 2 else 1
                    val end = minOf(j + 1, t.length)
                    var k = end
                    while (k < t.length && t[k].isWhitespace()) k++
                    out.add(i, end, if (k < t.length && t[k] == ':') TokenKind.KEY else TokenKind.STRING)
                    i = end
                }
                t.startsWithAt("//", i) -> t.lineEnd(i).let { out.add(i, it, TokenKind.COMMENT); i = it }
                t.startsWithAt("/*", i) -> t.skipPast("*/", i + 2).let { out.add(i, it, TokenKind.COMMENT); i = it }
                c == '-' || c.isDigit() -> {
                    val s = i
                    if (c == '-') i++
                    if (i < t.length && t[i].isDigit()) i = t.numberEnd(i).also { out.add(s, it, TokenKind.NUMBER) } else i = s + 1
                }
                isWordStart(c) -> {
                    var j = i
                    while (j < t.length && isWordPart(t[j])) j++
                    val w = t.subSequence(i, j).toString()
                    if (w == "true" || w == "false" || w == "null") out.add(i, j, TokenKind.KEYWORD)
                    i = j
                }
                else -> i++
            }
        }
        return out.tokens
    }
}

/** Shared value colouring for YAML and INI-style files: quoted strings, numbers, booleans. */
private fun scalar(t: CharSequence, start: Int, end: Int, out: TokenSink) {
    var s = start
    var e = end
    while (s < e && t[s].isWhitespace()) s++
    while (e > s && t[e - 1].isWhitespace()) e--
    if (s >= e) return
    val v = t.subSequence(s, e).toString()
    when {
        (v.startsWith('"') && v.endsWith('"') && v.length > 1) || (v.startsWith('\'') && v.endsWith('\'') && v.length > 1) ->
            out.add(s, e, TokenKind.STRING)
        v.lowercase() in BOOLEANS -> out.add(s, e, TokenKind.KEYWORD)
        NUMBER.matches(v) -> out.add(s, e, TokenKind.NUMBER)
    }
}

private val BOOLEANS = setOf("true", "false", "yes", "no", "on", "off", "null", "~")
private val NUMBER = Regex("""[-+]?(0x[0-9a-fA-F_]+|[0-9][0-9_]*(\.[0-9_]+)?([eE][-+]?[0-9]+)?|\.inf|\.nan)""")

/** Start of a `#` comment on a line (at line start or after a space, outside quotes), or -1. */
private fun commentStart(t: CharSequence, from: Int, to: Int, marks: String = "#"): Int {
    var quote: Char? = null
    var i = from
    while (i < to) {
        val c = t[i]
        if (quote != null) {
            if (c == quote) quote = null
        } else if (c == '"' || c == '\'') {
            if (i == from || t[i - 1].isWhitespace() || t[i - 1] == ':' || t[i - 1] == '=' || t[i - 1] == '[' || t[i - 1] == ',') quote = c
        } else if (c in marks && (i == from || t[i - 1].isWhitespace())) {
            return i
        }
        i++
    }
    return -1
}

/** YAML: keys, comments, document markers, anchors and tags, scalar values. */
object YamlLexer : Lexer {
    override fun tokenize(text: CharSequence): List<Token> {
        val out = TokenSink()
        val t = text
        var lineStart = 0
        while (lineStart <= t.length) {
            val lineEnd = t.lineEnd(lineStart)
            line(t, lineStart, lineEnd, out)
            lineStart = lineEnd + 1
        }
        return out.tokens
    }

    private fun line(t: CharSequence, start: Int, end: Int, out: TokenSink) {
        if (t.startsWithAt("---", start) || t.startsWithAt("...", start)) {
            out.add(start, end, TokenKind.ANNOTATION)
            return
        }
        val comment = commentStart(t, start, end)
        val bodyEnd = if (comment >= 0) comment else end
        var i = start
        while (i < bodyEnd && (t[i] == ' ' || t[i] == '\t')) i++
        if (i + 1 < bodyEnd && t[i] == '-' && t[i + 1] == ' ') i += 2
        // key: value
        var colon = -1
        var j = i
        var quote: Char? = null
        while (j < bodyEnd) {
            val c = t[j]
            if (quote != null) { if (c == quote) quote = null } else if ((c == '"' || c == '\'') && j == i) quote = c
            else if (c == ':' && (j + 1 == bodyEnd || t[j + 1] == ' ' || t[j + 1] == '\t')) { colon = j; break }
            j++
        }
        var valueStart = i
        if (colon > i) {
            out.add(i, colon, TokenKind.KEY)
            valueStart = colon + 1
        }
        var v = valueStart
        while (v < bodyEnd && t[v] == ' ') v++
        if (v < bodyEnd && (t[v] == '&' || t[v] == '*' || t[v] == '!')) {
            var e = v + 1
            while (e < bodyEnd && !t[e].isWhitespace()) e++
            out.add(v, e, TokenKind.ANNOTATION)
            v = e
        }
        scalar(t, v, bodyEnd, out)
        if (comment >= 0) out.add(comment, end, TokenKind.COMMENT)
    }
}

/** INI, TOML, `.properties`, `.conf` and `.env`: sections, keys, comments, values. */
object IniLexer : Lexer {
    override fun tokenize(text: CharSequence): List<Token> {
        val out = TokenSink()
        val t = text
        var lineStart = 0
        while (lineStart <= t.length) {
            val lineEnd = t.lineEnd(lineStart)
            var i = lineStart
            while (i < lineEnd && (t[i] == ' ' || t[i] == '\t')) i++
            when {
                i >= lineEnd -> {}
                t[i] == ';' || t[i] == '#' || t[i] == '!' -> out.add(i, lineEnd, TokenKind.COMMENT)
                t[i] == '[' -> {
                    val close = (i until lineEnd).firstOrNull { t[it] == ']' }?.plus(1) ?: lineEnd
                    out.add(i, close, TokenKind.HEADING)
                    if (close < lineEnd) commentStart(t, close, lineEnd, "#;").takeIf { it >= 0 }?.let { out.add(it, lineEnd, TokenKind.COMMENT) }
                }
                else -> {
                    val sep = (i until lineEnd).firstOrNull { t[it] == '=' || t[it] == ':' }
                    if (sep == null) {
                        scalar(t, i, lineEnd, out)
                    } else {
                        var keyEnd = sep
                        while (keyEnd > i && t[keyEnd - 1].isWhitespace()) keyEnd--
                        out.add(i, keyEnd, TokenKind.KEY)
                        val comment = commentStart(t, sep + 1, lineEnd, "#;")
                        scalar(t, sep + 1, if (comment >= 0) comment else lineEnd, out)
                        if (comment >= 0) out.add(comment, lineEnd, TokenKind.COMMENT)
                    }
                }
            }
            lineStart = lineEnd + 1
        }
        return out.tokens
    }
}

/** Markdown: headings, code (fenced and inline), quotes, list markers, link targets, emphasis markers. */
object MarkdownLexer : Lexer {
    override fun tokenize(text: CharSequence): List<Token> {
        val out = TokenSink()
        val t = text
        var lineStart = 0
        var fence: String? = null
        var fenceStart = 0
        while (lineStart <= t.length) {
            val lineEnd = t.lineEnd(lineStart)
            var i = lineStart
            while (i < lineEnd && i - lineStart < 4 && t[i] == ' ') i++
            val marker = when {
                t.startsWithAt("```", i) -> "```"
                t.startsWithAt("~~~", i) -> "~~~"
                else -> null
            }
            if (fence != null) {
                if (marker == fence) {
                    out.add(fenceStart, lineEnd, TokenKind.STRING)
                    fence = null
                }
            } else if (marker != null) {
                fence = marker
                fenceStart = lineStart
            } else {
                line(t, lineStart, i, lineEnd, out)
            }
            lineStart = lineEnd + 1
        }
        if (fence != null) out.add(fenceStart, t.length, TokenKind.STRING)
        return out.tokens
    }

    private fun line(t: CharSequence, lineStart: Int, first: Int, end: Int, out: TokenSink) {
        var i = first
        if (i < end && t[i] == '#') {
            var j = i
            while (j < end && t[j] == '#') j++
            if (j - i <= 6 && (j == end || t[j] == ' ')) {
                out.add(lineStart, end, TokenKind.HEADING)
                return
            }
        }
        if (i < end && t[i] == '>') {
            out.add(i, end, TokenKind.COMMENT)
            return
        }
        // List markers: "- ", "* ", "+ ", "1. ".
        if (i + 1 < end && t[i] in "-*+" && t[i + 1] == ' ') {
            out.add(i, i + 1, TokenKind.KEYWORD)
            i += 2
        } else {
            var j = i
            while (j < end && t[j].isDigit()) j++
            if (j > i && j + 1 < end && (t[j] == '.' || t[j] == ')') && t[j + 1] == ' ') {
                out.add(i, j + 1, TokenKind.KEYWORD)
                i = j + 2
            }
        }
        inline(t, i, end, out)
    }

    private fun inline(t: CharSequence, from: Int, end: Int, out: TokenSink) {
        var i = from
        while (i < end) {
            val c = t[i]
            when {
                c == '\\' -> i += 2
                c == '`' -> {
                    val close = (i + 1 until end).firstOrNull { t[it] == '`' }
                    if (close == null) i++ else { out.add(i, close + 1, TokenKind.STRING); i = close + 1 }
                }
                c == ']' && i + 1 < end && t[i + 1] == '(' -> {
                    val close = (i + 2 until end).firstOrNull { t[it] == ')' } ?: (end - 1)
                    out.add(i + 1, close + 1, TokenKind.ATTRIBUTE)
                    i = close + 1
                }
                (c == '*' || c == '_') && i + 1 < end && t[i + 1] == c -> { out.add(i, i + 2, TokenKind.KEYWORD); i += 2 }
                else -> i++
            }
        }
    }
}
