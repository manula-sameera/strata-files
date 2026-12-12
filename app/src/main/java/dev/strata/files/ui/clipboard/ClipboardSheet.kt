package dev.strata.files.ui.clipboard

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.systemGestureExclusion
import dev.strata.files.R
import dev.strata.files.ui.components.icon
import dev.strata.files.ui.components.size
import dev.strata.files.ui.theme.LocalTypeTints
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.FileCategory
import dev.strata.files.vfs.FileTypes
import dev.strata.files.vfs.VfsPath

/** Right-edge tab that opens the clipboard; its own bounds are excluded from the system Back gesture. */
@Composable
fun ClipboardHandle(count: Int, onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val threshold = with(LocalDensity.current) { 24.dp.toPx() }
    val label = pluralStringResource(R.plurals.clipboard_handle, count, count)
    // The tab is drawn 30 dp wide but takes touches over 48 dp, the minimum touch target.
    Box(
        modifier
            .size(width = 48.dp, height = 76.dp)
            .systemGestureExclusion()
            .semantics { contentDescription = label }
            .pointerInput(threshold) {
                var dragged = 0f
                detectHorizontalDragGestures(
                    onDragStart = { dragged = 0f },
                    onHorizontalDrag = { change, delta ->
                        change.consume()
                        dragged += delta
                        if (dragged < -threshold) { dragged = Float.NEGATIVE_INFINITY; onOpen() }
                    },
                )
            }
            .clickable(role = Role.Button, interactionSource = null, indication = null, onClick = onOpen),
        contentAlignment = Alignment.CenterEnd,
    ) {
        Surface(
            color = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            shape = RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp),
            modifier = Modifier.size(width = 30.dp, height = 76.dp),
        ) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Default.ContentPaste, null, Modifier.size(16.dp))
                Text(count.toString(), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * Right-side panel over a scrim. [sizeOf] gives the byte size of an item when it is already known
 * (from a loaded listing); [isFolder] likewise. Unknown sizes are left out.
 */
@Composable
fun ClipboardSheet(
    clips: List<Clip>,
    target: VfsPath?,
    onPaste: (Long) -> Unit,
    onRemove: (Long) -> Unit,
    onPasteAll: () -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    sizeOf: (VfsPath) -> Long? = { null },
    isFolder: (VfsPath) -> Boolean? = { null },
) {
    BackHandler(onBack = onDismiss)
    BoxWithConstraints(modifier.fillMaxSize()) {
        val sheetWidth = minOf(324.dp, maxWidth * 0.85f)
        Box(
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onDismiss),
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp),
            modifier = Modifier.align(Alignment.CenterEnd).width(sheetWidth).fillMaxHeight()
                // Swallow taps so they do not reach the scrim.
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = {}),
        ) {
            Column(Modifier.fillMaxSize().padding(top = 20.dp, bottom = 16.dp)) {
                val context = LocalContext.current
                Column(Modifier.padding(horizontal = 20.dp)) {
                    Text(stringResource(R.string.clipboard_title), style = MaterialTheme.typography.titleLarge)
                    val count = pluralStringResource(R.plurals.clipboard_clips, clips.size, clips.size)
                    Text(
                        if (target != null) stringResource(R.string.clipboard_subtitle, count, PathNames.name(target))
                        else stringResource(R.string.clipboard_no_target),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                LazyColumn(
                    Modifier.weight(1f).padding(top = 12.dp),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(clips, key = { it.id }) { clip ->
                        val first = clip.items.first()
                        val sizes = clip.items.map(sizeOf)
                        val total = if (sizes.all { it != null }) sizes.sumOf { it ?: 0L } else null
                        val dir = isFolder(first) == true
                        val cat = if (dir) FileCategory.FOLDER else FileTypes.categoryOf(first.name)
                        val tint = LocalTypeTints.current[cat]
                        Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(20.dp)) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Box(Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(tint.container), contentAlignment = Alignment.Center) {
                                        Icon(cat.icon(), null, tint = tint.content)
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            if (clip.items.size > 1) stringResource(R.string.clipboard_and_more, first.name, clip.items.size - 1) else first.name,
                                            style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        )
                                        val itemsText = context.resources.getQuantityString(R.plurals.clipboard_items, clip.items.size, clip.items.size)
                                        Text(
                                            if (total != null) "$itemsText · ${context.size(total)}" else itemsText,
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Surface(
                                        color = if (clip.cut) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = if (clip.cut) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSecondaryContainer,
                                        shape = RoundedCornerShape(8.dp),
                                    ) {
                                        Text(
                                            stringResource(if (clip.cut) R.string.clipboard_cut_tag else R.string.clipboard_copy_tag),
                                            Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall,
                                        )
                                    }
                                }
                                Text(
                                    stringResource(R.string.clipboard_from, PathNames.name(clip.from)),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                                    TextButton(onClick = { onRemove(clip.id) }) { Text(stringResource(R.string.clipboard_remove)) }
                                    Button(onClick = { onPaste(clip.id) }, enabled = target != null) {
                                        Text(stringResource(if (clip.cut) R.string.clipboard_move_here else R.string.clipboard_paste_here))
                                    }
                                }
                            }
                        }
                    }
                    item {
                        Text(
                            stringResource(R.string.clipboard_note),
                            Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onClearAll, Modifier.weight(1f)) { Text(stringResource(R.string.clipboard_clear_all), maxLines = 1) }
                    Button(onClick = onPasteAll, Modifier.weight(1.4f), enabled = target != null) {
                        Text(stringResource(R.string.clipboard_paste_all), maxLines = 1)
                    }
                }
            }
        }
    }
}
