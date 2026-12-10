package dev.strata.files.ui.viewer

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.strata.files.vfs.VfsPath
import java.io.File
import java.io.RandomAccessFile

/** Read-only hex dump; reads each visible row on demand, so file size does not matter. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HexViewer(path: VfsPath, onBack: () -> Unit) {
    val raf = remember(path) { runCatching { RandomAccessFile(File(path.path), "r") }.getOrNull() }
    DisposableEffect(raf) { onDispose { raf?.close() } }
    val length = raf?.length() ?: 0L

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    Column {
                        Text(path.name, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        Text("%,d bytes".format(length), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
            )
        },
    ) { padding ->
        if (raf == null) {
            Text("Cannot read this file", Modifier.padding(padding).padding(24.dp))
            return@Scaffold
        }
        BoxWithConstraints(Modifier.padding(padding).fillMaxSize()) {
        // 16 bytes per row needs ~600dp at this font size; phones get 8.
        val perRow = if (maxWidth >= 600.dp) 16 else 8
        val rows = ((length + perRow - 1) / perRow).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
            items(rows) { row ->
                val ROW = perRow
                val offset = row.toLong() * ROW
                val buf = ByteArray(ROW)
                val n = synchronized(raf) { raf.seek(offset); raf.read(buf).coerceAtLeast(0) }
                val hex = (0 until ROW).joinToString(" ") { i -> if (i < n) "%02x".format(buf[i]) else "  " }
                val ascii = (0 until n).joinToString("") { i -> buf[i].toInt().toChar().let { if (it.code in 32..126) it.toString() else "." } }
                Text(
                    "%08x  %s  %s".format(offset, hex, ascii),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    softWrap = false,
                )
            }
        }
        }
    }
}
