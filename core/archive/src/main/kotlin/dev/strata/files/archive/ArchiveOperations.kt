package dev.strata.files.archive

import dev.strata.files.vfs.ConflictChoice
import dev.strata.files.vfs.ConflictDecision
import dev.strata.files.vfs.ConflictResolver
import dev.strata.files.vfs.FileOperations
import dev.strata.files.vfs.OperationProgress
import dev.strata.files.vfs.OperationResult
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsEntry
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.VfsProvider
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runBlocking
import net.lingala.zip4j.io.outputstream.ZipOutputStream
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Date
import dev.strata.files.vfs.bestEffort
import org.tukaani.xz.LZMA2Options

class ArchiveOperations(private val vfs: Vfs) {

    /**
     * Extracts [archive] (a local file) into [targetDir] on any backend.
     * [only] limits extraction to entries under these archive paths.
     */
    suspend fun extract(
        archive: File,
        password: CharArray?,
        targetDir: VfsPath,
        resolver: ConflictResolver,
        only: Set<String>? = null,
        onProgress: (OperationProgress) -> Unit = {},
    ): OperationResult {
        val dst = vfs.provider(targetDir)
        if (dst.stat(targetDir) == null) dst.createDirectory(targetDir)
        val ctx = currentCoroutineContext()
        return Archives.open(archive, password).use { reader ->
            fun wanted(path: String) = only == null || only.any { path == it || path.startsWith("$it/") }
            val entries = reader.entries().filter { wanted(it.path) }
            val files = entries.filterNot { it.isDirectory }
            var progress = OperationProgress(filesTotal = files.size, bytesTotal = files.sumOf { it.size })
            onProgress(progress)
            var sticky: ConflictDecision? = null
            var processed = 0
            var skipped = 0
            val failures = mutableListOf<Pair<VfsPath, String>>()

            fun target(path: String): VfsPath = path.split('/').fold(targetDir) { acc, seg -> acc.child(seg) }
            fun ensureDir(p: VfsPath) {
                val chain = generateSequence(p) { it.parent }.takeWhile { it != targetDir && it.path.length > targetDir.path.length }.toList().asReversed()
                for (d in chain) if (dst.stat(d) == null) dst.createDirectory(d)
            }

            entries.filter { it.isDirectory }.sortedBy { it.path.length }.forEach { ensureDir(target(it.path)) }

            reader.forEachFile { e, input ->
                ctx.ensureActive()
                if (!wanted(e.path)) return@forEachFile
                var out = target(e.path)
                out.parent?.let { ensureDir(it) }
                val existing = dst.stat(out)
                if (existing != null) {
                    val choice = sticky?.choice ?: runBlocking(ctx) {
                        resolver.resolve(VfsEntry(out, false, e.size, e.lastModified), existing)
                    }.also { if (it.applyToAll) sticky = it }.choice
                    when (choice) {
                        ConflictChoice.SKIP -> {
                            skipped++
                            progress = progress.copy(filesDone = progress.filesDone + 1, bytesDone = progress.bytesDone + e.size)
                            onProgress(progress)
                            return@forEachFile
                        }
                        ConflictChoice.REPLACE -> dst.delete(out, recursive = true)
                        ConflictChoice.KEEP_BOTH -> out = FileOperations.uniqueName(dst, out.parent!!, out.name)
                    }
                }
                progress = progress.copy(currentName = e.name)
                try {
                    val base = progress.bytesDone
                    dst.openOutput(out).use { o ->
                        copyStream(input, o) { n ->
                            ctx.ensureActive()
                            progress = progress.copy(bytesDone = base + n)
                            onProgress(progress)
                        }
                    }
                    processed++
                } catch (ex: PasswordRequiredException) {
                    throw ex
                } catch (ex: Exception) {
                    failures += out to (ex.message ?: ex.javaClass.simpleName)
                    bestEffort { dst.delete(out, recursive = false) }
                }
                progress = progress.copy(filesDone = progress.filesDone + 1)
                onProgress(progress)
            }
            OperationResult(processed, skipped, failures)
        }
    }

    /**
     * Packs [sources] (any backends) into the local file [output].
     * [password] is honoured for ZIP only (AES-256).
     */
    suspend fun compress(
        sources: List<VfsPath>,
        output: File,
        format: ArchiveFormat,
        password: CharArray? = null,
        level: Int = 6,
        onProgress: (OperationProgress) -> Unit = {},
    ): OperationResult {
        require(format.canWrite) { "${format.label} can't be created" }
        val ctx = currentCoroutineContext()
        // Flatten the trees first so progress has totals and entry names are relative to each source's parent.
        data class Item(val path: VfsPath, val provider: VfsProvider, val name: String, val entry: VfsEntry)
        val items = mutableListOf<Item>()
        fun walk(p: VfsProvider, e: VfsEntry, name: String) {
            items += Item(e.path, p, name, e)
            if (e.isDirectory) p.list(e.path).forEach { walk(p, it, "$name/${it.name}") }
        }
        for (s in sources) {
            val p = vfs.provider(s)
            walk(p, p.stat(s) ?: continue, s.name)
        }
        val files = items.filterNot { it.entry.isDirectory }
        var progress = OperationProgress(filesTotal = files.size, bytesTotal = files.sumOf { it.entry.size })
        onProgress(progress)
        output.parentFile?.mkdirs()

        fun pump(item: Item, out: OutputStream) {
            val base = progress.bytesDone
            progress = progress.copy(currentName = item.entry.name)
            item.provider.openInput(item.path).use { input ->
                copyStream(input, out) { n ->
                    ctx.ensureActive()
                    progress = progress.copy(bytesDone = base + n)
                    onProgress(progress)
                }
            }
            progress = progress.copy(filesDone = progress.filesDone + 1)
            onProgress(progress)
        }

        try {
            when (format) {
                ArchiveFormat.ZIP -> ZipOutputStream(BufferedOutputStream(FileOutputStream(output)), password?.takeIf { it.isNotEmpty() }).use { zos ->
                    for (item in items) {
                        val params = ZipParameters().apply {
                            fileNameInZip = if (item.entry.isDirectory) "${item.name}/" else item.name
                            lastModifiedFileTime = item.entry.lastModified
                            if (level <= 0) {
                                compressionMethod = CompressionMethod.STORE
                            } else {
                                compressionLevel = when {
                                    level <= 3 -> CompressionLevel.FASTEST
                                    level <= 7 -> CompressionLevel.NORMAL
                                    else -> CompressionLevel.MAXIMUM
                                }
                            }
                            if (password != null && password.isNotEmpty() && !item.entry.isDirectory) {
                                isEncryptFiles = true
                                encryptionMethod = EncryptionMethod.AES
                                aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                            }
                        }
                        zos.putNextEntry(params)
                        if (!item.entry.isDirectory) pump(item, zos)
                        zos.closeEntry()
                    }
                }
                ArchiveFormat.SEVEN_Z -> SevenZOutputFile(output).use { sz ->
                    for (item in items) {
                        val e = SevenZArchiveEntry().apply {
                            name = item.name
                            isDirectory = item.entry.isDirectory
                            setHasStream(!item.entry.isDirectory)
                            lastModifiedDate = Date(item.entry.lastModified)
                        }
                        sz.putArchiveEntry(e)
                        if (!item.entry.isDirectory) {
                            pump(item, object : OutputStream() {
                                override fun write(b: Int) = sz.write(b)
                                override fun write(b: ByteArray, off: Int, len: Int) = sz.write(b, off, len)
                            })
                        }
                        sz.closeArchiveEntry()
                    }
                }
                else -> {
                    val raw = BufferedOutputStream(FileOutputStream(output))
                    val compressed: OutputStream = when (format) {
                        ArchiveFormat.TAR_GZ -> GzipCompressorOutputStream(raw)
                        ArchiveFormat.TAR_BZ2 -> BZip2CompressorOutputStream(raw)
                        ArchiveFormat.TAR_XZ -> XZCompressorOutputStream.builder()
                            .setOutputStream(raw)
                            .setLzma2Options(LZMA2Options(level.coerceIn(0, 9)))
                            .get()
                        else -> raw
                    }
                    TarArchiveOutputStream(compressed).use { tar ->
                        tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                        tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                        for (item in items) {
                            val e = TarArchiveEntry(if (item.entry.isDirectory) "${item.name}/" else item.name).apply {
                                if (!item.entry.isDirectory) size = item.entry.size
                                setModTime(item.entry.lastModified)
                            }
                            tar.putArchiveEntry(e)
                            if (!item.entry.isDirectory) pump(item, tar)
                            tar.closeArchiveEntry()
                        }
                        tar.finish()
                    }
                }
            }
        } catch (e: Throwable) {
            output.delete() // never leave a half-written archive behind
            throw e
        }
        return OperationResult(items.size, 0, emptyList())
    }

    private inline fun copyStream(input: InputStream, out: OutputStream, onBytes: (Long) -> Unit) {
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
            onBytes(total)
        }
    }
}
