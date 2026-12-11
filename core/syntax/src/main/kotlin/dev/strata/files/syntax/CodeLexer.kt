package dev.strata.files.syntax

/**
 * A quoted literal. [shortOnly] is for character literals that share their quote with something else
 * (Rust lifetimes `'a`): the quote only starts a literal when it closes within a few characters on the same line.
 */
data class StringRule(
    val open: String,
    val close: String = open,
    val escape: Char? = '\\',
    val multiline: Boolean = false,
    val shortOnly: Boolean = false,
)

/** How a C-like, script or query language looks; [CodeLexer] scans it. */
data class CodeSpec(
    val keywords: Set<String>,
    val types: Set<String> = emptySet(),
    val literals: Set<String> = setOf("true", "false", "null"),
    val lineComments: List<String> = listOf("//"),
    val blockComments: List<Pair<String, String>> = listOf("/*" to "*/"),
    val strings: List<StringRule> = listOf(StringRule("\""), StringRule("'")),
    /** `@Annotation`, `@decorator`, `@media`. */
    val annotationPrefix: Char? = null,
    /** `#include` and friends: `#` first on a line runs to the end of it. */
    val preprocessor: Boolean = false,
    val ignoreCase: Boolean = false,
    /** Shell and PHP: `$name` and `${...}` are variables. */
    val variables: Boolean = false,
    /** Words starting with a capital letter (and not all capitals) are types. */
    val capitalizedTypes: Boolean = false,
    /** CSS: inside braces, `name:` is a property and `#abc` a colour. */
    val css: Boolean = false,
)

class CodeLexer(private val spec: CodeSpec) : Lexer {
    private val keywords = if (spec.ignoreCase) spec.keywords.map { it.lowercase() }.toSet() else spec.keywords
    private val literals = if (spec.ignoreCase) spec.literals.map { it.lowercase() }.toSet() else spec.literals
    // Longest delimiters first, so `"""` wins over `"`.
    private val strings = spec.strings.sortedByDescending { it.open.length }
    private val blocks = spec.blockComments.sortedByDescending { it.first.length }

    override fun tokenize(text: CharSequence): List<Token> = TokenSink().also { scan(text, 0, text.length, it) }.tokens

    /** Scans text[from, to) into [out]. Used directly by markup lexers for embedded scripts and styles. */
    internal fun scan(text: CharSequence, from: Int, to: Int, out: TokenSink) {
        val t = if (to == text.length) text else text.subSequence(0, to)
        var i = from
        var lineStart = true
        var depth = 0
        while (i < t.length) {
            val c = t[i]
            if (c == '\n') { i++; lineStart = true; continue }
            if (c == ' ' || c == '\t' || c == '\r') { i++; continue }
            val atLineStart = lineStart
            lineStart = false

            if (spec.preprocessor && atLineStart && c == '#') {
                val end = t.lineEnd(i)
                out.add(i, end, TokenKind.ANNOTATION)
                i = end
                continue
            }
            val line = spec.lineComments.firstOrNull { t.startsWithAt(it, i) && (it != "#" || i == 0 || t[i - 1].isWhitespace()) }
            if (line != null) {
                val end = t.lineEnd(i)
                out.add(i, end, TokenKind.COMMENT)
                i = end
                continue
            }
            val block = blocks.firstOrNull { t.startsWithAt(it.first, i) }
            if (block != null) {
                val end = t.skipPast(block.second, i + block.first.length)
                out.add(i, end, TokenKind.COMMENT)
                i = end
                continue
            }
            val str = strings.firstOrNull { t.startsWithAt(it.open, i) }
            if (str != null) {
                val end = stringEnd(t, i, str)
                if (end > 0) {
                    out.add(i, end, TokenKind.STRING)
                    i = end
                    continue
                }
            }
            if (spec.css && depth > 0 && c == '#' && i + 1 < t.length && t[i + 1].isLetterOrDigit()) {
                var j = i + 1
                while (j < t.length && t[j].isLetterOrDigit()) j++
                out.add(i, j, TokenKind.NUMBER)
                i = j
                continue
            }
            if (c.isDigit() || (c == '.' && i + 1 < t.length && t[i + 1].isDigit() && (i == 0 || !isWordPart(t[i - 1])))) {
                val end = t.numberEnd(i)
                out.add(i, end, TokenKind.NUMBER)
                i = end
                continue
            }
            if (spec.variables && c == '$' && i + 1 < t.length) {
                val end = variableEnd(t, i)
                if (end > i + 1) {
                    out.add(i, end, TokenKind.TYPE)
                    i = end
                    continue
                }
            }
            if (spec.annotationPrefix == c && i + 1 < t.length && isWordStart(t[i + 1])) {
                var j = i + 1
                while (j < t.length && (isWordPart(t[j]) || t[j] == '.' || t[j] == '-')) j++
                out.add(i, j, TokenKind.ANNOTATION)
                i = j
                continue
            }
            if (isWordStart(c) || (spec.css && c == '-' && i + 1 < t.length && isWordStart(t[i + 1]))) {
                var j = i + 1
                while (j < t.length && (isWordPart(t[j]) || (spec.css && t[j] == '-'))) j++
                classify(t, i, j, depth, out)
                i = j
                continue
            }
            if (c == '{') depth++ else if (c == '}') depth = (depth - 1).coerceAtLeast(0)
            i++
        }
    }

    private fun classify(t: CharSequence, start: Int, end: Int, depth: Int, out: TokenSink) {
        val word = t.subSequence(start, end).toString()
        val key = if (spec.ignoreCase) word.lowercase() else word
        when {
            spec.css && depth > 0 && nextNonSpace(t, end) == ':' && !opensBlock(t, end) -> out.add(start, end, TokenKind.KEY)
            key in keywords -> out.add(start, end, TokenKind.KEYWORD)
            key in literals -> out.add(start, end, TokenKind.KEYWORD)
            word in spec.types -> out.add(start, end, TokenKind.TYPE)
            spec.capitalizedTypes && word[0].isUpperCase() && word.any { it.isLowerCase() } -> out.add(start, end, TokenKind.TYPE)
        }
    }

    /** CSS: `a:hover {` is a selector, `color: red;` a property. */
    private fun opensBlock(t: CharSequence, from: Int): Boolean {
        var i = from
        while (i < t.length) {
            when (t[i]) {
                '{' -> return true
                ';', '}' -> return false
            }
            i++
        }
        return false
    }

    private fun nextNonSpace(t: CharSequence, from: Int): Char? {
        var i = from
        while (i < t.length && (t[i] == ' ' || t[i] == '\t')) i++
        return if (i < t.length) t[i] else null
    }

    /** End of a string starting at [start], or -1 when [rule] is short-only and this is not a short literal. */
    private fun stringEnd(t: CharSequence, start: Int, rule: StringRule): Int {
        var i = start + rule.open.length
        if (rule.shortOnly) {
            // One character ('a', '😀') or one escape ('\n', '\u{1F600}'), else it is not a literal.
            if (i >= t.length) return -1
            val body = when {
                t[i] == rule.escape -> (i + 1 until minOf(t.length, i + 12)).firstOrNull { t.startsWithAt(rule.close, it) }?.minus(i) ?: return -1
                Character.isHighSurrogate(t[i]) -> 2
                else -> 1
            }
            return if (t.startsWithAt(rule.close, i + body)) i + body + rule.close.length else -1
        }
        val limit = t.length
        while (i < limit) {
            val ch = t[i]
            if (rule.escape != null && ch == rule.escape && i + 1 < t.length) { i += 2; continue }
            if (t.startsWithAt(rule.close, i)) return i + rule.close.length
            if (ch == '\n' && !rule.multiline) return i
            i++
        }
        return limit
    }

    private fun variableEnd(t: CharSequence, start: Int): Int {
        var i = start + 1
        if (t[i] == '{') {
            val close = t.indexOf('}', i)
            val lineEnd = t.lineEnd(i)
            return if (close in 0 until lineEnd) close + 1 else start + 1
        }
        if (t[i].isDigit() || t[i] in "@#?*$!-") return i + 1
        while (i < t.length && isWordPart(t[i])) i++
        return i
    }
}
