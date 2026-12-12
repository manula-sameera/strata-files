package dev.strata.files.ui.main

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.strata.files.R
import dev.strata.files.storage.RootKind
import dev.strata.files.util.PathNames

private val ChipHeight = 36.dp
private val ChipShape = RoundedCornerShape(18.dp)

/**
 * The row of tab chips under the search pill. Home is an icon-only chip; the active chip is filled and shows
 * its icon and a close button. The row scrolls to keep the active chip in view.
 */
@Composable
fun TabStrip(tabs: List<Tab>, activeId: Long, onSwitch: (Long) -> Unit, onClose: (Long) -> Unit, onNew: () -> Unit) {
    val list = rememberLazyListState()
    val activeIndex = tabs.indexOfFirst { it.id == activeId }
    LaunchedEffect(activeId, tabs.size) {
        if (activeIndex < 0) return@LaunchedEffect
        val info = list.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == activeIndex }
        val fullyVisible = item != null && item.offset >= info.viewportStartOffset && item.offset + item.size <= info.viewportEndOffset
        // The chip before it stays in view too, so the strip still reads as a row of tabs.
        if (!fullyVisible) list.animateScrollToItem((activeIndex - 1).coerceAtLeast(0))
    }
    LazyRow(
        state = list,
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        contentPadding = PaddingValues(horizontal = 12.dp),
    ) {
        items(tabs, key = { it.id }) { tab ->
            TabChip(
                tab = tab,
                active = tab.id == activeId,
                closable = tab.kind != TabKind.HOME && tabs.size > 1,
                onClick = { onSwitch(tab.id) },
                onClose = { onClose(tab.id) },
            )
        }
        item(key = "new") {
            OutlinedIconButton(onClick = onNew, modifier = Modifier.size(ChipHeight), border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Icon(Icons.Default.Add, stringResource(R.string.new_tab), Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun TabChip(tab: Tab, active: Boolean, closable: Boolean, onClick: () -> Unit, onClose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val label = tabLabel(tab)
    val iconOnly = tab.kind == TabKind.HOME
    Surface(
        onClick = onClick,
        shape = ChipShape,
        color = if (active) colors.secondaryContainer else colors.surface,
        contentColor = if (active) colors.onSecondaryContainer else colors.onSurfaceVariant,
        border = if (active) null else BorderStroke(1.dp, colors.outlineVariant),
        modifier = Modifier
            .height(ChipHeight)
            .widthIn(min = if (iconOnly) 48.dp else 0.dp)
            .semantics { role = Role.Tab; selected = active },
    ) {
        Row(
            Modifier.padding(start = if (iconOnly || active) 12.dp else 16.dp, end = if (active && closable) 6.dp else if (iconOnly) 12.dp else 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        ) {
            if (iconOnly || active) Icon(tabIcon(tab), if (iconOnly) label else null, Modifier.size(18.dp))
            if (!iconOnly) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp),
                )
            }
            if (active && closable) {
                Box(Modifier.size(24.dp).clip(CircleShape).clickable(onClick = onClose), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Close, stringResource(R.string.close_tab), Modifier.size(16.dp))
                }
            }
        }
    }
}

/** Short chip label: the folder's own name, a short volume name for storage roots, else the tab kind. */
@Composable
fun tabLabel(tab: Tab): String = when (tab.kind) {
    TabKind.HOME -> stringResource(R.string.tab_home)
    TabKind.RECENT -> stringResource(R.string.tab_recent)
    TabKind.NETWORK -> stringResource(R.string.tab_network)
    TabKind.TOOLS -> stringResource(R.string.tab_tools)
    TabKind.ANALYZER -> stringResource(R.string.tab_analyzer)
    TabKind.FOLDER -> volumeShortName(PathNames.volumeKind(tab.dir)) ?: PathNames.name(tab.dir)
}

/** Short volume name (Internal, SD card, USB), or null for other kinds. */
@Composable
fun volumeShortName(kind: RootKind?): String? = when (kind) {
    RootKind.INTERNAL -> stringResource(R.string.tab_internal)
    RootKind.SD_CARD -> stringResource(R.string.tab_sd_card)
    RootKind.USB -> stringResource(R.string.tab_usb)
    RootKind.OTHER, null -> null
}

private fun tabIcon(tab: Tab): ImageVector = when (tab.kind) {
    TabKind.HOME -> Icons.Default.Home
    TabKind.RECENT -> Icons.Default.History
    TabKind.NETWORK -> Icons.Default.Wifi
    TabKind.TOOLS -> Icons.Default.Build
    TabKind.ANALYZER -> Icons.Default.PieChart
    TabKind.FOLDER -> when (PathNames.volumeKind(tab.dir)) {
        RootKind.INTERNAL -> Icons.Default.PhoneAndroid
        RootKind.SD_CARD -> Icons.Default.SdCard
        RootKind.USB -> Icons.Default.Usb
        RootKind.OTHER, null -> Icons.Default.Folder
    }
}
