package dev.strata.files.vfs

import java.io.InputStream
import java.security.MessageDigest

enum class HashAlgorithm(val jcaName: String, val label: String) {
    MD5("MD5", "MD5"),
    SHA1("SHA-1", "SHA-1"),
    SHA256("SHA-256", "SHA-256"),
    SHA512("SHA-512", "SHA-512"),
}

object Checksums {
    /** Hashes [input] with several algorithms in one pass. Closes the stream. */
    fun compute(input: InputStream, algorithms: Collection<HashAlgorithm>, onBytes: (Long) -> Unit = {}): Map<HashAlgorithm, String> {
        val digests = algorithms.associateWith { MessageDigest.getInstance(it.jcaName) }
        input.use { stream ->
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = stream.read(buf)
                if (n < 0) break
                digests.values.forEach { it.update(buf, 0, n) }
                total += n
                onBytes(total)
            }
        }
        return digests.mapValues { (_, d) -> d.digest().toHex() }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}
