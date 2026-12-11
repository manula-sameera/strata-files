package dev.strata.files.vfs

/**
 * Runs [block] for a side effect whose failure does not matter: closing a connection that may already be dead,
 * deleting a half-written file, unregistering a listener that may never have been registered. Exceptions are
 * dropped on purpose; errors such as [OutOfMemoryError] still propagate. Use `runCatching` instead when the
 * outcome is needed.
 */
inline fun bestEffort(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
        // failure is acceptable here
    }
}
