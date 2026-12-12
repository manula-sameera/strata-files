package dev.strata.files.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.strata.files.data.ViewMode
import dev.strata.files.data.ViewSize
import dev.strata.files.data.ViewStyle
import dev.strata.files.vfs.SortKey
import dev.strata.files.vfs.SortOrder

/**
 * The View dialog: nine layouts (icons, list, details at three sizes) and the sort order, each applied as
 * soon as it is tapped. [ownView] is whether the folder keeps its own view; null hides that switch.
 */
@Composable
fun ViewDialog(
    mode: ViewMode,
    sort: SortOrder,
    onMode: (ViewMode) -> Unit,
    onSort: (SortOrder) -> Unit,
    onDismiss: () -> Unit,
    ownView: Boolean? = null,
    onToggleOwnView: () -> Unit = {},
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("View") },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                ViewStyle.entries.forEach { style ->
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ViewSize.entries.forEach { size ->
                            val option = ViewMode.entries.first { it.style == style && it.size == size }
                            LayoutOption(option, selected = option == mode, onClick = { onMode(option) }, modifier = Modifier.weight(1f))
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text("Sort", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    sortKeys.forEach { (key, label) ->
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            SortOption(
                                ascending = true,
                                selected = sort.key == key && !sort.descending,
                                label = "$label, ascending",
                                onClick = { onSort(sort.copy(key = key, descending = false)) },
                            )
                            SortOption(
                                ascending = false,
                                selected = sort.key == key && sort.descending,
                                label = "$label, descending",
                                onClick = { onSort(sort.copy(key = key, descending = true)) },
                            )
                        }
                    }
                }
                SwitchRow("Folders first", sort.foldersFirst) { onSort(sort.copy(foldersFirst = !sort.foldersFirst)) }
                if (ownView != null) SwitchRow("Only for this folder", ownView, onToggleOwnView)
            }
        },
    )
}

private val sortKeys = listOf(SortKey.NAME to "Name", SortKey.TYPE to "Type", SortKey.SIZE to "Size", SortKey.DATE to "Modified")

private fun ViewMode.label(): String {
    val size = when (size) {
        ViewSize.LARGE -> "Large"
        ViewSize.MEDIUM -> "Medium"
        ViewSize.SMALL -> "Small"
    }
    val style = when (style) {
        ViewStyle.ICON -> "icons"
        ViewStyle.LIST -> "list"
        ViewStyle.DETAIL -> "details"
    }
    return "$size $style"
}

@Composable
private fun LayoutOption(mode: ViewMode, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.secondaryContainer else Color.Transparent,
        border = if (selected) BorderStroke(1.dp, colors.primary) else null,
    ) {
        Column(Modifier.padding(vertical = 10.dp, horizontal = 4.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val tint = if (selected) colors.primary else colors.onSurfaceVariant
            Canvas(Modifier.size(28.dp)) { drawLayoutGlyph(mode, tint) }
            Text(
                mode.label(),
                style = MaterialTheme.typography.labelMedium,
                color = if (selected) colors.onSecondaryContainer else colors.onSurface,
                textAlign = TextAlign.Center,
                maxLines = 2,
            )
        }
    }
}

/** A small picture of the layout: squares for icons, a square and a line per row for lists, two lines for details. */
private fun DrawScope.drawLayoutGlyph(mode: ViewMode, color: Color) {
    val n = when (mode.size) {
        ViewSize.LARGE -> 2
        ViewSize.MEDIUM -> 3
        ViewSize.SMALL -> 4
    }
    val w = size.width
    val gap = w * 0.12f
    val cell = (w - gap * (n - 1)) / n
    val radius = CornerRadius(cell * 0.2f)
    for (row in 0 until n) {
        val top = row * (cell + gap)
        when (mode.style) {
            ViewStyle.ICON -> for (col in 0 until n) {
                drawRoundRect(color, Offset(col * (cell + gap), top), Size(cell, cell), radius)
            }
            ViewStyle.LIST -> {
                drawRoundRect(color, Offset(0f, top), Size(cell, cell), radius)
                val lineH = cell * 0.36f
                drawRoundRect(color, Offset(cell + gap, top + (cell - lineH) / 2), Size(w - cell - gap, lineH), CornerRadius(lineH / 2))
            }
            ViewStyle.DETAIL -> {
                drawRoundRect(color, Offset(0f, top), Size(cell, cell), radius)
                val lineH = cell * 0.3f
                val x = cell + gap
                drawRoundRect(color, Offset(x, top), Size(w - x, lineH), CornerRadius(lineH / 2))
                drawRoundRect(color, Offset(x, top + cell - lineH), Size((w - x) * 0.6f, lineH), CornerRadius(lineH / 2))
            }
        }
    }
}

@Composable
private fun SortOption(ascending: Boolean, selected: Boolean, label: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = if (selected) colors.secondaryContainer else colors.surfaceContainerHigh,
        border = if (selected) BorderStroke(1.dp, colors.primary) else null,
    ) {
        Icon(
            if (ascending) Icons.Default.ArrowUpward else Icons.Default.ArrowDownward,
            label,
            Modifier.padding(vertical = 10.dp).size(20.dp),
            tint = if (selected) colors.primary else colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onToggle: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Switch, onClick = onToggle)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** Icon for the toolbar button that opens the View dialog: a glyph of the current layout. */
@Composable
fun ViewModeGlyph(mode: ViewMode, modifier: Modifier = Modifier) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(modifier.size(20.dp)) { drawLayoutGlyph(mode, tint) }
}
