package dev.strata.files.ui.viewer

import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import dev.strata.files.office.OfficeBlock
import dev.strata.files.office.OfficeDocument
import dev.strata.files.office.OfficeKind
import dev.strata.files.office.OfficeReader
import dev.strata.files.office.OfficeSection
import dev.strata.files.syntax.CsvTable
import dev.strata.files.util.FileOpener
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Built-in reader for Word, Excel and PowerPoint files (and their OpenDocument cousins): the text with headings,
 * bold / italic, lists and tables; spreadsheets one sheet per tab; presentations slide by slide. It shows the
 * content, not the page layout, so "Open in another app" stays one tap away for the full rendering.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfficeViewer(path: VfsPath, title: String = path.name, onBack: () -> Unit) {
    val context = LocalContext.current
    val loaded by produceState<Result<OfficeDocument>?>(null, path) {
        value = withContext(Dispatchers.IO) { runCatching { OfficeReader.read(File(path.path), title) } }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    Column {
                        Text(title, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        loaded?.getOrNull()?.let { d ->
                            Text(summary(d), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { FileOpener.share(context, listOf(path)) }) { Icon(Icons.Default.Share, "Share") }
                    IconButton(onClick = { FileOpener.open(context, path, chooser = true) }) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, "Open in another app")
                    }
                },
            )
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            val result = loaded
            val doc = result?.getOrNull()
            when {
                result == null -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                doc == null -> Text(
                    result.exceptionOrNull()?.message ?: "Can't open this document",
                    Modifier.align(Alignment.Center).padding(32.dp),
                    style = MaterialTheme.typography.bodyLarge,
                )
                doc.kind == OfficeKind.SPREADSHEET -> Sheets(doc)
                else -> Pages(doc)
            }
        }
    }
}

private fun summary(d: OfficeDocument): String = when (d.kind) {
    OfficeKind.TEXT -> "Text view · layout and pictures not shown"
    OfficeKind.SPREADSHEET -> "${d.sections.size} sheet${if (d.sections.size == 1) "" else "s"} · values only"
    OfficeKind.PRESENTATION -> "${d.sections.size} slide${if (d.sections.size == 1) "" else "s"} · text only"
}

/** A text document on one page-like sheet, or a presentation as one card per slide. */
@Composable
private fun Pages(doc: OfficeDocument) {
    val colors = MaterialTheme.colorScheme
    SelectionContainer {
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (doc.kind == OfficeKind.TEXT) {
                // Block by block, so a long document composes only what is on screen.
                val blocks = doc.sections.firstOrNull()?.blocks.orEmpty()
                if (blocks.isEmpty()) item { Text("This document is empty", color = colors.onSurfaceVariant, modifier = Modifier.padding(8.dp)) }
                items(blocks.size) { i -> Box(Modifier.padding(horizontal = 8.dp)) { Block(blocks[i]) } }
            } else {
                items(doc.sections.size) { i ->
                    val section = doc.sections[i]
                    Surface(shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerLowest, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            section.title?.let { Text(it, style = MaterialTheme.typography.labelLarge, color = colors.primary) }
                            if (section.blocks.isEmpty()) {
                                Text("No text on this slide", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                            }
                            section.blocks.forEach { Block(it) }
                        }
                    }
                }
            }
            if (doc.truncated) item { Truncated() }
        }
    }
}

/** One tab per sheet, each in the CSV table view. */
@Composable
private fun Sheets(doc: OfficeDocument) {
    var selected by remember { mutableIntStateOf(0) }
    val sheets: List<OfficeSection> = doc.sections
    if (sheets.isEmpty()) {
        Box(Modifier.fillMaxSize()) { Text("This workbook has no sheets", Modifier.align(Alignment.Center)) }
        return
    }
    Column(Modifier.fillMaxSize()) {
        if (sheets.size > 1) {
            PrimaryScrollableTabRow(selectedTabIndex = selected.coerceAtMost(sheets.size - 1), edgePadding = 12.dp) {
                sheets.forEachIndexed { i, s ->
                    Tab(selected = i == selected, onClick = { selected = i }, text = { Text(s.title ?: "Sheet ${i + 1}", maxLines = 1) })
                }
            }
        }
        val sheet = sheets[selected.coerceAtMost(sheets.size - 1)]
        val rows = sheet.blocks.filterIsInstance<OfficeBlock.Table>().flatMap { it.rows }
        if (rows.isEmpty()) {
            Box(Modifier.fillMaxSize()) {
                Text("This sheet is empty", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            val table = remember(sheet) { CsvTable(rows, ',', truncated = doc.truncated) }
            CsvTableView(table, Modifier.fillMaxSize().padding(bottom = 12.dp))
        }
    }
}

@Composable
private fun Block(block: OfficeBlock) {
    when (block) {
        is OfficeBlock.Paragraph -> Paragraph(block)
        is OfficeBlock.Table -> Table(block)
    }
}

@Composable
private fun Paragraph(p: OfficeBlock.Paragraph) {
    if (p.runs.isEmpty() && p.heading == 0) return
    val type = MaterialTheme.typography
    val style: TextStyle = when (p.heading) {
        0 -> type.bodyLarge
        1 -> type.headlineSmall
        2 -> type.titleLarge
        3 -> type.titleMedium
        else -> type.titleSmall
    }
    val text = runs(p)
    if (p.bullet) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("•", style = style, color = MaterialTheme.colorScheme.primary)
            Text(text, style = style)
        }
    } else {
        Text(text, style = style, fontWeight = if (p.heading > 0) FontWeight.SemiBold else null)
    }
}

private fun runs(p: OfficeBlock.Paragraph): AnnotatedString = buildAnnotatedString {
    p.runs.forEach { r ->
        val style = SpanStyle(
            fontWeight = if (r.bold) FontWeight.Bold else null,
            fontStyle = if (r.italic) FontStyle.Italic else null,
            textDecoration = if (r.underline) TextDecoration.Underline else null,
        )
        withStyle(style) { append(r.text) }
    }
}

/** A table inside a document or slide: a bordered grid that scrolls sideways when wide. */
@Composable
private fun Table(t: OfficeBlock.Table) {
    if (t.rows.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    // One width per column (from its longest value), so the cells line up from row to row.
    val widths = remember(t) {
        (0 until t.columns).map { c ->
            val longest = t.rows.take(200).maxOfOrNull { it.getOrNull(c)?.lineSequence()?.maxOfOrNull(String::length) ?: 0 } ?: 0
            (longest * 8 + 24).coerceIn(72, 240).dp
        }
    }
    Box(Modifier.horizontalScroll(rememberScrollState())) {
        Column(Modifier.border(1.dp, colors.outlineVariant, shape)) {
            t.rows.forEachIndexed { r, row ->
                Row(Modifier.height(IntrinsicSize.Min)) {
                    widths.forEachIndexed { c, w ->
                        Text(
                            row.getOrNull(c).orEmpty(),
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (r == 0) FontWeight.SemiBold else null,
                            modifier = Modifier
                                .width(w)
                                .fillMaxHeight()
                                .border(0.5.dp, colors.outlineVariant)
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Truncated() {
    Text(
        "This document is long: only the first part is shown. Open it in another app to see the rest.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(16.dp),
    )
}
