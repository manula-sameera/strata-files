package dev.strata.files.ui.viewer

import androidx.compose.foundation.text.input.OutputTransformation
import androidx.compose.foundation.text.input.TextFieldBuffer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.strata.files.syntax.Token
import dev.strata.files.syntax.TokenKind
import dev.strata.files.ui.theme.LocalTypeTints
import dev.strata.files.vfs.FileCategory

/** Files longer than this are shown without colours: re-colouring would make typing lag. */
const val MAX_HIGHLIGHT_CHARS = 300_000

@Immutable
class SyntaxStyles(private val styles: Map<TokenKind, SpanStyle>) {
    operator fun get(kind: TokenKind): SpanStyle? = styles[kind]
}

/** Token colours from the theme's file-type tints, so they follow light/dark mode. */
@Composable
fun syntaxStyles(): SyntaxStyles {
    val tints = LocalTypeTints.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    return SyntaxStyles(
        mapOf(
            TokenKind.KEYWORD to SpanStyle(color = tints[FileCategory.FOLDER].content, fontWeight = FontWeight.Medium),
            TokenKind.TYPE to SpanStyle(color = tints[FileCategory.IMAGE].content),
            TokenKind.STRING to SpanStyle(color = tints[FileCategory.APK].content),
            TokenKind.NUMBER to SpanStyle(color = tints[FileCategory.AUDIO].content),
            TokenKind.COMMENT to SpanStyle(color = muted, fontStyle = FontStyle.Italic),
            TokenKind.ANNOTATION to SpanStyle(color = tints[FileCategory.ARCHIVE].content),
            TokenKind.TAG to SpanStyle(color = tints[FileCategory.VIDEO].content),
            TokenKind.ATTRIBUTE to SpanStyle(color = tints[FileCategory.IMAGE].content),
            TokenKind.KEY to SpanStyle(color = tints[FileCategory.FOLDER].content),
            TokenKind.HEADING to SpanStyle(color = tints[FileCategory.FOLDER].content, fontWeight = FontWeight.Bold),
        ),
    )
}

/**
 * Colours the editor text with [tokens]. Tokens come from a background pass over a slightly older text while the
 * user types, so spans past the end are clipped rather than trusted.
 */
class SyntaxTransformation(private val tokens: List<Token>, private val styles: SyntaxStyles) : OutputTransformation {
    override fun TextFieldBuffer.transformOutput() {
        val n = length
        for (t in tokens) {
            if (t.start >= n) break
            val style = styles[t.kind] ?: continue
            addStyle(style, t.start, minOf(t.end, n))
        }
    }

    override fun equals(other: Any?) = other is SyntaxTransformation && other.tokens === tokens && other.styles == styles
    override fun hashCode() = System.identityHashCode(tokens)
}
