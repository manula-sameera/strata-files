package dev.strata.files.ui.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.TableChart
import dev.strata.files.syntax.Csv
import dev.strata.files.syntax.CsvTable
import dev.strata.files.syntax.Markdown
import dev.strata.files.syntax.MdBlock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.strata.files.app
import dev.strata.files.syntax.Languages
import dev.strata.files.syntax.Token
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

private const val MAX_EDIT_BYTES = 4L * 1024 * 1024

private class Loaded(val text: String, val readOnlyReason: String?)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextEditor(path: VfsPath, readOnly: Boolean, onBack: () -> Unit, onOpenHex: () -> Unit) {
    val c = LocalContext.current.app
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var loaded by remember { mutableStateOf<Loaded?>(null) }
    val editor = remember { TextFieldState() }
    var saved by remember { mutableStateOf("") }
    var wrap by remember { mutableStateOf(true) }
    var findOpen by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var confirmDiscard by remember { mutableStateOf(false) }
    val dirty = loaded?.readOnlyReason == null && !editor.text.contentEquals(saved)
    val language = remember(path) { Languages.forFileName(path.name) }
    val ext = path.name.substringAfterLast('.', "").lowercase()
    val markdown = ext == "md" || ext == "markdown"
    val csv = ext == "csv" || ext == "tsv" || ext == "tab"
    // Markdown opens as text with a Preview button; CSV opens as a table with an Edit as text button.
    var view by remember { mutableStateOf(!csv) }
    var tokens by remember { mutableStateOf<List<Token>>(emptyList()) }
    val styles = syntaxStyles()

    // Re-colour in the background shortly after typing stops; a new keystroke cancels the pass.
    LaunchedEffect(editor, language) {
        snapshotFlow { editor.text.toString() }.collectLatest { text ->
            if (language == null || text.length > MAX_HIGHLIGHT_CHARS) {
                tokens = emptyList()
                return@collectLatest
            }
            if (tokens.isNotEmpty()) delay(250)
            tokens = withContext(Dispatchers.Default) { language.lexer.tokenize(text) }
        }
    }

    LaunchedEffect(path) {
        loaded = withContext(Dispatchers.IO) {
            runCatching {
                val p = c.vfs.provider(path)
                val size = p.stat(path)?.size ?: 0
                if (size > MAX_EDIT_BYTES) {
                    Loaded("", "This file is ${size / 1024 / 1024} MB. Files over 4 MB open in the hex viewer.")
                } else {
                    val bytes = p.openInput(path).use { it.readBytes() }
                    decode(bytes).let { if (readOnly && it.readOnlyReason == null) Loaded(it.text, "Opened from another app: read-only copy") else it }
                }
            }.getOrElse { Loaded("", it.message ?: "Cannot read file") }
        }
        loaded?.let { l ->
            saved = l.text
            editor.edit {
                replace(0, length, l.text)
                selection = TextRange(0)
            }
            editor.undoState.clearHistory() // loading the file is not an edit to undo
        }
    }

    fun save() = scope.launch {
        val text = editor.text.toString()
        val r = withContext(Dispatchers.IO) { runCatching { c.vfs.provider(path).openOutput(path).use { it.write(text.toByteArray()) } } }
        r.onSuccess { saved = text; snackbar.showSnackbar("Saved") }.onFailure { snackbar.showSnackbar("Save failed: ${it.message}") }
    }

    fun findNext() {
        if (query.isEmpty()) return
        val text = editor.text
        val idx = text.indexOf(query, editor.selection.end, ignoreCase = true).takeIf { it >= 0 } ?: text.indexOf(query, 0, ignoreCase = true)
        if (idx >= 0) editor.edit { selection = TextRange(idx, idx + query.length) }
        else scope.launch { snackbar.showSnackbar("“$query” not found") }
    }

    BackHandler { if (dirty) confirmDiscard = true else onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { if (dirty) confirmDiscard = true else onBack() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    Column {
                        Text((if (dirty) "• " else "") + path.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        Text(listOfNotNull("${editor.text.count { it == '\n' } + 1} lines", language?.name ?: if (csv) "Table" else null).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                actions = {
                    if (markdown) IconButton(onClick = { view = !view }) {
                        Icon(if (view) Icons.Default.Visibility else Icons.Default.Edit, if (view) "Preview" else "Edit")
                    }
                    if (csv) IconButton(onClick = { view = !view }) {
                        Icon(if (view) Icons.Default.TableChart else Icons.Default.Edit, if (view) "Show as table" else "Edit as text")
                    }
                    IconButton(onClick = { findOpen = !findOpen }) { Icon(Icons.Default.Search, "Find") }
                    IconButton(onClick = { wrap = !wrap }) { Icon(Icons.AutoMirrored.Filled.WrapText, if (wrap) "Turn off wrap" else "Wrap lines") }
                    IconButton(onClick = { save() }, enabled = dirty) { Icon(Icons.Default.Save, "Save") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
            if (findOpen) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true, placeholder = { Text("Find") }, modifier = Modifier.weight(1f))
                    IconButton(onClick = ::findNext) { Icon(Icons.Default.KeyboardArrowDown, "Next match") }
                    IconButton(onClick = { findOpen = false }) { Icon(Icons.Default.Close, "Close find") }
                }
                HorizontalDivider(Modifier.padding(top = 8.dp))
            }
            val l = loaded
            when {
                l == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                l.readOnlyReason != null && l.text.isEmpty() -> Column(Modifier.padding(24.dp)) {
                    Text(l.readOnlyReason)
                    TextButton(onClick = onOpenHex) { Text("Open in hex viewer") }
                }
                !view && markdown -> {
                    val blocks by produceState<List<MdBlock>?>(null) {
                        val text = editor.text.toString()
                        value = withContext(Dispatchers.Default) { Markdown.parse(text) }
                    }
                    blocks?.let { MarkdownPreview(it, Modifier.fillMaxSize()) }
                }
                !view && csv -> {
                    val table by produceState<CsvTable?>(null) {
                        val text = editor.text.toString()
                        value = withContext(Dispatchers.Default) { Csv.parse(text, Csv.sniff(text, path.name), maxRows = MAX_TABLE_ROWS) }
                    }
                    table?.let { CsvTableView(it, Modifier.fillMaxSize()) }
                }
                else -> {
                    val scroll = Modifier.verticalScroll(rememberScrollState()).let { if (wrap) it else it.horizontalScroll(rememberScrollState()) }
                    Box(Modifier.fillMaxSize().then(scroll).padding(12.dp)) {
                        BasicTextField(
                            state = editor,
                            readOnly = l.readOnlyReason != null,
                            outputTransformation = remember(tokens, styles) { SyntaxTransformation(tokens, styles) },
                            textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface, lineHeight = 20.sp),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = if (wrap) Modifier.fillMaxWidth() else Modifier.widthIn(min = 2000.dp),
                        )
                    }
                }
            }
        }
    }

    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Unsaved changes") },
            text = { Text("Save changes to ${path.name}?") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; save(); onBack() }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false; onBack() }) { Text("Discard") } },
        )
    }
}

/** UTF-8 (with or without BOM); falls back to Latin-1 read-only so bytes are never silently mangled on save. */
private fun decode(bytes: ByteArray): Loaded {
    val body = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) bytes.copyOfRange(3, bytes.size) else bytes
    return try {
        val text = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(body)).toString()
        Loaded(text, null)
    } catch (e: CharacterCodingException) {
        Loaded(String(body, Charsets.ISO_8859_1), "Not UTF-8 text: opened read-only")
    }
}

/** Rows the table view shows at most; the text view still has the whole file. */
private const val MAX_TABLE_ROWS = 50_000
