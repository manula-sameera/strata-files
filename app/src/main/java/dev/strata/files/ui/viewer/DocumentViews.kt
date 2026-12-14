package dev.strata.files.ui.viewer

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.strata.files.syntax.CsvTable
import dev.strata.files.syntax.MdBlock
import dev.strata.files.syntax.MdRun

/** Rendered Markdown for the text editor's preview. Links open in the browser; nothing else is fetched. */
@Composable
fun MarkdownPreview(blocks: List<MdBlock>, modifier: Modifier = Modifier) {
    SelectionContainer(modifier) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            itemsIndexed(blocks) { _, b -> MdBlockView(b) }
        }
    }
}

@Composable
private fun MdBlockView(b: MdBlock) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    when (b) {
        is MdBlock.Heading -> Text(
            runs(b.runs),
            style = when (b.level) { 1 -> type.headlineMedium; 2 -> type.headlineSmall; 3 -> type.titleLarge; 4 -> type.titleMedium; else -> type.titleSmall },
            fontWeight = FontWeight.SemiBold,
        )
        is MdBlock.Paragraph -> Text(runs(b.runs), style = type.bodyLarge)
        is MdBlock.Quote -> Row(Modifier.height(IntrinsicSize.Min)) {
            Box(Modifier.width(4.dp).fillMaxHeight().background(colors.outlineVariant, RoundedCornerShape(2.dp)))
            Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { b.blocks.forEach { MdBlockView(it) } }
        }
        is MdBlock.ListBlock -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            var n = b.start
            b.items.forEach { item ->
                val bullet = when {
                    item.checked == true -> "☑"
                    item.checked == false -> "☐"
                    b.ordered && item.depth == 0 -> "${n++}."
                    else -> if (item.depth == 0) "•" else "◦"
                }
                Row(Modifier.padding(start = (item.depth * 16).dp)) {
                    Text(bullet, Modifier.widthIn(min = 24.dp), style = type.bodyLarge, color = colors.onSurfaceVariant)
                    Text(runs(item.runs), style = type.bodyLarge)
                }
            }
        }
        is MdBlock.Code -> Surface(shape = RoundedCornerShape(12.dp), color = colors.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
            Text(
                b.text, Modifier.horizontalScroll(rememberScrollState()).padding(12.dp),
                fontFamily = FontFamily.Monospace, style = type.bodyMedium, softWrap = false,
            )
        }
        is MdBlock.Table -> Column(Modifier.horizontalScroll(rememberScrollState()).border(1.dp, colors.outlineVariant, RoundedCornerShape(8.dp))) {
            val widths = (listOf(b.header) + b.rows).maxOf { it.size }
            listOf(b.header).plus(b.rows).forEachIndexed { r, row ->
                Row(Modifier.background(if (r == 0) colors.surfaceContainerHigh else Color.Transparent)) {
                    for (c in 0 until widths) {
                        Text(
                            runs(row.getOrNull(c).orEmpty()), Modifier.width(140.dp).padding(8.dp),
                            style = type.bodyMedium, fontWeight = if (r == 0) FontWeight.SemiBold else null,
                        )
                    }
                }
                if (r < b.rows.size) HorizontalDivider()
            }
        }
        MdBlock.Rule -> HorizontalDivider(Modifier.padding(vertical = 4.dp))
    }
}

@Composable
private fun runs(runs: List<MdRun>): AnnotatedString {
    val colors = MaterialTheme.colorScheme
    return remember(runs, colors) {
        buildAnnotatedString {
            for (r in runs) {
                val style = SpanStyle(
                    fontWeight = if (r.bold) FontWeight.Bold else null,
                    fontStyle = if (r.italic) FontStyle.Italic else null,
                    fontFamily = if (r.code) FontFamily.Monospace else null,
                    background = if (r.code) colors.surfaceContainerHigh else Color.Unspecified,
                    textDecoration = if (r.strike) TextDecoration.LineThrough else null,
                )
                val link = r.link?.takeIf { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("mailto:") }
                if (link != null) {
                    withLink(LinkAnnotation.Url(link, TextLinkStyles(SpanStyle(color = colors.primary, textDecoration = TextDecoration.Underline)))) {
                        withStyle(style) { append(r.text) }
                    }
                } else {
                    withStyle(style) { append(r.text) }
                }
            }
        }
    }
}

/** The CSV/TSV table view (design canvas: "CSV table viewer"): row numbers, an optional header row, scrolling both ways. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun CsvTableView(table: CsvTable, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    var header by remember { mutableStateOf(true) }
    val widths: List<Dp> = remember(table) {
        // Width from the longest of the first 200 values in each column, within 64–280 dp.
        (0 until table.columns).map { c ->
            val longest = table.rows.take(200).maxOfOrNull { it.getOrNull(c)?.lineSequence()?.firstOrNull()?.length ?: 0 } ?: 0
            (longest * 8 + 24).coerceIn(64, 280).dp
        }
    }
    val numberWidth = ((table.rows.size.toString().length * 9) + 20).dp
    val hScroll = rememberScrollState()
    Column(modifier) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = header, onClick = { header = !header }, label = { Text("First row is a header") })
        }
        Surface(shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerLowest, modifier = Modifier.padding(horizontal = 12.dp).fillMaxSize()) {
            val body = if (header) table.rows.drop(1) else table.rows
            LazyColumn(Modifier.fillMaxSize()) {
                if (header && table.rows.isNotEmpty()) {
                    stickyHeader {
                        CsvRow(null, table.rows[0], widths, numberWidth, hScroll, bold = true, background = colors.surfaceContainerHigh)
                    }
                }
                itemsIndexed(body) { i, row ->
                    CsvRow(i + 1, row, widths, numberWidth, hScroll, bold = false, background = Color.Transparent)
                    HorizontalDivider(color = colors.surfaceContainerHigh)
                }
                if (table.truncated) item {
                    Text("Showing the first ${table.rows.size} rows", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun CsvRow(n: Int?, row: List<String>, widths: List<Dp>, numberWidth: Dp, scroll: androidx.compose.foundation.ScrollState, bold: Boolean, background: Color) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(background)) {
        Text(
            n?.toString() ?: "#", Modifier.width(numberWidth).padding(horizontal = 8.dp, vertical = 10.dp),
            style = MaterialTheme.typography.bodySmall, color = colors.outline, maxLines = 1,
        )
        Row(Modifier.horizontalScroll(scroll)) {
            widths.forEachIndexed { c, w ->
                Text(
                    row.getOrNull(c).orEmpty().replace('\n', ' '), Modifier.width(w).padding(horizontal = 8.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodyMedium, fontWeight = if (bold) FontWeight.SemiBold else null,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
