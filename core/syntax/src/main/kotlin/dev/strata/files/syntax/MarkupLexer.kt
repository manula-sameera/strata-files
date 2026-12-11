package dev.strata.files.syntax

/**
 * XML and HTML: tags, attributes and their values, comments, CDATA, entities, declarations. With [html],
 * `<script>` and `<style>` bodies are highlighted as JavaScript and CSS.
 */
class MarkupLexer(private val html: Boolean) : Lexer {
    override fun tokenize(text: CharSequence): List<Token> {
        val out = TokenSink()
        var i = 0
        val t = text
        while (i < t.length) {
            val c = t[i]
            when {
                t.startsWithAt("<!--", i) -> i = add(out, i, t.skipPast("-->", i + 4), TokenKind.COMMENT)
                t.startsWithAt("<![CDATA[", i) -> i = add(out, i, t.skipPast("]]>", i + 9), TokenKind.STRING)
                t.startsWithAt("<?", i) -> i = add(out, i, t.skipPast("?>", i + 2), TokenKind.ANNOTATION)
                t.startsWithAt("<!", i) -> i = add(out, i, t.skipPast(">", i + 2), TokenKind.ANNOTATION)
                c == '<' && i + 1 < t.length && (isWordStart(t[i + 1]) || t[i + 1] == '/') -> i = tag(t, i, out)
                c == '&' -> {
                    var j = i + 1
                    while (j < t.length && j - i < 12 && (t[j].isLetterOrDigit() || t[j] == '#')) j++
                    if (j < t.length && t[j] == ';' && j > i + 1) i = add(out, i, j + 1, TokenKind.NUMBER) else i++
                }
                else -> i++
            }
        }
        return out.tokens
    }

    private fun add(out: TokenSink, start: Int, end: Int, kind: TokenKind): Int {
        out.add(start, end, kind)
        return end
    }

    /** A start or end tag from its `<`; returns the index after it (and after an embedded script/style body). */
    private fun tag(t: CharSequence, start: Int, out: TokenSink): Int {
        var i = start + 1
        val closing = t[i] == '/'
        if (closing) i++
        val nameStart = i
        while (i < t.length && (isWordPart(t[i]) || t[i] in ":-.")) i++
        val name = t.subSequence(nameStart, i).toString().lowercase()
        out.add(start, i, TokenKind.TAG)
        while (i < t.length) {
            val c = t[i]
            when {
                c == '>' -> { out.add(i, i + 1, TokenKind.TAG); i++; break }
                c == '/' && i + 1 < t.length && t[i + 1] == '>' -> { out.add(i, i + 2, TokenKind.TAG); i += 2; return i }
                c == '"' || c == '\'' -> {
                    val close = t.indexOf(c, i + 1).let { if (it < 0) t.length else it + 1 }
                    out.add(i, close, TokenKind.STRING)
                    i = close
                }
                c == '=' -> {
                    i++
                    // Unquoted attribute value.
                    if (i < t.length && t[i] != '"' && t[i] != '\'' && !t[i].isWhitespace() && t[i] != '>') {
                        val s = i
                        while (i < t.length && !t[i].isWhitespace() && t[i] != '>') i++
                        out.add(s, i, TokenKind.STRING)
                    }
                }
                isWordStart(c) -> {
                    val s = i
                    while (i < t.length && (isWordPart(t[i]) || t[i] in ":-.")) i++
                    out.add(s, i, TokenKind.ATTRIBUTE)
                }
                c == '<' -> return i // broken tag: let the main loop take over
                else -> i++
            }
        }
        if (html && !closing && (name == "script" || name == "style")) {
            val end = indexOfIgnoreCase(t, "</$name", i)
            val lexer = if (name == "script") Languages.JAVASCRIPT_LEXER else Languages.CSS_LEXER
            lexer.scan(t, i, end, out)
            return end
        }
        return i
    }

    private fun indexOfIgnoreCase(t: CharSequence, s: String, from: Int): Int {
        var i = from
        while (i < t.length) {
            if (t.startsWithAt(s, i, ignoreCase = true)) return i
            i++
        }
        return t.length
    }
}
