package dev.strata.files.data

import android.content.Context
import androidx.core.content.edit
import dev.strata.files.vfs.VfsPath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** The seven colour labels, in menu order. Users can rename them; the colour stays. */
enum class LabelColor(val defaultName: String) { RED("Red"), ORANGE("Orange"), YELLOW("Yellow"), GREEN("Green"), BLUE("Blue"), PURPLE("Purple"), GREY("Grey") }

/** Labels on one item, as a bit set: bit 0 is the favourite star, bit n+1 is [LabelColor] n. */
@JvmInline
value class LabelMark(val bits: Int) {
    val favourite: Boolean get() = bits and 1 != 0
    val colors: List<LabelColor> get() = LabelColor.entries.filter { has(it) }
    val isEmpty: Boolean get() = bits == 0

    fun has(color: LabelColor) = bits and bit(color) != 0
    fun with(color: LabelColor, on: Boolean) = LabelMark(if (on) bits or bit(color) else bits and bit(color).inv())
    fun withFavourite(on: Boolean) = LabelMark(if (on) bits or 1 else bits and 1.inv())

    companion object {
        fun bit(color: LabelColor) = 1 shl (color.ordinal + 1)
    }
}

/** Pure label bookkeeping, kept apart from storage so it can be unit-tested. */
object LabelMaps {
    /** [from] moved or renamed to [to]: it and everything under it keep their labels at the new place. */
    fun moved(marks: Map<String, Int>, from: VfsPath, to: VfsPath): Map<String, Int> {
        val old = from.toString()
        val prefix = "$old/"
        if (marks.keys.none { it == old || it.startsWith(prefix) }) return marks
        val new = to.toString()
        return marks.entries.associate { (k, v) ->
            when {
                k == old -> new to v
                k.startsWith(prefix) -> (new + k.substring(old.length)) to v
                else -> k to v
            }
        }
    }

    /** Several moves at once, as a batch rename makes them: swaps (a→b, b→a) keep each item's own labels. */
    fun movedAll(marks: Map<String, Int>, moves: List<Pair<VfsPath, VfsPath>>): Map<String, Int> {
        if (moves.isEmpty()) return marks
        val pairs = moves.map { (f, t) -> f.toString() to t.toString() }
        return marks.entries.associate { (k, v) ->
            val hit = pairs.firstOrNull { (f, _) -> k == f || k.startsWith("$f/") }
            (if (hit == null) k else hit.second + k.substring(hit.first.length)) to v
        }
    }

    /** Drops [paths] and everything under them. */
    fun removed(marks: Map<String, Int>, paths: Collection<VfsPath>): Map<String, Int> {
        val keys = paths.map { it.toString() }
        return marks.filterKeys { k -> keys.none { p -> k == p || k.startsWith("$p/") } }
    }

    fun encode(marks: Map<String, Int>): String = marks.entries.joinToString("\n") { (k, v) -> "$v\t$k" }

    fun decode(text: String): Map<String, Int> = text.lineSequence().mapNotNull { line ->
        val tab = line.indexOf('\t')
        if (tab <= 0) return@mapNotNull null
        val bits = line.substring(0, tab).toIntOrNull()?.takeIf { it != 0 } ?: return@mapNotNull null
        val key = line.substring(tab + 1).takeIf { "://" in it } ?: return@mapNotNull null
        key to bits
    }.toMap(LinkedHashMap())
}

/**
 * Colour labels and favourites for files and folders on any backend, keyed by their [VfsPath]. Kept in a small
 * file in the app's private storage; the label names in SharedPreferences.
 */
class LabelStore(context: Context, private val scope: CoroutineScope) {
    private val file = File(context.filesDir, "labels.tsv")
    private val prefs = context.getSharedPreferences("labels", Context.MODE_PRIVATE)
    private val writeLock = Mutex()

    private val _marks = MutableStateFlow<Map<String, Int>>(emptyMap())
    val marks: StateFlow<Map<String, Int>> = _marks.asStateFlow()

    private val _names = MutableStateFlow(LabelColor.entries.map { prefs.getString(it.name, null) ?: it.defaultName })
    val names: StateFlow<List<String>> = _names.asStateFlow()

    init {
        scope.launch(Dispatchers.IO) {
            val loaded = runCatching { LabelMaps.decode(file.readText()) }.getOrDefault(emptyMap())
            // Changes made before the file was read win over it.
            _marks.update { loaded + it }
        }
    }

    fun markOf(path: VfsPath) = LabelMark(_marks.value[path.toString()] ?: 0)

    fun name(color: LabelColor) = _names.value[color.ordinal]

    /** Applies [change] to the labels of every path in [paths]. */
    fun change(paths: Collection<VfsPath>, change: (LabelMark) -> LabelMark) = edit { m ->
        val next = LinkedHashMap(m)
        for (p in paths) {
            val key = p.toString()
            val mark = change(LabelMark(m[key] ?: 0))
            if (mark.isEmpty) next.remove(key) else next[key] = mark.bits
        }
        next
    }

    fun moved(from: VfsPath, to: VfsPath) = edit { LabelMaps.moved(it, from, to) }

    fun movedAll(moves: List<Pair<VfsPath, VfsPath>>) = edit { LabelMaps.movedAll(it, moves) }

    fun removed(paths: Collection<VfsPath>) = edit { LabelMaps.removed(it, paths) }

    fun rename(color: LabelColor, name: String) {
        val clean = name.trim().take(24).ifEmpty { color.defaultName }
        prefs.edit { putString(color.name, clean) }
        _names.update { it.toMutableList().also { l -> l[color.ordinal] = clean } }
    }

    /** Paths carrying [color], or favourites when [color] is null. */
    fun pathsWith(color: LabelColor?): List<VfsPath> {
        val bit = color?.let(LabelMark::bit) ?: 1
        return _marks.value.filterValues { it and bit != 0 }.keys.mapNotNull { runCatching { VfsPath.parse(it) }.getOrNull() }
    }

    private fun edit(transform: (Map<String, Int>) -> Map<String, Int>) {
        _marks.update(transform)
        scope.launch(Dispatchers.IO) {
            writeLock.withLock {
                val tmp = File(file.parentFile, "labels.tsv.tmp")
                val _ = runCatching {
                    tmp.writeText(LabelMaps.encode(_marks.value))
                    if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
                }
            }
        }
    }
}
