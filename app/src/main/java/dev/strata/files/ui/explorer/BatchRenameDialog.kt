package dev.strata.files.ui.explorer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.strata.files.rename.BatchRename
import dev.strata.files.rename.ExtensionRule
import dev.strata.files.rename.NameCase
import dev.strata.files.rename.RenameItem
import dev.strata.files.rename.RenamePlan
import dev.strata.files.rename.RenamePreview
import dev.strata.files.rename.RenameRuleException
import dev.strata.files.rename.RenameRules
import dev.strata.files.rename.RenameStatus
import dev.strata.files.tasks.dateTaken
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val TOKENS = listOf("{name}", "{n}", "{n:3}", "{date}", "{taken}", "{ext}", "{parent}")

private enum class ExtChoice(val label: String) { KEEP("Keep"), LOWER("Lowercase"), REMOVE("Remove"), REPLACE("Change to…") }

/**
 * Batch rename (design canvas: "Batch rename"): a pattern with fields, find and replace, case and extension, with a
 * live before → after preview. Nothing is renamed until [onRename], which gets only the plans that are ready.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BatchRenameDialog(
    entries: List<VfsEntry>,
    vfs: Vfs,
    onDismiss: () -> Unit,
    onRename: (List<RenamePlan>) -> Unit,
) {
    var template by remember { mutableStateOf(TextFieldValue("{name}", TextRange(6))) }
    var find by remember { mutableStateOf("") }
    var replace by remember { mutableStateOf("") }
    var regex by remember { mutableStateOf(false) }
    var matchCase by remember { mutableStateOf(false) }
    var case by remember { mutableStateOf(NameCase.KEEP) }
    var ext by remember { mutableStateOf(ExtChoice.KEEP) }
    var newExt by remember { mutableStateOf("") }
    var start by remember { mutableStateOf("1") }
    var step by remember { mutableStateOf("1") }
    var findOpen by remember { mutableStateOf(false) }

    // Names already in each folder, so clashes with files outside the selection show up in the preview.
    var siblings by remember { mutableStateOf<Map<VfsPath, Collection<String>>>(emptyMap()) }
    LaunchedEffect(entries) {
        siblings = withContext(Dispatchers.IO) {
            entries.mapNotNull { it.path.parent }.distinct().associateWith { dir ->
                runCatching { vfs.provider(dir).list(dir).map { it.name } }.getOrDefault(emptyList())
            }
        }
    }
    // Dates taken are read only once a pattern uses them: EXIF reads cost a file open each.
    val wantsTaken = "{taken" in template.text
    var taken by remember { mutableStateOf<Map<VfsPath, Long>?>(null) }
    LaunchedEffect(wantsTaken) {
        if (wantsTaken && taken == null) {
            taken = withContext(Dispatchers.IO) { entries.mapNotNull { e -> dateTaken(e)?.let { e.path to it } }.toMap() }
        }
    }

    val rules = RenameRules(
        template = template.text,
        find = find,
        replace = replace,
        regex = regex,
        ignoreCase = !matchCase,
        case = case,
        extension = when (ext) {
            ExtChoice.KEEP -> ExtensionRule.Keep
            ExtChoice.LOWER -> ExtensionRule.Lowercase
            ExtChoice.REMOVE -> ExtensionRule.Remove
            ExtChoice.REPLACE -> ExtensionRule.Replace(newExt)
        },
        counterStart = start.toLongOrNull() ?: 1,
        counterStep = step.toLongOrNull() ?: 1,
    )
    val items = remember(entries, taken) { entries.map { RenameItem(it, taken?.get(it.path)) } }
    val result: Result<RenamePreview> = remember(items, rules, siblings) {
        try {
            Result.success(BatchRename.preview(items, rules, siblings))
        } catch (e: RenameRuleException) {
            Result.failure(e)
        }
    }
    val preview = result.getOrNull()
    val ready = preview?.ready.orEmpty()
    val folder = entries.firstOrNull()?.path?.parent
    val oneFolder = entries.all { it.path.parent == folder }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("Rename ${entries.size} items", maxLines = 1)
                            if (oneFolder && folder != null) {
                                Text(PathNames.name(folder), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                    },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Cancel") } },
                    actions = {
                        TextButton(enabled = ready.isNotEmpty(), onClick = { onRename(ready) }) {
                            Text(if (ready.isEmpty() || ready.size == entries.size) "Rename" else "Rename ${ready.size}")
                        }
                    },
                )
            },
        ) { padding ->
            LazyColumn(
                Modifier.padding(padding).fillMaxSize(),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    OutlinedTextField(
                        template, { template = it },
                        label = { Text("New name") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                        isError = result.isFailure,
                        supportingText = {
                            Text(result.exceptionOrNull()?.message ?: if (ext == ExtChoice.KEEP) "The extension is kept and added after the name" else "")
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TOKENS.forEach { t ->
                            AssistChip(onClick = { template = template.insert(t) }, label = { Text(t, fontFamily = FontFamily.Monospace) })
                        }
                    }
                }
                item {
                    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        Column {
                            OptionRow("Find and replace", if (find.isEmpty()) "Off" else "On") { findOpen = !findOpen }
                            if (findOpen || find.isNotEmpty()) {
                                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    OutlinedTextField(find, { find = it }, label = { Text("Find") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                                    OutlinedTextField(
                                        replace, { replace = it }, label = { Text("Replace with") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                                        supportingText = if (regex) ({ Text("Use \$1, \$2… for groups") }) else null,
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(regex, { regex = it })
                                        Text("Regular expression", style = MaterialTheme.typography.bodyMedium)
                                        Checkbox(matchCase, { matchCase = it })
                                        Text("Match case", style = MaterialTheme.typography.bodyMedium)
                                    }
                                }
                            }
                            HorizontalDivider()
                            ChoiceRow("Case", case.label(), NameCase.entries.map { it to it.label() }) { case = it }
                            HorizontalDivider()
                            ChoiceRow("Extension", ext.label, ExtChoice.entries.map { it to it.label }) { ext = it }
                            if (ext == ExtChoice.REPLACE) {
                                OutlinedTextField(
                                    newExt, { newExt = it.trim() }, label = { Text("New extension") }, singleLine = true,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                                )
                            }
                            if ("{n" in template.text) {
                                HorizontalDivider()
                                Row(Modifier.padding(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        start, { start = it.filter { c -> c.isDigit() }.take(9) }, label = { Text("Counter starts at") }, singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
                                    )
                                    OutlinedTextField(
                                        step, { step = it.filter { c -> c.isDigit() }.take(6) }, label = { Text("Step") }, singleLine = true,
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
                item {
                    Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Preview", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                        val problems = preview?.problems ?: 0
                        if (problems > 0) {
                            Text(
                                if (problems == 1) "1 can't be renamed" else "$problems can't be renamed",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.background(MaterialTheme.colorScheme.errorContainer, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
                items(preview?.plans.orEmpty(), key = { it.path.toString() }) { plan -> PreviewRow(plan) }
            }
        }
    }
}

@Composable
private fun PreviewRow(plan: RenamePlan) {
    val colors = MaterialTheme.colorScheme
    val bad = plan.status != RenameStatus.OK && plan.status != RenameStatus.UNCHANGED
    val note = when (plan.status) {
        RenameStatus.OK -> null
        RenameStatus.UNCHANGED -> "No change"
        RenameStatus.INVALID -> plan.problem
        RenameStatus.DUPLICATE -> "Same name as another item"
        RenameStatus.EXISTS -> "Already exists"
    }
    Surface(shape = RoundedCornerShape(12.dp), color = if (bad) colors.errorContainer else colors.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.Center) {
            if (plan.status != RenameStatus.UNCHANGED) {
                Text(
                    plan.oldName, style = MaterialTheme.typography.bodySmall, color = if (bad) colors.onErrorContainer else colors.onSurfaceVariant,
                    textDecoration = TextDecoration.LineThrough, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
                )
            }
            Text(
                plan.newName.ifEmpty { " " }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                color = if (bad) colors.onErrorContainer else colors.onSurface, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
            )
            if (note != null) Text(note, style = MaterialTheme.typography.labelSmall, color = if (bad) colors.onErrorContainer else colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun OptionRow(label: String, value: String, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        trailingContent = { Text(value, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold) },
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        colors = androidx.compose.material3.ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
    )
}

@Composable
private fun <T> ChoiceRow(label: String, value: String, choices: List<Pair<T, String>>, onPick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        OptionRow(label, value) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.align(Alignment.CenterEnd)) {
            choices.forEach { (v, l) -> DropdownMenuItem(text = { Text(l) }, onClick = { open = false; onPick(v) }) }
        }
    }
}

private fun NameCase.label() = when (this) {
    NameCase.KEEP -> "Keep"
    NameCase.LOWER -> "lowercase"
    NameCase.UPPER -> "UPPERCASE"
    NameCase.TITLE -> "Title Case"
    NameCase.SENTENCE -> "Sentence case"
}

/** Inserts [text] at the cursor, replacing any selected text. */
private fun TextFieldValue.insert(text: String): TextFieldValue {
    val s = selection.min.coerceIn(0, this.text.length)
    val e = selection.max.coerceIn(0, this.text.length)
    val t = this.text.substring(0, s) + text + this.text.substring(e)
    return TextFieldValue(t, TextRange(s + text.length))
}
