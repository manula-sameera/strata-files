package dev.strata.files.ui.explorer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.DriveFolderUpload
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Tab
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import dev.strata.files.R
import dev.strata.files.ui.OpenAs
import androidx.compose.material.icons.filled.DataObject
import androidx.compose.material.icons.automirrored.filled.AddToHomeScreen
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.PhonelinkRing
import dev.strata.files.vfs.VfsEntry

/** Dark floating toolbar shown while items are selected (design canvas: "Selection + paste"). */
@Composable
fun SelectionToolbar(
    modifier: Modifier,
    single: VfsEntry?,
    onCopy: () -> Unit,
    onMove: () -> Unit,
    onShare: () -> Unit,
    onTrash: () -> Unit,
    onDeleteForever: () -> Unit,
    onRename: () -> Unit,
    /** Several items: rename them with a pattern. Null hides it. */
    onBatchRename: (() -> Unit)? = null,
    /** Colour labels and the favourite star for the selection. Null hides it. */
    onLabels: (() -> Unit)? = null,
    /** Two panes: copy or move the selection into the other pane's folder. Null hides them. */
    onCopyToPane: (() -> Unit)? = null,
    onMoveToPane: (() -> Unit)? = null,
    /** One or two folders: compare them (with one, the user picks the other). Null hides it. */
    onCompare: (() -> Unit)? = null,
    onProperties: () -> Unit,
    onBookmark: () -> Unit,
    onNewTab: () -> Unit,
    canExtract: Boolean,
    onExtractHere: () -> Unit,
    onExtractToFolder: () -> Unit,
    onCompress: (() -> Unit)?,
    /** "Open as…": pick a type, then an app or built-in viewer. Null hides it. */
    onOpenAs: (() -> Unit)?,
    onPinShortcut: () -> Unit,
    onBluetooth: (() -> Unit)? = null,
    onEncrypt: (() -> Unit)? = null,
    onDecrypt: (() -> Unit)? = null,
    onHide: (() -> Unit)? = null,
    onCast: (() -> Unit)? = null,
    onSendToDevice: (() -> Unit)? = null,
    onMakePlaylist: (() -> Unit)? = null,
    onSetRingtone: (() -> Unit)? = null,
    onLinkApp: (() -> Unit)? = null,
    /** Lists that span folders (search): go to the folder holding the single item. Null hides it. */
    onOpenLocation: (() -> Unit)? = null,
    /** Inside an archive: only copy-out, share, extract and properties make sense. */
    readOnly: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    var more by remember { mutableStateOf(false) }
    Surface(modifier, shape = RoundedCornerShape(28.dp), color = colors.inverseSurface, shadowElevation = 6.dp) {
        Row(Modifier.padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ToolButton(Icons.Default.ContentCopy, stringResource(R.string.copy), colors.inverseOnSurface, onClick = onCopy)
            if (!readOnly) {
                ToolButton(Icons.AutoMirrored.Filled.DriveFileMove, stringResource(R.string.cut), colors.inverseOnSurface, onClick = onMove)
                ToolButton(Icons.Default.Share, stringResource(R.string.share), colors.inverseOnSurface, onClick = onShare)
                ToolButton(Icons.Default.DeleteOutline, "Trash", colors.onErrorContainer, background = colors.errorContainer, onClick = onTrash)
            }
            Box {
                ToolButton(Icons.Default.MoreHoriz, "More", colors.inverseOnSurface, onClick = { more = true })
                DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                    if (onOpenLocation != null) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.open_file_location)) }, leadingIcon = { Icon(Icons.Default.FolderOpen, null) }, onClick = { more = false; onOpenLocation() })
                    }
                    if (onCopyToPane != null) {
                        DropdownMenuItem(text = { Text("Copy to other pane") }, leadingIcon = { Icon(Icons.Default.ContentCopy, null) }, onClick = { more = false; onCopyToPane() })
                    }
                    if (onMoveToPane != null && !readOnly) {
                        DropdownMenuItem(text = { Text("Move to other pane") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, null) }, onClick = { more = false; onMoveToPane() })
                    }
                    if (single != null && !readOnly) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.rename)) }, leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, null) }, onClick = { more = false; onRename() })
                        if (single.isDirectory) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.new_tab)) }, leadingIcon = { Icon(Icons.Default.Tab, null) }, onClick = { more = false; onNewTab() })
                            DropdownMenuItem(text = { Text(stringResource(R.string.bookmark)) }, leadingIcon = { Icon(Icons.Default.BookmarkAdd, null) }, onClick = { more = false; onBookmark() })
                            DropdownMenuItem(text = { Text("Add to home screen") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.AddToHomeScreen, null) }, onClick = { more = false; onPinShortcut() })
                        } else {
                            if (onOpenAs != null) {
                                DropdownMenuItem(text = { Text(stringResource(R.string.open_as)) }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, null) }, onClick = { more = false; onOpenAs() })
                            }
                        }
                    }
                    if (single == null && onBatchRename != null && !readOnly) {
                        DropdownMenuItem(text = { Text("Rename…") }, leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, null) }, onClick = { more = false; onBatchRename() })
                    }
                    if (onLabels != null) {
                        DropdownMenuItem(text = { Text("Labels…") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Label, null) }, onClick = { more = false; onLabels() })
                    }
                    if (onCompare != null) {
                        DropdownMenuItem(
                            text = { Text(if (single == null) "Compare folders" else "Compare with…") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.CompareArrows, null) },
                            onClick = { more = false; onCompare() },
                        )
                    }
                    if (onLinkApp != null && !readOnly) {
                        DropdownMenuItem(text = { Text("Link to app…") }, leadingIcon = { Icon(Icons.Default.Link, null) }, onClick = { more = false; onLinkApp() })
                    }
                    if (onCast != null && !readOnly) {
                        DropdownMenuItem(text = { Text("Play on TV") }, leadingIcon = { Icon(Icons.Default.Cast, null) }, onClick = { more = false; onCast() })
                    }
                    if (onSendToDevice != null && !readOnly) {
                        DropdownMenuItem(text = { Text("Send to device") }, leadingIcon = { Icon(Icons.Default.PhonelinkRing, null) }, onClick = { more = false; onSendToDevice() })
                    }
                    if (onSetRingtone != null && !readOnly) {
                        DropdownMenuItem(text = { Text("Set as ringtone") }, leadingIcon = { Icon(Icons.Default.NotificationsActive, null) }, onClick = { more = false; onSetRingtone() })
                    }
                    if (onMakePlaylist != null && !readOnly) {
                        DropdownMenuItem(text = { Text("Make a playlist") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.QueueMusic, null) }, onClick = { more = false; onMakePlaylist() })
                    }
                    if (onBluetooth != null && !readOnly) {
                        DropdownMenuItem(text = { Text("Send via Bluetooth") }, leadingIcon = { Icon(Icons.Default.Bluetooth, null) }, onClick = { more = false; onBluetooth() })
                    }
                    if (canExtract) {
                        DropdownMenuItem(text = { Text("Extract here") }, leadingIcon = { Icon(Icons.Default.Unarchive, null) }, onClick = { more = false; onExtractHere() })
                        DropdownMenuItem(text = { Text("Extract to folder") }, leadingIcon = { Icon(Icons.Default.DriveFolderUpload, null) }, onClick = { more = false; onExtractToFolder() })
                    }
                    if (onCompress != null) {
                        DropdownMenuItem(text = { Text("Compress…") }, leadingIcon = { Icon(Icons.Default.FolderZip, null) }, onClick = { more = false; onCompress() })
                    }
                    if (onEncrypt != null) {
                        DropdownMenuItem(text = { Text("Encrypt…") }, leadingIcon = { Icon(Icons.Default.Lock, null) }, onClick = { more = false; onEncrypt() })
                    }
                    if (onDecrypt != null) {
                        DropdownMenuItem(text = { Text("Decrypt…") }, leadingIcon = { Icon(Icons.Default.LockOpen, null) }, onClick = { more = false; onDecrypt() })
                    }
                    if (onHide != null) {
                        DropdownMenuItem(text = { Text("Hide") }, leadingIcon = { Icon(Icons.Default.VisibilityOff, null) }, onClick = { more = false; onHide() })
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.properties)) }, leadingIcon = { Icon(Icons.Default.Info, null) }, onClick = { more = false; onProperties() })
                    if (!readOnly) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.delete_forever)) }, leadingIcon = { Icon(Icons.Default.DeleteForever, null) }, onClick = { more = false; onDeleteForever() })
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, tint: Color, background: Color = Color.Transparent, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(20.dp), color = background) {
        Column(Modifier.size(width = 60.dp, height = 56.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
            Text(label, color = tint, style = MaterialTheme.typography.labelSmall)
        }
    }
}
