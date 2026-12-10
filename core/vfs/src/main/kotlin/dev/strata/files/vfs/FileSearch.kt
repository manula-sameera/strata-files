package dev.strata.files.vfs

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

data class SearchQuery(
    /** Case-insensitive substring, or a glob when it contains `*` or `?`. Empty matches everything. */
    val text: String = "",
    val categories: Set<FileCategory> = emptySet(),
    val minSize: Long? = null,
    val maxSize: Long? = null,
    val modifiedAfter: Long? = null,
    val includeHidden: Boolean = false,
    val recursive: Boolean = true,
) {
    private val glob: Regex? = if ('*' in text || '?' in text) {
        Regex(
            text.map { c ->
                when (c) {
                    '*' -> ".*"
                    '?' -> "."
                    else -> Regex.escape(c.toString())
                }
            }.joinToString(""),
            RegexOption.IGNORE_CASE,
        )
    } else {
        null
    }

    fun matches(e: VfsEntry): Boolean {
        if (!includeHidden && e.isHidden) return false
        if (text.isNotEmpty()) {
            val ok = glob?.matches(e.name) ?: e.name.contains(text, ignoreCase = true)
            if (!ok) return false
        }
        if (categories.isNotEmpty() && FileTypes.category(e) !in categories) return false
        if (minSize != null && (e.isDirectory || e.size < minSize)) return false
        if (maxSize != null && (e.isDirectory || e.size > maxSize)) return false
        if (modifiedAfter != null && e.lastModified < modifiedAfter) return false
        return true
    }
}

class FileSearch(private val vfs: Vfs, private val skipDirNames: Set<String> = setOf(".strata")) {
    /** Depth-first walk of [root]. Unreadable folders are skipped. Cancel the collector to stop. */
    fun search(root: VfsPath, query: SearchQuery): Flow<VfsEntry> = flow {
        val stack = ArrayDeque<VfsPath>().apply { addLast(root) }
        while (stack.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val dir = stack.removeLast()
            val children = runCatching { vfs.provider(dir).list(dir) }.getOrNull() ?: continue
            for (e in children) {
                if (query.matches(e)) emit(e)
                if (e.isDirectory && query.recursive && e.name !in skipDirNames &&
                    (query.includeHidden || !e.isHidden)
                ) {
                    stack.addLast(e.path)
                }
            }
        }
    }
}
