package dev.strata.files.ui.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateLeft
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Flip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.strata.files.app
import dev.strata.files.media.CropMath
import dev.strata.files.media.ImageEdits
import dev.strata.files.media.NRect
import dev.strata.files.tasks.TaskKind
import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.VfsEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot

private enum class Ratio(val label: String) { FREE("Free"), ORIGINAL("Original"), SQUARE("1:1"), FOUR_THREE("4:3"), WIDE("16:9") }

private enum class Grip { NONE, MOVE, TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

/** Crop, turn and mirror a local image; saves a copy next to it (design canvas: "Image crop and rotate"). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImageEditScreen(image: VfsEntry, onBack: () -> Unit) {
    val context = LocalContext.current
    val input = remember(image) { File(image.path.path) }
    var source by remember { mutableStateOf<ImageEdits.Source?>(null) }
    var raw by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var turn by remember { mutableIntStateOf(0) }
    var flip by remember { mutableStateOf(false) }
    var ratio by remember { mutableStateOf(Ratio.FREE) }
    var crop by remember { mutableStateOf(NRect.FULL) }

    LaunchedEffect(input) {
        withContext(Dispatchers.IO) {
            runCatching {
                val s = ImageEdits.open(input)
                s to ImageEdits.preview(s)
            }
        }.onSuccess { (s, b) -> source = s; raw = b }.onFailure { error = it.message ?: "This image can't be edited" }
    }

    val src = source
    val degrees = (src?.exifDegrees ?: 0) + turn
    val shown = remember(raw, degrees, flip) { raw?.let { ImageEdits.transform(it, degrees, flip).asImageBitmap() } }
    // Pixel size of the picture as shown, for aspect ratios.
    val shownSize = src?.let { CropMath.turned(it.width, it.height, degrees) } ?: (1 to 1)

    fun ratioValue(r: Ratio): Float = when (r) {
        Ratio.FREE -> 0f
        Ratio.ORIGINAL -> shownSize.first.toFloat() / shownSize.second
        Ratio.SQUARE -> 1f
        Ratio.FOUR_THREE -> if (shownSize.first >= shownSize.second) 4f / 3f else 3f / 4f
        Ratio.WIDE -> if (shownSize.first >= shownSize.second) 16f / 9f else 9f / 16f
    }

    fun applyRatio(r: Ratio) {
        ratio = r
        crop = if (r == Ratio.FREE) NRect.FULL else CropMath.fit(ratioValue(r), shownSize.first, shownSize.second)
    }

    fun turnBy(d: Int) {
        turn = CropMath.normalize(turn + d)
        // The crop frame is drawn on the turned picture: start it again.
        val (w, h) = src?.let { CropMath.turned(it.width, it.height, it.exifDegrees + turn) } ?: (1 to 1)
        crop = if (ratio == Ratio.FREE) NRect.FULL else CropMath.fit(
            when (ratio) {
                Ratio.ORIGINAL -> w.toFloat() / h
                Ratio.SQUARE -> 1f
                Ratio.FOUR_THREE -> if (w >= h) 4f / 3f else 3f / 4f
                Ratio.WIDE -> if (w >= h) 16f / 9f else 9f / 16f
                Ratio.FREE -> 0f
            },
            w, h,
        )
    }

    BackHandler(onBack = onBack)
    val output = remember(input) { ImageEdits.outputFor(input) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.Close, "Close") } },
                title = { Text("Crop and rotate") },
                actions = {
                    Button(
                        enabled = src != null,
                        onClick = {
                            val s = src ?: return@Button
                            val c = crop
                            val t = turn
                            val f = flip
                            val target = ImageEdits.outputFor(input)
                            context.app.tasks.start(TaskKind.OTHER, "Saving ${target.name}") { ctx ->
                                ctx.progress(OperationProgress(target.name, 0, 1))
                                withContext(Dispatchers.IO) { ImageEdits.save(s, c, t, f, target) }
                                OperationResult(1, 0, emptyList())
                            }
                            onBack()
                        },
                        modifier = Modifier.padding(end = 8.dp),
                    ) { Text("Save copy") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    error != null -> Text(error!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(24.dp))
                    shown == null -> CircularProgressIndicator()
                    else -> CropArea(
                        bitmap = shown,
                        crop = crop,
                        ratio = ratioValue(ratio),
                        onCrop = { crop = it },
                    )
                }
            }
            Text("Aspect ratio", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Ratio.entries.forEach { r -> FilterChip(selected = ratio == r, onClick = { applyRatio(r) }, label = { Text(r.label) }) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { turnBy(-90) }) {
                    Icon(Icons.AutoMirrored.Filled.RotateLeft, null, Modifier.size(18.dp))
                    Text("  Rotate left")
                }
                OutlinedButton(onClick = { turnBy(90) }) {
                    Icon(Icons.AutoMirrored.Filled.RotateRight, null, Modifier.size(18.dp))
                    Text("  Rotate right")
                }
                OutlinedIconButton(onClick = { flip = !flip; crop = NRect(1 - crop.right, crop.top, 1 - crop.left, crop.bottom) }) {
                    Icon(Icons.Default.Flip, "Mirror")
                }
            }
            val pixels = src?.let {
                val (w, h) = CropMath.turned(it.width, it.height, degrees)
                "${(crop.width * w).toInt()} × ${(crop.height * h).toInt()}"
            }
            Text(
                "Saves as ${output.name} next to the original${pixels?.let { " ($it)" } ?: ""}. The original is not changed.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 16.dp),
            )
        }
    }
}

/** The picture fitted in the box, with a crop frame that moves by its middle and resizes by its corners. */
@Composable
private fun CropArea(bitmap: androidx.compose.ui.graphics.ImageBitmap, crop: NRect, ratio: Float, onCrop: (NRect) -> Unit) {
    var box by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val gripRadius = with(density) { 28.dp.toPx() }
    val colors = MaterialTheme.colorScheme
    // Where the fitted picture sits in the box.
    val scale = if (box.width == 0) 1f else minOf(box.width.toFloat() / bitmap.width, box.height.toFloat() / bitmap.height)
    val shownW = bitmap.width * scale
    val shownH = bitmap.height * scale
    val origin = Offset((box.width - shownW) / 2, (box.height - shownH) / 2)
    val current by rememberUpdatedState(crop)
    val bounds by rememberUpdatedState(Rect(origin, Size(shownW, shownH)))
    // Height fraction per width fraction that gives the pixel ratio.
    val pixelRatio by rememberUpdatedState(if (ratio > 0f) bitmap.width / (ratio * bitmap.height) else 0f)
    val update by rememberUpdatedState(onCrop)

    Box(Modifier.fillMaxSize().padding(12.dp).onSizeChanged { box = it }) {
        Image(bitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                var grip = Grip.NONE
                detectDragGestures(
                    onDragStart = { p ->
                        val b = bounds
                        val r = current
                        val l = b.left + r.left * b.width
                        val t = b.top + r.top * b.height
                        val rr = b.left + r.right * b.width
                        val bb = b.top + r.bottom * b.height
                        fun near(x: Float, y: Float) = hypot(p.x - x, p.y - y) < gripRadius
                        grip = when {
                            near(l, t) -> Grip.TOP_LEFT
                            near(rr, t) -> Grip.TOP_RIGHT
                            near(l, bb) -> Grip.BOTTOM_LEFT
                            near(rr, bb) -> Grip.BOTTOM_RIGHT
                            p.x in l..rr && p.y in t..bb -> Grip.MOVE
                            else -> Grip.NONE
                        }
                    },
                    onDrag = { change, d ->
                        change.consume()
                        val b = bounds
                        if (b.width <= 0f || grip == Grip.NONE) return@detectDragGestures
                        val dx = d.x / b.width
                        val dy = d.y / b.height
                        val next = drag(current, grip, dx, dy, pixelRatio)
                        if (next != null) update(next)
                    },
                )
            },
        ) {
            val b = bounds
            val l = b.left + crop.left * b.width
            val t = b.top + crop.top * b.height
            val r = b.left + crop.right * b.width
            val btm = b.top + crop.bottom * b.height
            val scrim = colors.scrim.copy(alpha = 0.55f)
            drawRect(scrim, Offset(b.left, b.top), Size(b.width, t - b.top))
            drawRect(scrim, Offset(b.left, btm), Size(b.width, b.bottom - btm))
            drawRect(scrim, Offset(b.left, t), Size(l - b.left, btm - t))
            drawRect(scrim, Offset(r, t), Size(b.right - r, btm - t))
            // The lighter of the theme's surfaces reads best over a photo.
            val line = if (colors.surface.luminance() > 0.5f) colors.surface else colors.inverseSurface
            for (i in 1..2) {
                val x = l + (r - l) * i / 3
                val y = t + (btm - t) * i / 3
                drawLine(line.copy(alpha = 0.5f), Offset(x, t), Offset(x, btm), 1.dp.toPx())
                drawLine(line.copy(alpha = 0.5f), Offset(l, y), Offset(r, y), 1.dp.toPx())
            }
            drawRect(line, Offset(l, t), Size(r - l, btm - t), style = Stroke(2.dp.toPx()))
            listOf(Offset(l, t), Offset(r, t), Offset(l, btm), Offset(r, btm)).forEach { drawCircle(colors.primary, 9.dp.toPx(), it) }
        }
    }
}

/**
 * The crop after dragging [grip] by ([dx], [dy]) in fractions of the picture. [ratio] (height fraction per width
 * fraction; 0 = free) keeps the frame's shape. Returns null when the move would leave the picture or get too small.
 */
private fun drag(r: NRect, grip: Grip, dx: Float, dy: Float, ratio: Float): NRect? {
    val min = 0.05f
    if (grip == Grip.MOVE) {
        val mx = dx.coerceIn(-r.left, 1 - r.right)
        val my = dy.coerceIn(-r.top, 1 - r.bottom)
        return NRect(r.left + mx, r.top + my, r.right + mx, r.bottom + my)
    }
    var left = r.left
    var top = r.top
    var right = r.right
    var bottom = r.bottom
    when (grip) {
        Grip.TOP_LEFT -> { left += dx; top += dy }
        Grip.TOP_RIGHT -> { right += dx; top += dy }
        Grip.BOTTOM_LEFT -> { left += dx; bottom += dy }
        Grip.BOTTOM_RIGHT -> { right += dx; bottom += dy }
        else -> {}
    }
    if (ratio > 0f) {
        // The width leads; the edge on the dragged side follows to keep the shape.
        val h = (right - left) * ratio
        if (grip == Grip.TOP_LEFT || grip == Grip.TOP_RIGHT) top = bottom - h else bottom = top + h
    }
    if (left < 0f || top < 0f || right > 1f || bottom > 1f) return null
    if (right - left < min || bottom - top < min) return null
    if (abs(right - r.right) + abs(left - r.left) + abs(top - r.top) + abs(bottom - r.bottom) == 0f) return null
    return NRect(left, top, right, bottom)
}
