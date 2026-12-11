package dev.strata.files.syntax

/** What a highlighted span is. The app maps each kind to a theme colour. */
enum class TokenKind { KEYWORD, TYPE, STRING, NUMBER, COMMENT, ANNOTATION, TAG, ATTRIBUTE, KEY, HEADING }

/** Characters [start] until [end] (exclusive) of the text are a [kind]. */
data class Token(val start: Int, val end: Int, val kind: TokenKind)

/** Turns text into highlighted spans in one pass. Spans are ordered and never overlap. */
fun interface Lexer {
    fun tokenize(text: CharSequence): List<Token>
}

/** Collects tokens, dropping empty ones. */
internal class TokenSink(private val base: Int = 0) {
    val tokens = ArrayList<Token>()
    fun add(start: Int, end: Int, kind: TokenKind) {
        if (end > start) tokens += Token(base + start, base + end, kind)
    }
}

internal fun CharSequence.startsWithAt(prefix: String, at: Int, ignoreCase: Boolean = false): Boolean =
    at + prefix.length <= length && regionMatches(at, prefix, 0, prefix.length, ignoreCase)

internal fun CharSequence.lineEnd(from: Int): Int {
    var i = from
    while (i < length && this[i] != '\n') i++
    return i
}

/** Index of [close] at or after [from], or the end of the text. Returns the index just past it. */
internal fun CharSequence.skipPast(close: String, from: Int): Int {
    var i = from
    while (i < length) {
        if (startsWithAt(close, i)) return i + close.length
        i++
    }
    return length
}

internal fun isWordStart(c: Char) = c == '_' || Character.isLetter(c)
internal fun isWordPart(c: Char) = c == '_' || Character.isLetterOrDigit(c)

/**
 * A number at [start]: decimal, hex/binary/octal with prefix, underscores, fraction, exponent and a letter suffix
 * (`10L`, `1.5f`, `12px`). Returns the end index.
 */
internal fun CharSequence.numberEnd(start: Int): Int {
    var i = start
    if (startsWithAt("0x", i, true) || startsWithAt("0b", i, true) || startsWithAt("0o", i, true)) {
        i += 2
        while (i < length && (this[i].isLetterOrDigit() || this[i] == '_')) i++
        return i
    }
    while (i < length && (this[i].isDigit() || this[i] == '_')) i++
    if (i + 1 < length && this[i] == '.' && this[i + 1].isDigit()) {
        i++
        while (i < length && (this[i].isDigit() || this[i] == '_')) i++
    }
    if (i < length && (this[i] == 'e' || this[i] == 'E')) {
        var j = i + 1
        if (j < length && (this[j] == '+' || this[j] == '-')) j++
        if (j < length && this[j].isDigit()) {
            i = j
            while (i < length && this[i].isDigit()) i++
        }
    }
    while (i < length && (this[i].isLetter() || this[i] == '%')) i++
    return i
}
