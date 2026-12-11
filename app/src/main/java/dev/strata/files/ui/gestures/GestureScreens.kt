package dev.strata.files.ui.gestures

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.strata.files.app
import dev.strata.files.gesture.Point
import dev.strata.files.gestures.GestureAction
import dev.strata.files.gestures.GestureTool
import dev.strata.files.ui.browser.BrowseMode
import dev.strata.files.ui.browser.FolderBrowser
import dev.strata.files.util.PathNames

fun GestureAction.label(): String = when (this) {
    is GestureAction.OpenFolder -> "Open ${PathNames.name(path)}"
    is GestureAction.OpenTool -> "Open ${tool.label}"
}

/** Drawing surface: reports each finished stroke in pixels. */
@Composable
fun GesturePad(modifier: Modifier, hint: String, onStroke: (List<Point>) -> Unit) {
    val points = remember { mutableStateListOf<Offset>() }
    val ink = MaterialTheme.colorScheme.primary
    Box(
        modifier
            .clip(RoundedCornerShape(28.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragStart = { points.clear(); points += it },
                    onDrag = { change, _ -> points += change.position },
                    onDragEnd = { onStroke(points.map { Point(it.x, it.y) }) },
                    onDragCancel = { points.clear() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (points.isEmpty()) Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
        Canvas(Modifier.fillMaxSize()) {
            if (points.size > 1) {
                val path = Path().apply {
                    moveTo(points[0].x, points[0].y)
                    for (i in 1 until points.size) lineTo(points[i].x, points[i].y)
                }
                drawPath(path, ink, style = Stroke(width = 10.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/** Small preview of a normalised gesture (points centred on 0, size about 1). */
@Composable
fun GestureThumb(points: List<Point>, color: Color, modifier: Modifier = Modifier.size(40.dp)) {
    Canvas(modifier) {
        if (points.size < 2) return@Canvas
        val s = size.minDimension * 0.8f
        val c = Offset(size.width / 2, size.height / 2)
        val path = Path().apply {
            moveTo(c.x + points[0].x * s, c.y + points[0].y * s)
            points.drop(1).forEach { lineTo(c.x + it.x * s, c.y + it.y * s) }
        }
        drawPath(path, color, style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawCircle(color, radius = 4.dp.toPx(), center = Offset(c.x + points[0].x * s, c.y + points[0].y * s))
    }
}

/** Full-screen pad: draw a saved gesture to run its action. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DrawGestureScreen(onBack: () -> Unit, onAction: (GestureAction) -> Unit, onManage: () -> Unit) {
    val store = LocalContext.current.app.gestures
    val gestures by store.gestures.collectAsStateWithLifecycle()
    var message by remember { mutableStateOf<String?>(null) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Draw a gesture") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.Default.Close, "Close") } },
                actions = { TextButton(onClick = onManage) { Text("Manage") } },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (gestures.isEmpty()) {
                Text("No gestures yet. Add one under Manage: draw a shape and pick a folder or tool for it.", style = MaterialTheme.typography.bodyMedium)
                Button(onClick = onManage) { Text("Add a gesture") }
            } else {
                Text(message ?: "${gestures.size} saved: ${gestures.joinToString { it.action.label().removePrefix("Open ") }}", style = MaterialTheme.typography.bodyMedium, color = if (message != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                GesturePad(Modifier.fillMaxWidth().weight(1f), "Draw here") { stroke ->
                    val g = store.match(stroke)
                    if (g != null) onAction(g.action) else message = "No matching gesture. Try again."
                }
            }
        }
    }
}

/** Tools › Gestures: list, add and delete gestures. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GesturesScreen(onBack: () -> Unit, onTry: () -> Unit) {
    val store = LocalContext.current.app.gestures
    val gestures by store.gestures.collectAsStateWithLifecycle()
    var adding by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Gestures") },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { if (gestures.isNotEmpty()) TextButton(onClick = onTry) { Text("Try") } },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { adding = true }, icon = { Icon(Icons.Default.Add, null) }, text = { Text("New gesture") })
        },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize()) {
            item {
                Text(
                    "Draw a shape to jump to a folder or tool. Open the pad from the Browse menu › Draw a gesture.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
            items(gestures, key = { it.id }) { g ->
                ListItem(
                    leadingContent = {
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                            GestureThumb(g.points, MaterialTheme.colorScheme.onSecondaryContainer, Modifier.size(48.dp).padding(4.dp))
                        }
                    },
                    headlineContent = { Text(g.action.label()) },
                    trailingContent = { IconButton(onClick = { store.delete(g.id) }) { Icon(Icons.Default.DeleteOutline, "Delete gesture") } },
                )
            }
        }
    }
    if (adding) AddGestureDialog(onDismiss = { adding = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddGestureDialog(onDismiss: () -> Unit) {
    val store = LocalContext.current.app.gestures
    var stroke by remember { mutableStateOf<List<Point>?>(null) }
    var action by remember { mutableStateOf<GestureAction>(GestureAction.OpenTool(GestureTool.RECENT)) }
    var pickFolder by remember { mutableStateOf(false) }
    var clash by remember { mutableStateOf<String?>(null) }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("New gesture") },
                    navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Cancel") } },
                    actions = {
                        TextButton(enabled = stroke != null, onClick = { store.add(action, stroke!!); onDismiss() }) { Text("Save") }
                    },
                )
            },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("1. Draw the shape in one stroke", style = MaterialTheme.typography.titleSmall)
                GesturePad(Modifier.fillMaxWidth().aspectRatio(1.2f), if (stroke == null) "Draw here" else "Draw again to replace") { s ->
                    if (dev.strata.files.gesture.GestureRecognizer.pathLength(s) < dev.strata.files.gesture.GestureRecognizer.MIN_LENGTH_PX) return@GesturePad
                    stroke = s
                    clash = store.similarTo(s)?.action?.label()
                }
                clash?.let { Text("Looks like the gesture for “$it”. Draw something more different.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

                Text("2. What it opens", style = MaterialTheme.typography.titleSmall)
                val folder = action as? GestureAction.OpenFolder
                ListItem(
                    modifier = Modifier.selectable(selected = folder != null, onClick = { pickFolder = true }),
                    leadingContent = { RadioButton(selected = folder != null, onClick = { pickFolder = true }) },
                    headlineContent = { Text(folder?.let { "Folder: ${PathNames.name(it.path)}" } ?: "A folder…") },
                    trailingContent = { Icon(Icons.Default.Folder, null) },
                )
                GestureTool.entries.forEach { t ->
                    val on = (action as? GestureAction.OpenTool)?.tool == t
                    ListItem(
                        modifier = Modifier.selectable(selected = on, onClick = { action = GestureAction.OpenTool(t) }),
                        leadingContent = { RadioButton(selected = on, onClick = { action = GestureAction.OpenTool(t) }) },
                        headlineContent = { Text(t.label) },
                    )
                }
            }
        }
    }
    if (pickFolder) {
        Dialog(onDismissRequest = { pickFolder = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize()) {
                FolderBrowser(
                    title = "Folder for this gesture",
                    mode = BrowseMode.Folder,
                    confirmLabel = "Use this folder",
                    onCancel = { pickFolder = false },
                    onConfirm = { f, _ -> action = GestureAction.OpenFolder(f); pickFolder = false },
                )
            }
        }
    }
}
