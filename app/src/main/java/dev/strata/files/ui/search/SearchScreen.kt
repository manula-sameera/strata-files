package dev.strata.files.ui.search

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.strata.files.app
import dev.strata.files.ui.components.SimpleEntryRow
import dev.strata.files.ui.components.entryMeta
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.SearchQuery
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first

private val filters = listOf(
    "Images" to FileCategory.IMAGE, "Videos" to FileCategory.VIDEO, "Audio" to FileCategory.AUDIO,
    "Documents" to FileCategory.DOCUMENT, "PDF" to FileCategory.PDF, "Archives" to FileCategory.ARCHIVE,
    "APKs" to FileCategory.APK, "Text" to FileCategory.TEXT,
)

private val sizeFilters: List<Pair<String, Long>> = listOf("> 10 MB" to (10L shl 20), "> 100 MB" to (100L shl 20), "> 1 GB" to (1L shl 30))

@Composable
fun SearchScreen(
    root: VfsPath,
    onBack: () -> Unit,
    onOpenFolder: (VfsPath) -> Unit,
    onOpenFile: (VfsEntry) -> Unit,
    initialCategories: Set<FileCategory> = emptySet(),
) {
    val context = LocalContext.current
    val search = context.app.search
    var text by remember { mutableStateOf("") }
    var categories by remember { mutableStateOf(initialCategories) }
    var minSize by remember { mutableStateOf<Long?>(null) }
    var running by remember { mutableStateOf(false) }
    val results = remember { mutableStateListOf<VfsEntry>() }
    val focus = remember { FocusRequester() }

    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(text, categories, minSize) {
        results.clear()
        if (text.isBlank() && categories.isEmpty() && minSize == null) return@LaunchedEffect
        delay(250) // debounce typing
        running = true
        try {
            // Items on the Hidden list (Tools › Hidden), and everything inside a hidden folder, stay out of results.
            val hidden = context.app.settings.settings.first().hiddenPaths.toSet()
            search.search(root, SearchQuery(text = text.trim(), categories = categories, minSize = minSize))
                .filter { e -> hidden.isEmpty() || generateSequence(e.path) { it.parent }.none { it.toString() in hidden } }
                .flowOn(Dispatchers.IO)
                .collect { if (results.size < 2000) results.add(it) }
        } finally {
            running = false
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainer, modifier = Modifier.padding(16.dp).fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                TextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text("Search in ${root.name} (use * and ?)") },
                    singleLine = true,
                    modifier = Modifier.weight(1f).focusRequester(focus),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
                if (text.isNotEmpty()) IconButton(onClick = { text = "" }) { Icon(Icons.Default.Close, "Clear") }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            filters.forEach { (label, cat) ->
                FilterChip(selected = cat in categories, onClick = { categories = if (cat in categories) categories - cat else categories + cat }, label = { Text(label) })
            }
            sizeFilters.forEach { (label, bytes) ->
                FilterChip(selected = minSize == bytes, onClick = { minSize = if (minSize == bytes) null else bytes }, label = { Text(label) })
            }
        }
        Box(Modifier.fillMaxWidth().padding(top = 8.dp)) {
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        Text(
            if (running) "Searching… ${results.size} found" else "${results.size} results",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
        )
        LazyColumn(contentPadding = PaddingValues(bottom = 24.dp)) {
            items(results, key = { it.path.toString() }) { e ->
                SimpleEntryRow(
                    entry = e,
                    subtitle = "${context.entryMeta(e)} · ${e.path.parent?.path.orEmpty()}",
                    onClick = { if (e.isDirectory) onOpenFolder(e.path) else onOpenFile(e) },
                )
            }
        }
    }
}
