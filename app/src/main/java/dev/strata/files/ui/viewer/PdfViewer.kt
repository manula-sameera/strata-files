package dev.strata.files.ui.viewer

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.core.graphics.createBitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.strata.files.util.FileOpener
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/**
 * One open PDF. [PdfRenderer] allows a single open page at a time and isn't thread-safe, so every call goes
 * through [lock] on one IO thread. Rendered pages are kept in an LRU cache sized in bytes.
 */
private class PdfDocument(file: File) : AutoCloseable {
    private val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    private val renderer = try { PdfRenderer(fd) } catch (e: Exception) { fd.close(); throw e }
    private val lock = Mutex()
    private var closed = false
    val pageCount = renderer.pageCount

    /** Width / height of each page, read once when the document opens. */
    val ratios: FloatArray = FloatArray(pageCount) { i ->
        renderer.openPage(i).use { p -> if (p.height > 0) p.width.toFloat() / p.height else 0.7071f }
    }

    private val cache = object : LruCache<String, Bitmap>(cacheBytes()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun cached(page: Int, width: Int): Bitmap? = cache.get("$page@$width")

    suspend fun render(page: Int, width: Int): Bitmap? = withContext(io) {
        val key = "$page@$width"
        cache.get(key)?.let { return@withContext it }
        lock.withLock {
            if (closed) return@withLock null
            renderer.openPage(page).use { p ->
                val height = (width / ratios[page]).roundToInt().coerceAtLeast(1)
                val bmp = createBitmap(width, height)
                bmp.eraseColor(AndroidColor.WHITE) // pages without a background would show black
                p.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                cache.put(key, bmp)
                bmp
            }
        }
    }

    override fun close() {
        // Waits for a render in progress; closing under it would crash the renderer.
        kotlinx.coroutines.runBlocking {
            lock.withLock {
                closed = true
                cache.evictAll()
                renderer.close()
                fd.close()
            }
        }
    }

    companion object {
        @OptIn(ExperimentalCoroutinesApi::class)
        private val io = Dispatchers.IO.limitedParallelism(1)
        private fun cacheBytes() = (Runtime.getRuntime().maxMemory() / 6).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}

private class PdfHandle {
    private var doc: PdfDocument? = null
    private var disposed = false

    @Synchronized fun adopt(d: PdfDocument) {
        if (disposed) closeLater(d) else doc = d
    }

    @Synchronized fun dispose() {
        disposed = true
        doc?.let(::closeLater)
        doc = null
    }

    // close() waits for a page being rendered: keep that off the main thread.
    private fun closeLater(d: PdfDocument) = Thread { d.close() }.start()
}

/**
 * Built-in PDF viewer (design canvas: "PDF viewer"): pages in a column, two-finger pinch or double tap to zoom,
 * a page strip and Go to page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PdfViewer(path: VfsPath, title: String = path.name, onBack: () -> Unit) {
    val context = LocalContext.current
    // Owns the open document, so it is closed even when the viewer goes away while the file is still opening.
    val handle = remember(path) { PdfHandle() }
    DisposableEffect(handle) { onDispose { handle.dispose() } }
    val opened by produceState<Result<PdfDocument>?>(null, handle) {
        value = withContext(Dispatchers.IO) { runCatching { PdfDocument(File(path.path)) }.also { r -> r.getOrNull()?.let(handle::adopt) } }
    }
    val doc = opened?.getOrNull()

    val list = rememberLazyListState()
    val strip = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var zoom by remember { mutableFloatStateOf(1f) }
    var panX by remember { mutableFloatStateOf(0f) }
    var goTo by remember { mutableStateOf(false) }
    val current by remember { derivedStateOf { list.firstVisibleItemIndex } }
    LaunchedEffect(current) { if (doc != null) strip.animateScrollToItem((current - 2).coerceAtLeast(0)) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                title = {
                    Column {
                        Text(title, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                        doc?.let { d ->
                            Text(
                                "${d.pageCount} page${if (d.pageCount == 1) "" else "s"}",
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { FileOpener.share(context, listOf(path)) }) { Icon(Icons.Default.Share, "Share") }
                    IconButton(onClick = { FileOpener.open(context, path, chooser = true, mimeOverride = "application/pdf") }) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, "Open in another app")
                    }
                },
            )
        },
        bottomBar = {
            if (doc != null) Surface(color = MaterialTheme.colorScheme.surface) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LazyRow(state = strip, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        itemsIndexed(List(doc.pageCount) { it }) { i, _ ->
                            Thumb(doc, i, selected = i == current) { scope.launch { list.scrollToItem(i) } }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { goTo = true }) { Text("Go to page") }
                        Spacer(Modifier.weight(1f))
                        FilledTonalIconButton(onClick = { zoom = (zoom / 1.25f).coerceAtLeast(1f); if (zoom == 1f) panX = 0f }) { Icon(Icons.Default.Remove, "Zoom out") }
                        Text("${(zoom * 100).roundToInt()}%", style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(52.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        FilledTonalIconButton(onClick = { zoom = (zoom * 1.25f).coerceAtMost(MAX_ZOOM) }) { Icon(Icons.Default.Add, "Zoom in") }
                    }
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
            when {
                opened == null -> Text("Opening…", Modifier.align(Alignment.Center))
                doc == null -> Text(
                    pdfError(opened?.exceptionOrNull()),
                    Modifier.align(Alignment.Center).padding(32.dp),
                    style = MaterialTheme.typography.bodyLarge,
                )
                else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                    val widthPx = with(LocalDensity.current) { (maxWidth - 32.dp).toPx() }
                    val maxPan = (widthPx * (zoom - 1f)) / 2f
                    // Pages are drawn sharper once the zoom settles on a higher step (1×, 2×, 3×).
                    val quality = when { zoom >= 2.5f -> 3; zoom >= 1.5f -> 2; else -> 1 }
                    val renderWidth = (widthPx * quality).roundToInt().coerceIn(1, 4096)
                    // Zoomed from the top edge, the last page's bottom would end up below the screen: room for it.
                    val zoomRoom = maxHeight * (1f - 1f / zoom)
                    LazyColumn(
                        state = list,
                        contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 16.dp + zoomRoom),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier
                            .fillMaxSize()
                            // Two fingers pinch (and pan) before the list sees them, so it doesn't scroll instead;
                            // one finger scrolls the list and, when zoomed in, also pans sideways.
                            .pointerInput(widthPx) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    do {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val fingers = event.changes.count { it.pressed }
                                        if (fingers >= 2) {
                                            val before = zoom
                                            zoom = (zoom * event.calculateZoom()).coerceIn(1f, MAX_ZOOM)
                                            // Keep the point between the fingers where it is while the zoom changes.
                                            val centroid = event.calculateCentroid(useCurrent = true)
                                            val anchored = if (centroid.isSpecified) {
                                                panX + (centroid.x - size.width / 2f - panX) * (1f - zoom / before)
                                            } else {
                                                panX
                                            }
                                            val limit = widthPx * (zoom - 1f) / 2f
                                            panX = (anchored + event.calculatePan().x).coerceIn(-limit, limit)
                                            event.changes.forEach { it.consume() }
                                        } else if (zoom > 1f) {
                                            val limit = widthPx * (zoom - 1f) / 2f
                                            panX = (panX + event.calculatePan().x).coerceIn(-limit, limit)
                                        }
                                    } while (event.changes.any { it.pressed })
                                }
                            }
                            .pointerInput(Unit) {
                                detectTapGestures(onDoubleTap = { if (zoom > 1f) { zoom = 1f; panX = 0f } else zoom = 2f })
                            }
                            .graphicsLayer {
                                scaleX = zoom; scaleY = zoom
                                translationX = panX.coerceIn(-maxPan, maxPan)
                                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 0f)
                            },
                    ) {
                        itemsIndexed(List(doc.pageCount) { it }, key = { i, _ -> i }) { i, _ -> Page(doc, i, renderWidth) }
                    }
                    Surface(
                        shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
                    ) {
                        Text(
                            "${current + 1} / ${doc.pageCount}",
                            color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
    }

    if (goTo && doc != null) {
        var text by remember { mutableStateOf("") }
        val n = text.toIntOrNull()
        val ok = n != null && n in 1..doc.pageCount
        AlertDialog(
            onDismissRequest = { goTo = false },
            title = { Text("Go to page") },
            text = {
                OutlinedTextField(
                    text, { text = it.filter(Char::isDigit).take(6) }, singleLine = true,
                    label = { Text("Page (1–${doc.pageCount})") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            },
            confirmButton = { TextButton(enabled = ok, onClick = { goTo = false; scope.launch { list.scrollToItem(n!! - 1) } }) { Text("Go") } },
            dismissButton = { TextButton(onClick = { goTo = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Page(doc: PdfDocument, index: Int, width: Int) {
    val bitmap by produceState(doc.cached(index, width), doc, index, width) {
        if (value == null) value = runCatching { doc.render(index, width) }.getOrNull()
    }
    Box(
        Modifier.fillMaxWidth().aspectRatio(doc.ratios[index]).background(Color.White, RoundedCornerShape(2.dp)),
    ) {
        bitmap?.let { Image(it.asImageBitmap(), contentDescription = "Page ${index + 1}", modifier = Modifier.fillMaxSize()) }
    }
}

@Composable
private fun Thumb(doc: PdfDocument, index: Int, selected: Boolean, onClick: () -> Unit) {
    val widthPx = with(LocalDensity.current) { 46.dp.roundToPx() }
    val bitmap by produceState(doc.cached(index, widthPx), doc, index) {
        if (value == null) value = runCatching { doc.render(index, widthPx) }.getOrNull()
    }
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(4.dp),
        color = Color.White,
        modifier = Modifier
            .size(width = 46.dp, height = 60.dp)
            .border(if (selected) 2.dp else 1.dp, if (selected) colors.primary else colors.outlineVariant, RoundedCornerShape(4.dp)),
    ) {
        Box(contentAlignment = Alignment.BottomCenter) {
            bitmap?.let { Image(it.asImageBitmap(), contentDescription = "Page ${index + 1}", modifier = Modifier.fillMaxSize()) }
            Text(
                "${index + 1}", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                modifier = Modifier.background(colors.surface.copy(alpha = 0.85f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
            )
        }
    }
}

private fun pdfError(e: Throwable?): String = when (e) {
    is SecurityException -> "This PDF is password protected. Open it in another app."
    null -> "Can't open this PDF"
    else -> "Can't open this PDF: it may be damaged"
}

private const val MAX_ZOOM = 5f
