package dev.strata.files.analyzer

import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.isAncestorOrSelfOf
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class JunkKind { EMPTY_FOLDER, CACHE, THUMBNAILS, APK, TEMP }

/** Something the user can probably delete. [bytes] is the whole subtree for folders. */
data class JunkItem(val entry: VfsEntry, val kind: JunkKind, val bytes: Long)

data class FolderSize(val path: VfsPath, val bytes: Long, val files: Int)

/**
 * One folder of the scanned tree. [files] and [folders] count everything below (recursively);
 * [children] are the subfolders, biggest first.
 */
data class FolderNode(
    val path: VfsPath,
    val name: String,
    val bytes: Long,
    val files: Int,
    val folders: Int,
    val children: List<FolderNode>,
)

/** The node for [path] in this tree, or null. */
fun FolderNode.find(path: VfsPath): FolderNode? {
    if (this.path == path) return this
    for (c in children) {
        if (c.path.isAncestorOrSelfOf(path)) return c.find(path)
    }
    return null
}

/**
 * A copy without the folders in [paths] (and what is below them). Their bytes and counts are subtracted from every
 * ancestor, as are the files in [removedFileBytes] (path to size) from their parent chain. Only changed branches are rebuilt.
 */
fun FolderNode.without(paths: Collection<VfsPath>, removedFileBytes: Map<VfsPath, Long> = emptyMap()): FolderNode {
    // A file inside a removed folder is already counted in that folder.
    val files = removedFileBytes.filterKeys { f -> paths.none { it.isAncestorOrSelfOf(f) } }
    if (paths.isEmpty() && files.isEmpty()) return this

    fun rebuild(n: FolderNode): FolderNode {
        var bytes = n.bytes
        var fileCount = n.files
        var folderCount = n.folders
        var changed = false
        val kept = ArrayList<FolderNode>(n.children.size)
        for (c in n.children) {
            if (c.path in paths) {
                bytes -= c.bytes; fileCount -= c.files; folderCount -= 1 + c.folders
                changed = true
            } else if (paths.any { c.path.isAncestorOrSelfOf(it) } || files.keys.any { c.path.isAncestorOrSelfOf(it) }) {
                val r = rebuild(c)
                bytes -= c.bytes - r.bytes; fileCount -= c.files - r.files; folderCount -= c.folders - r.folders
                kept += r
                changed = true
            } else {
                kept += c
            }
        }
        for ((f, size) in files) {
            if (f.parent == n.path) { bytes -= size; fileCount--; changed = true }
        }
        if (!changed) return n
        return n.copy(bytes = bytes, files = fileCount, folders = folderCount, children = kept.sortedByDescending { it.bytes })
    }
    return rebuild(this)
}

/**
 * A copy with the folder at [node]'s path replaced by [node] (a fresh scan of that folder), its ancestors taking
 * the difference in bytes and counts. Null when this tree has no folder at that path.
 */
fun FolderNode.replacing(node: FolderNode): FolderNode? {
    fun rebuild(n: FolderNode): FolderNode? {
        if (n.path == node.path) return node.copy(name = n.name)
        val i = n.children.indexOfFirst { it.path.isAncestorOrSelfOf(node.path) }
        if (i < 0) return null
        val old = n.children[i]
        val new = rebuild(old) ?: return null
        val children = n.children.toMutableList().also { it[i] = new }.sortedByDescending { it.bytes }
        return n.copy(
            bytes = n.bytes - old.bytes + new.bytes,
            files = n.files - old.files + new.files,
            folders = n.folders - old.folders + new.folders,
            children = children,
        )
    }
    return rebuild(this)
}

/** The deepest folder of this tree that is [path] or holds it, or null when [path] is outside the tree. */
fun FolderNode.deepestFolderOf(path: VfsPath): FolderNode? {
    if (!this.path.isAncestorOrSelfOf(path)) return null
    for (c in children) {
        if (c.path.isAncestorOrSelfOf(path)) return c.deepestFolderOf(path)
    }
    return this
}

data class ScanProgress(val folders: Int, val files: Int, val bytes: Long, val current: String)

data class ScanOptions(
    /** How many of the largest files to keep. */
    val largestCount: Int = 100,
    /** Files at least this big count as "large" in the summary. */
    val largeFileBytes: Long = 100L * 1024 * 1024,
    /** Files modified within this window are "new". */
    val newWithinMillis: Long = 7L * 24 * 3600 * 1000,
    val maxNewFiles: Int = 500,
    /** How many entries the "biggest folders" list holds. */
    val folderCount: Int = 10,
    /** Folders never entered (the recycle bin lives in `.strata`). */
    val skipDirNames: Set<String> = setOf(".strata"),
    /**
     * Top-level folders never reported as empty: Android and apps expect them to exist.
     * Anything under `Android/` is never reported as empty either.
     */
    val keepEmptyNames: Set<String> = STANDARD_FOLDERS,
    val now: Long = System.currentTimeMillis(),
) {
    companion object {
        val STANDARD_FOLDERS = setOf(
            "Alarms", "Android", "Audiobooks", "DCIM", "Documents", "Download", "Movies", "Music",
            "Notifications", "Pictures", "Podcasts", "Recordings", "Ringtones",
        )
    }
}

data class ScanReport(
    val root: VfsPath,
    val scannedAt: Long,
    val totalFiles: Int,
    val totalFolders: Int,
    val totalBytes: Long,
    /** Biggest files first, at most [ScanOptions.largestCount]. */
    val largestFiles: List<VfsEntry>,
    /** Files of at least [ScanOptions.largeFileBytes]. */
    val largeFileCount: Int,
    val largeFileBytes: Long,
    /** Folders that hold most of the space; see [StorageAnalyzer.biggestFolders]. */
    val biggestFolders: List<FolderSize>,
    val junk: List<JunkItem>,
    /** Newest first. */
    val newFiles: List<VfsEntry>,
    /** Files that share their size with at least one other file: the input for [StorageAnalyzer.findDuplicates]. */
    val sameSizeGroups: List<List<VfsEntry>>,
    /** Folders that could not be listed (permission denied, I/O error). */
    val unreadableFolders: Int,
    /** Folder sizes for drilling down; the root is [root]. */
    val tree: FolderNode,
) {
    val junkBytes: Long get() = junk.sumOf { it.bytes }
    val newFileBytes: Long get() = newFiles.sumOf { it.size }
}

/**
 * Walks a folder tree on any [Vfs] backend (local, root, SMB, SFTP...) and reports what uses the space.
 * Blocking I/O: call from an IO dispatcher. Cancelling the calling coroutine stops the walk.
 */
class StorageAnalyzer(private val vfs: Vfs) {

    private class Node(val entry: VfsEntry, val depth: Int) {
        var bytes = 0L
        var files = 0
        val subfolders = mutableListOf<Node>()
    }

    suspend fun scan(
        root: VfsPath,
        options: ScanOptions = ScanOptions(),
        onProgress: (ScanProgress) -> Unit = {},
    ): ScanReport {
        val provider = vfs.provider(root)
        val rootEntry = provider.stat(root) ?: VfsEntry(root, isDirectory = true, size = 0, lastModified = 0)
        val largest = TopN<VfsEntry>(options.largestCount, compareBy { it.size })
        val newest = TopN<VfsEntry>(options.maxNewFiles, compareBy { it.lastModified })
        val bySize = HashMap<Long, MutableList<VfsEntry>>()
        val junk = mutableListOf<JunkItem>()
        var files = 0
        var folders = 0
        var bytes = 0L
        var largeCount = 0
        var largeBytes = 0L
        var unreadable = 0
        val newSince = options.now - options.newWithinMillis

        /** [insideJunk]: a cache/thumbnail folder above already counts everything below. */
        suspend fun walk(node: Node, insideJunk: Boolean) {
            currentCoroutineContext().ensureActive()
            folders++
            onProgress(ScanProgress(folders, files, bytes, node.entry.path.path))
            val children = try {
                vfs.provider(node.entry.path).list(node.entry.path)
            } catch (e: Exception) {
                unreadable++
                return
            }
            for (child in children) {
                if (child.isDirectory) {
                    if (child.name in options.skipDirNames) continue
                    val sub = Node(child, node.depth + 1)
                    val kind = if (insideJunk) null else folderJunkKind(child.path)
                    walk(sub, insideJunk || kind != null)
                    node.subfolders += sub
                    node.bytes += sub.bytes
                    node.files += sub.files
                    if (kind != null && (sub.files > 0)) junk += JunkItem(child, kind, sub.bytes)
                } else {
                    files++
                    bytes += child.size
                    node.files++
                    node.bytes += child.size
                    largest.offer(child)
                    if (child.size >= options.largeFileBytes) {
                        largeCount++
                        largeBytes += child.size
                    }
                    if (child.lastModified >= newSince && child.lastModified <= options.now + 60_000) newest.offer(child)
                    if (child.size > 0) bySize.getOrPut(child.size) { mutableListOf() } += child
                    if (!insideJunk) fileJunkKind(child)?.let { junk += JunkItem(child, it, child.size) }
                }
            }
        }

        val rootNode = Node(rootEntry, 0)
        walk(rootNode, insideJunk = false)
        collectEmpty(rootNode, options, junk)

        return ScanReport(
            root = root,
            scannedAt = options.now,
            totalFiles = files,
            totalFolders = folders - 1,
            totalBytes = bytes,
            largestFiles = largest.sortedDescending(),
            largeFileCount = largeCount,
            largeFileBytes = largeBytes,
            biggestFolders = biggestFolders(rootNode, options.folderCount),
            junk = junk.sortedByDescending { it.bytes },
            newFiles = newest.sortedDescending(),
            sameSizeGroups = bySize.values.filter { it.size > 1 }.sortedByDescending { it.first().size * (it.size - 1) },
            unreadableFolders = unreadable,
            tree = rootNode.toFolderNode(),
        )
    }

    private fun Node.toFolderNode(): FolderNode {
        val kids = subfolders.map { it.toFolderNode() }.sortedByDescending { it.bytes }
        return FolderNode(entry.path, entry.name, bytes, files, kids.sumOf { 1 + it.folders }, kids)
    }

    /**
     * Groups byte-identical files. Candidates are compared by size first, then by a SHA-256 of their first
     * 16 KiB, and only the files still matching are hashed in full. Files that can't be read are left out.
     * [onProgress] gets (bytes read, upper bound of bytes to read).
     */
    suspend fun findDuplicates(
        sameSizeGroups: List<List<VfsEntry>>,
        onProgress: (done: Long, total: Long) -> Unit = { _, _ -> },
    ): List<DuplicateGroup> {
        // Each file is read once for the head hash and, if still matching, again in full.
        val total = sameSizeGroups.sumOf { g -> g.sumOf { minOf(it.size, HEAD_BYTES) + if (it.size > HEAD_BYTES) it.size else 0L } }
        var done = 0L
        val out = mutableListOf<DuplicateGroup>()
        for (group in sameSizeGroups) {
            currentCoroutineContext().ensureActive()
            val size = group.first().size
            val byHead = group.groupByHash(HEAD_BYTES) { n -> done += n; onProgress(done, total) }
            for (sameHead in byHead.values) {
                if (sameHead.size < 2) continue
                if (size <= HEAD_BYTES) {
                    out += DuplicateGroup(size, sameHead.first().second, sameHead.map { it.first })
                    continue
                }
                val full = sameHead.map { it.first }.groupByHash(Long.MAX_VALUE) { n -> done += n; onProgress(done, total) }
                full.values.filter { it.size > 1 }.forEach { same -> out += DuplicateGroup(size, same.first().second, same.map { it.first }) }
            }
        }
        onProgress(total, total)
        return out.sortedByDescending { it.reclaimableBytes }
    }

    /** Hash of each readable file's first [limit] bytes, grouped by hash. */
    private suspend fun List<VfsEntry>.groupByHash(limit: Long, onBytes: (Int) -> Unit): Map<String, List<Pair<VfsEntry, String>>> {
        val hashed = mapNotNull { e ->
            val h = try {
                FileHash.sha256(vfs.provider(e.path).openInput(e.path), limit, onBytes)
            } catch (ex: java.io.IOException) {
                null
            } catch (ex: dev.strata.files.vfs.VfsException) {
                null
            }
            h?.let { e to it }
        }
        return hashed.groupBy { it.second }
    }

    private fun folderJunkKind(path: VfsPath): JunkKind? {
        val name = path.name
        if (name.equals(".thumbnails", ignoreCase = true)) return JunkKind.THUMBNAILS
        if (name == "cache" || name == ".cache" || name == "code_cache") {
            // Android/data/<package>/cache: an app's external cache, safe to clear.
            val segments = path.path.split('/')
            val i = segments.lastIndex
            if (i >= 3 && segments[i - 2] == "data" && segments[i - 3] == "Android") return JunkKind.CACHE
        }
        return null
    }

    private fun fileJunkKind(e: VfsEntry): JunkKind? {
        val lower = e.name.lowercase()
        return when {
            lower.endsWith(".apk") || lower.endsWith(".apks") || lower.endsWith(".xapk") -> JunkKind.APK
            lower.endsWith(".tmp") || lower == "thumbs.db" || lower == ".ds_store" || lower == "desktop.ini" -> JunkKind.TEMP
            else -> null
        }
    }

    /** Adds the topmost folders that hold no files at all (only empty folders, or nothing). */
    private fun collectEmpty(root: Node, options: ScanOptions, out: MutableList<JunkItem>) {
        val alreadyJunk = out.mapTo(HashSet()) { it.entry.path }
        fun visit(n: Node, underAndroid: Boolean) {
            for (sub in n.subfolders) {
                if (sub.entry.path in alreadyJunk) continue
                val protected = underAndroid || (n === root && sub.entry.name in options.keepEmptyNames)
                if (sub.files == 0 && !protected) {
                    out += JunkItem(sub.entry, JunkKind.EMPTY_FOLDER, 0)
                } else {
                    visit(sub, underAndroid || (n === root && sub.entry.name == "Android"))
                }
            }
        }
        visit(root, false)
    }

    /**
     * The folders that hold the space, for the "Biggest folders" list. Starts from the root's subfolders and,
     * while one subfolder holds at least [DOMINANT] of a folder's bytes, shows that subfolder instead
     * (so `DCIM` becomes `DCIM/Camera`).
     */
    private fun biggestFolders(root: Node, limit: Int): List<FolderSize> =
        root.subfolders.map { start ->
            var n = start
            while (true) {
                val top = n.subfolders.maxByOrNull { it.bytes } ?: break
                if (n.bytes == 0L || top.bytes < n.bytes * DOMINANT) break
                n = top
            }
            FolderSize(n.entry.path, n.bytes, n.files)
        }.filter { it.bytes > 0 }.sortedByDescending { it.bytes }.take(limit)

    companion object {
        const val HEAD_BYTES = 16L * 1024
        private const val DOMINANT = 0.7
    }
}

data class DuplicateGroup(val size: Long, val sha256: String, val files: List<VfsEntry>) {
    /** Space freed by keeping one copy. */
    val reclaimableBytes: Long get() = size * (files.size - 1)
}

/** Keeps the [n] greatest items seen; O(log n) per offer. */
internal class TopN<T>(private val n: Int, private val comparator: Comparator<T>) {
    private val heap = java.util.PriorityQueue(maxOf(1, n), comparator)

    fun offer(item: T) {
        if (n <= 0) return
        if (heap.size < n) heap.add(item)
        else if (comparator.compare(item, heap.peek()) > 0) {
            heap.poll()
            heap.add(item)
        }
    }

    fun sortedDescending(): List<T> = heap.sortedWith(comparator.reversed())
}
