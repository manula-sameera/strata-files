package dev.strata.files.analyzer

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.InputStream
import java.security.MessageDigest

internal object FileHash {
    /** SHA-256 of at most [limit] bytes of [input], as hex. Closes the stream; checks for cancellation. */
    suspend fun sha256(input: InputStream, limit: Long, onBytes: (Int) -> Unit = {}): String {
        val digest = MessageDigest.getInstance("SHA-256")
        input.use { stream ->
            val buf = ByteArray(64 * 1024)
            var left = limit
            while (left > 0) {
                currentCoroutineContext().ensureActive()
                val n = stream.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                digest.update(buf, 0, n)
                left -= n
                onBytes(n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
