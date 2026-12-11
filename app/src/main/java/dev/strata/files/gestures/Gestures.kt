package dev.strata.files.gestures

import android.content.Context
import dev.strata.files.gesture.GestureRecognizer
import dev.strata.files.gesture.GestureTemplate
import dev.strata.files.gesture.Point
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/** Places a gesture can open. */
enum class GestureTool(val label: String) {
    RECENT("Recent"), NETWORK("Network"), TOOLS("Tools"), SEARCH("Search"), RECYCLE_BIN("Recycle bin"),
    APPS("Apps"), ANALYZER("Storage analysis"), BACKUP("Auto backup"), HIDDEN("Hidden"), SETTINGS("Settings"),
}

sealed interface GestureAction {
    data class OpenFolder(val path: VfsPath) : GestureAction
    data class OpenTool(val tool: GestureTool) : GestureAction

    fun encode(): String = when (this) {
        is OpenFolder -> "folder:$path"
        is OpenTool -> "tool:${tool.name}"
    }

    companion object {
        fun decode(s: String): GestureAction? = when {
            s.startsWith("folder:") -> runCatching { OpenFolder(VfsPath.parse(s.removePrefix("folder:"))) }.getOrNull()
            s.startsWith("tool:") -> runCatching { OpenTool(GestureTool.valueOf(s.removePrefix("tool:"))) }.getOrNull()
            else -> null
        }
    }
}

data class Gesture(val id: String, val action: GestureAction, val points: List<Point>)

/** Saved gestures in `files/gestures.json`, points already normalised. */
class GestureStore(context: Context) {
    private val file = File(context.filesDir, "gestures.json")
    private val _gestures = MutableStateFlow(load())
    val gestures: StateFlow<List<Gesture>> = _gestures.asStateFlow()

    fun add(action: GestureAction, rawStroke: List<Point>) =
        persist(_gestures.value + Gesture(UUID.randomUUID().toString(), action, GestureRecognizer.normalize(rawStroke)))

    fun delete(id: String) = persist(_gestures.value.filterNot { it.id == id })

    /** The action for [rawStroke], or null when nothing matches well enough. */
    fun match(rawStroke: List<Point>): Gesture? {
        val list = _gestures.value
        val m = GestureRecognizer(list.map { GestureTemplate(it.id, it.points) }).recognize(rawStroke) ?: return null
        return list.firstOrNull { it.id == m.id }
    }

    /** A new stroke too close to an existing gesture would make recognition ambiguous. */
    fun similarTo(rawStroke: List<Point>): Gesture? = match(rawStroke)

    @Synchronized
    private fun persist(list: List<Gesture>) {
        _gestures.value = list
        file.writeText(
            JSONArray(list.map { JSONObject().put("id", it.id).put("action", it.action.encode()).put("points", GestureRecognizer.encode(it.points)) }).toString(),
        )
    }

    private fun load(): List<Gesture> = runCatching {
        if (!file.exists()) return emptyList()
        val a = JSONArray(file.readText())
        (0 until a.length()).mapNotNull { i ->
            val o = a.getJSONObject(i)
            val action = GestureAction.decode(o.getString("action")) ?: return@mapNotNull null
            val pts = GestureRecognizer.decode(o.getString("points")).takeIf { it.size == GestureRecognizer.SAMPLES } ?: return@mapNotNull null
            Gesture(o.getString("id"), action, pts)
        }
    }.getOrDefault(emptyList())
}
