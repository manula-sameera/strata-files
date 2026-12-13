package dev.strata.files.rename

import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.VfsProvider
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.Locale

/** A file or folder to rename; [taken] is the date a photo or video was taken, when known. */
data class RenameItem(val entry: VfsEntry, val taken: Long? = null)

enum class RenameStatus {
    /** Will be renamed. */
    OK,
    /** The new name is the old name. */
    UNCHANGED,
    /** The new name is empty or not allowed on shared storage. */
    INVALID,
    /** Two items in the batch would get the same name. */
    DUPLICATE,
    /** Another item in the folder already has the new name. */
    EXISTS,
}

data class RenamePlan(
    val item: RenameItem,
    val newName: String,
    val status: RenameStatus,
    /** Short reason for [RenameStatus.INVALID]. */
    val problem: String? = null,
) {
    val oldName: String get() = item.entry.name
    val path: VfsPath get() = item.entry.path
}

data class RenamePreview(val plans: List<RenamePlan>) {
    val ready: List<RenamePlan> get() = plans.filter { it.status == RenameStatus.OK }
    val problems: Int get() = plans.count { it.status != RenameStatus.OK && it.status != RenameStatus.UNCHANGED }
}

/** A rename that was done, kept so it can be undone. */
data class RenameDone(val newPath: VfsPath, val oldName: String)

data class RenameOutcome(val result: OperationResult, val done: List<RenameDone>)

object BatchRename {
    private const val MAX_NAME_BYTES = 255
    private const val FORBIDDEN = "\\/:*?\"<>|"

    /**
     * Works out every new name and flags problems, without touching any file.
     *
     * [siblings] lists the names already in each folder that holds an item; folders not given are
     * taken to hold only the items. [caseInsensitive] treats "A.jpg" and "a.jpg" as the same name,
     * as shared storage, FAT/exFAT cards, SMB and most cloud drives do.
     *
     * Throws [RenameRuleException] when [rules] can't be used (unknown field, bad regex...).
     */
    fun preview(
        items: List<RenameItem>,
        rules: RenameRules,
        siblings: Map<VfsPath, Collection<String>> = emptyMap(),
        caseInsensitive: Boolean = true,
    ): RenamePreview {
        val builder = NameBuilder(rules)
        val perFolder = HashMap<VfsPath?, Long>()
        var global = 0L
        val drafts = items.map { item ->
            val parent = item.entry.path.parent
            val index = if (rules.counterPerFolder) perFolder.merge(parent, 1L, Long::plus)!! - 1 else global++
            val name = builder.build(item, rules.counterStart + index * rules.counterStep)
            val problem = problemWith(name)
            when {
                problem != null -> RenamePlan(item, name, RenameStatus.INVALID, problem)
                name == item.entry.name -> RenamePlan(item, name, RenameStatus.UNCHANGED)
                else -> RenamePlan(item, name, RenameStatus.OK)
            }
        }.toMutableList()

        fun key(name: String) = if (caseInsensitive) name.lowercase(Locale.ROOT) else name
        val batchPaths = items.map { it.entry.path }.toSet()
        // Names in each folder that don't belong to an item of the batch.
        val fixed = HashMap<VfsPath?, MutableSet<String>>()
        for ((dir, names) in siblings) {
            val set = fixed.getOrPut(dir) { HashSet() }
            for (n in names) if (dir.child(n) !in batchPaths) set += key(n)
        }

        // An item that won't move keeps its name taken, which can in turn block another item, so repeat.
        var changed = true
        while (changed) {
            changed = false
            val taken = HashMap<VfsPath?, MutableSet<String>>()
            for ((dir, set) in fixed) taken[dir] = HashSet(set)
            for (p in drafts) if (p.status != RenameStatus.OK) taken.getOrPut(p.path.parent) { HashSet() } += key(p.oldName)
            val targets = drafts.filter { it.status == RenameStatus.OK }
                .groupingBy { it.path.parent to key(it.newName) }.eachCount()
            for (i in drafts.indices) {
                val p = drafts[i]
                if (p.status != RenameStatus.OK) continue
                val dir = p.path.parent
                val status = when {
                    (targets[dir to key(p.newName)] ?: 0) > 1 -> RenameStatus.DUPLICATE
                    taken[dir]?.contains(key(p.newName)) == true -> RenameStatus.EXISTS
                    else -> null
                }
                if (status != null) { drafts[i] = p.copy(status = status); changed = true }
            }
        }
        return RenamePreview(drafts)
    }

    /** Why [name] can't be used, or null when it can. */
    fun problemWith(name: String): String? = when {
        name.isBlank() -> "Name is empty"
        name == "." || name == ".." -> "Name is not allowed"
        name.any { it in FORBIDDEN || it < ' ' } -> "Can't contain \\ / : * ? \" < > |"
        name.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES -> "Name is too long"
        name.endsWith(' ') || name.startsWith(' ') -> "Starts or ends with a space"
        else -> null
    }

    /**
     * Renames every [RenameStatus.OK] plan. Items whose new name is still held by another item of the
     * batch (swaps, cycles, case-only changes) go through a temporary name first. A failed item is
     * reported and the rest carry on; an item stuck on its temporary name is put back where possible.
     */
    suspend fun apply(
        plans: List<RenamePlan>,
        providerFor: (VfsPath) -> VfsProvider,
        caseInsensitive: Boolean = true,
        onProgress: (OperationProgress) -> Unit = {},
    ): RenameOutcome {
        val todo = plans.filter { it.status == RenameStatus.OK && it.newName != it.oldName }
        fun key(dir: VfsPath?, name: String) = dir to if (caseInsensitive) name.lowercase(Locale.ROOT) else name
        val held = todo.map { key(it.path.parent, it.oldName) }.toSet()
        val (viaTemp, direct) = todo.partition { key(it.path.parent, it.newName) in held }

        val done = mutableListOf<RenameDone>()
        val failures = mutableListOf<Pair<VfsPath, String>>()
        var count = 0
        fun step(name: String) = onProgress(OperationProgress(currentName = name, filesDone = count, filesTotal = todo.size))

        for (p in direct) {
            currentCoroutineContext().ensureActive()
            step(p.oldName)
            try {
                val to = providerFor(p.path).rename(p.path, p.newName)
                done += RenameDone(to, p.oldName)
            } catch (e: Exception) {
                failures += p.path to message(e)
            }
            count++
        }

        // Phase one moves every held name out of the way; phase two gives each its new name.
        val stamp = java.lang.Long.toHexString(System.nanoTime())
        val parked = mutableListOf<Pair<RenamePlan, VfsPath>>()
        // Last chance to stop: once names are parked, both phases run to the end.
        currentCoroutineContext().ensureActive()
        viaTemp.forEachIndexed { i, p ->
            try {
                parked += p to providerFor(p.path).rename(p.path, ".strata-rename-$stamp-$i")
            } catch (e: Exception) {
                failures += p.path to message(e)
                count++
            }
        }
        for ((p, temp) in parked) {
            step(p.oldName)
            val provider = providerFor(temp)
            try {
                val to = provider.rename(temp, p.newName)
                done += RenameDone(to, p.oldName)
            } catch (e: Exception) {
                failures += p.path to message(e)
                try { provider.rename(temp, p.oldName) } catch (_: Exception) {
                    failures += temp to "Left as ${temp.name}"
                }
            }
            count++
        }
        step("")
        return RenameOutcome(OperationResult(done.size, 0, failures), done)
    }

    /** Puts back the names from an earlier [apply]. */
    suspend fun undo(done: List<RenameDone>, providerFor: (VfsPath) -> VfsProvider, caseInsensitive: Boolean = true): RenameOutcome {
        val plans = done.map { d ->
            val entry = VfsEntry(d.newPath, isDirectory = false, size = 0, lastModified = 0)
            RenamePlan(RenameItem(entry), d.oldName, RenameStatus.OK)
        }
        return apply(plans, providerFor, caseInsensitive)
    }

    private fun message(e: Exception) = (e as? VfsException)?.message ?: e.message ?: "Rename failed"
}
