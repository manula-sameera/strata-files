package dev.strata.files.archive

import com.github.junrar.Archive
import com.github.junrar.rarfile.FileHeader
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.FileHeader as ZipHeader
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.PasswordRequiredException as CompressPasswordRequired
import dev.strata.files.vfs.VfsException
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.InputStream

object Archives {
    /** Opens [file] for reading. Throws [PasswordRequiredException] when a password is needed and missing or wrong. */
    fun open(file: File, password: CharArray? = null, format: ArchiveFormat? = null): ArchiveReader {
        val f = format ?: ArchiveFormat.of(file) ?: throw VfsException("Strata can't open ${file.name} as an archive")
        return when (f) {
            ArchiveFormat.ZIP -> ZipReader(file, password)
            ArchiveFormat.SEVEN_Z -> SevenZReader(file, password)
            ArchiveFormat.RAR -> RarReader(file)
            ArchiveFormat.TAR, ArchiveFormat.TAR_GZ, ArchiveFormat.TAR_BZ2, ArchiveFormat.TAR_XZ -> TarReader(file, f)
            ArchiveFormat.GZ, ArchiveFormat.BZ2, ArchiveFormat.XZ -> SingleFileReader(file, f)
        }
    }

    /** True when opening or extracting [file] will need a password. */
    fun needsPassword(file: File): Boolean = when (ArchiveFormat.of(file)) {
        ArchiveFormat.ZIP -> runCatching { ZipFile(file).use { it.isEncrypted } }.getOrDefault(false)
        ArchiveFormat.SEVEN_Z -> try {
            SevenZReader(file, null).use { r -> r.entries(); false }
        } catch (e: PasswordRequiredException) {
            true
        }
        ArchiveFormat.RAR -> runCatching { Archive(file).use { a -> a.isEncrypted || a.fileHeaders.any { it.isEncrypted } } }.getOrDefault(false)
        else -> false
    }

    internal fun decompressor(format: ArchiveFormat, raw: InputStream): InputStream {
        val b = BufferedInputStream(raw)
        return when (format) {
            ArchiveFormat.TAR_GZ, ArchiveFormat.GZ -> GzipCompressorInputStream.builder().setInputStream(b).setDecompressConcatenated(true).get()
            ArchiveFormat.TAR_BZ2, ArchiveFormat.BZ2 -> BZip2CompressorInputStream(b, true)
            ArchiveFormat.TAR_XZ, ArchiveFormat.XZ -> XZCompressorInputStream.builder().setInputStream(b).setDecompressConcatenated(true).get()
            else -> b
        }
    }
}

/** Keeps the archive stream open when a consumer closes an entry stream. */
private class NonClosing(input: InputStream) : FilterInputStream(input) {
    override fun close() = Unit
}

private class ZipReader(file: File, password: CharArray?) : ArchiveReader {
    private val zip = ZipFile(file, password)
    override val format = ArchiveFormat.ZIP
    private val headers: List<Pair<ArchiveEntry, ZipHeader>> by lazy {
        zip.fileHeaders.mapNotNull { h ->
            val path = EntryPaths.sanitize(h.fileName) ?: return@mapNotNull null
            ArchiveEntry(path, h.isDirectory, h.uncompressedSize, h.lastModifiedTimeEpoch, h.isEncrypted) to h
        }
    }

    override fun entries() = EntryPaths.withImpliedFolders(headers.map { it.first })

    override fun open(entry: ArchiveEntry): InputStream {
        val h = headers.firstOrNull { it.first.path == entry.path }?.second ?: throw IllegalArgumentException("no entry ${entry.path}")
        return try {
            zip.getInputStream(h)
        } catch (e: ZipException) {
            if (h.isEncrypted) throw PasswordRequiredException("Wrong or missing password") else throw e
        }
    }

    override fun forEachFile(visitor: (ArchiveEntry, InputStream) -> Unit) {
        for ((e, _) in headers) if (!e.isDirectory) open(e).use { visitor(e, it) }
    }

    override fun close() = zip.close()
}

private class SevenZReader(file: File, password: CharArray?) : ArchiveReader {
    private val sz: SevenZFile = try {
        SevenZFile.builder().setFile(file).apply { if (password != null) setPassword(password) }.get()
    } catch (e: CompressPasswordRequired) {
        throw PasswordRequiredException()
    }
    override val format = ArchiveFormat.SEVEN_Z
    private val all: List<Pair<ArchiveEntry, SevenZArchiveEntry>> by lazy {
        sz.entries.mapNotNull { e ->
            val path = EntryPaths.sanitize(e.name) ?: return@mapNotNull null
            ArchiveEntry(path, e.isDirectory, if (e.hasStream()) e.size else 0, if (e.hasLastModifiedDate) e.lastModifiedDate.time else 0) to e
        }
    }

    override fun entries() = EntryPaths.withImpliedFolders(all.map { it.first })

    override fun open(entry: ArchiveEntry): InputStream {
        val e = all.firstOrNull { it.first.path == entry.path }?.second ?: throw IllegalArgumentException("no entry ${entry.path}")
        return wrap { sz.getInputStream(e) }
    }

    override fun forEachFile(visitor: (ArchiveEntry, InputStream) -> Unit) {
        val byEntry = all.associate { it.second to it.first }
        while (true) {
            val next = wrap { sz.nextEntry } ?: break
            val e = byEntry[next] ?: continue
            if (e.isDirectory || !next.hasStream()) continue
            val stream = object : InputStream() {
                override fun read(): Int = sz.read()
                override fun read(b: ByteArray, off: Int, len: Int): Int = sz.read(b, off, len)
            }
            visitor(e, stream)
        }
    }

    private inline fun <T> wrap(block: () -> T): T = try {
        block()
    } catch (e: CompressPasswordRequired) {
        throw PasswordRequiredException()
    }

    override fun close() = sz.close()
}

/** RAR 1.5–4.x via junrar. RAR5 archives are not supported by the library. */
private class RarReader(file: File) : ArchiveReader {
    private val rar = try {
        Archive(file)
    } catch (e: com.github.junrar.exception.UnsupportedRarVersionException) {
        throw UnsupportedOperationException("This RAR version (RAR5) can't be opened yet", e)
    }
    override val format = ArchiveFormat.RAR
    private val headers: List<Pair<ArchiveEntry, FileHeader>> by lazy {
        rar.fileHeaders.mapNotNull { h ->
            val path = EntryPaths.sanitize(h.fileName) ?: return@mapNotNull null
            ArchiveEntry(path, h.isDirectory, h.fullUnpackSize, h.mTime?.time ?: 0, h.isEncrypted) to h
        }
    }

    override fun entries() = EntryPaths.withImpliedFolders(headers.map { it.first })

    override fun open(entry: ArchiveEntry): InputStream {
        val h = headers.firstOrNull { it.first.path == entry.path }?.second ?: throw IllegalArgumentException("no entry ${entry.path}")
        if (h.isEncrypted) throw PasswordRequiredException("Encrypted RAR archives are not supported")
        return rar.getInputStream(h)
    }

    override fun forEachFile(visitor: (ArchiveEntry, InputStream) -> Unit) {
        for ((e, _) in headers) if (!e.isDirectory) open(e).use { visitor(e, it) }
    }

    override fun close() = rar.close()
}

/** tar, optionally compressed. Stream-only, so [open] rescans from the start. */
private class TarReader(private val file: File, override val format: ArchiveFormat) : ArchiveReader {
    private fun stream(): TarArchiveInputStream = TarArchiveInputStream(Archives.decompressor(format, FileInputStream(file)))

    private val cached: List<ArchiveEntry> by lazy {
        val out = mutableListOf<ArchiveEntry>()
        stream().use { t -> walk(t) { e, _ -> out += e; true } }
        out
    }

    private fun walk(t: ArchiveInputStream<*>, f: (ArchiveEntry, InputStream) -> Boolean) {
        while (true) {
            val raw = t.nextEntry ?: break
            val path = EntryPaths.sanitize(raw.name) ?: continue
            val e = ArchiveEntry(path, raw.isDirectory, if (raw.isDirectory) 0 else raw.size, raw.lastModifiedDate?.time ?: 0)
            if (!f(e, NonClosing(t))) break
        }
    }

    override fun entries() = EntryPaths.withImpliedFolders(cached)

    override fun open(entry: ArchiveEntry): InputStream {
        val t = stream()
        var found = false
        walk(t) { e, _ -> if (e.path == entry.path) { found = true; false } else true }
        if (!found) { t.close(); throw IllegalArgumentException("no entry ${entry.path}") }
        return t // positioned at the entry; closing it closes the file
    }

    override fun forEachFile(visitor: (ArchiveEntry, InputStream) -> Unit) {
        stream().use { t -> walk(t) { e, s -> if (!e.isDirectory) visitor(e, s); true } }
    }

    override fun close() = Unit
}

/** .gz / .bz2 / .xz holding one file. Size is unknown until decompressed, so it is reported as 0. */
private class SingleFileReader(private val file: File, override val format: ArchiveFormat) : ArchiveReader {
    private val entry = ArchiveEntry(ArchiveFormat.baseName(file.name), false, 0, file.lastModified())
    override fun entries() = listOf(entry)
    override fun open(entry: ArchiveEntry): InputStream = Archives.decompressor(format, FileInputStream(file))
    override fun forEachFile(visitor: (ArchiveEntry, InputStream) -> Unit) = open(entry).use { visitor(entry, it) }
    override fun close() = Unit
}
