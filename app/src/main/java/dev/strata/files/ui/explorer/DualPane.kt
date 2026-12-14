package dev.strata.files.ui.explorer

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import dev.strata.files.ui.OpenAs
import dev.strata.files.ui.main.Tab
import dev.strata.files.util.PathNames
import dev.strata.files.vfs.VfsEntry

/** Wide enough for two folder panes side by side (Material's expanded width class). */
@Composable
internal fun isWideLayout(): Boolean {
    val size = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) { size.width.toDp() } >= 840.dp
}

/**
 * The second pane on tablets and unfolded phones (design canvas: "Tablet dual pane"): a folder of its own next to
 * the active tab. Select items in the left pane and use Copy or Move to other pane; Swap trades the two folders.
 */
@Composable
internal fun SidePane(
    side: Tab,
    state: ExplorerState,
    vm: ExplorerViewModel,
    onOpenFile: (VfsEntry, OpenAs) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.padding(end = 4.dp).border(1.dp, colors.outlineVariant, RoundedCornerShape(24.dp))) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Other pane · ${PathNames.name(side.dir)}",
                style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant, modifier = Modifier.weight(1f), maxLines = 1,
            )
            IconButton(onClick = { vm.sideUp() }) { Icon(Icons.Default.ArrowUpward, "Up one folder") }
            IconButton(onClick = vm::swapPanes) { Icon(Icons.Default.SwapHoriz, "Swap panes") }
            IconButton(onClick = vm::hideSidePane) { Icon(Icons.Default.Close, "Close this pane") }
        }
        FolderPage(
            tab = side,
            state = state,
            scrollMemory = vm.scrollMemory,
            onOpen = vm::openSide,
            onClick = { e -> if (e.isDirectory) vm.openSide(e.path) else onOpenFile(e, OpenAs.DEFAULT) },
            // Selecting happens in the left pane.
            onLongClick = {},
            modifier = Modifier.fillMaxSize(),
        )
    }
}
