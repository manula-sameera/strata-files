package dev.strata.files.root

import dev.strata.files.vfs.FileOperations
import dev.strata.files.vfs.ConflictResolver
import dev.strata.files.vfs.Vfs
import dev.strata.files.vfs.VfsException
import dev.strata.files.vfs.VfsPath
import dev.strata.files.vfs.local.LocalFileSystem
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

/** Runs the root provider over plain `sh`, so every command is exercised against a real shell and coreutils. */
class RootFileSystemTest {
    @get:Rule val tmp = TemporaryFolder()

    // Needs a POSIX shell with find/stat on real Unix paths: runs on Linux and macOS (and in CI), skipped on Windows.
    @Before fun posixOnly() = assumeFalse(System.getProperty("os.name").startsWith("Windows", ignoreCase = true))

    private var enabled = true
    private val fs = RootFileSystem { if (enabled) ProcessShell(listOf("sh")) else null }
    private fun path(rel: String = "") = VfsPath(RootFileSystem.SCHEME, "", VfsPath.local(File(tmp.root, rel).path).path)

    @Test fun listAndStat() {
        File(tmp.root, "dir").mkdir()
        File(tmp.root, "a b 'c'.txt").writeText("hello")
        File(tmp.root, ".hidden").writeText("x")
        File(tmp.root, "dir/inner").writeText("12345678")
        val list = fs.list(path()).associateBy { it.name }
        assertEquals(setOf("dir", "a b 'c'.txt", ".hidden"), list.keys)
        assertTrue(list.getValue("dir").isDirectory)
        assertEquals(5L, list.getValue("a b 'c'.txt").size)
        assertTrue(list.getValue(".hidden").isHidden)
        val st = fs.stat(path("dir/inner"))!!
        assertEquals(8L, st.size)
        assertEquals(File(tmp.root, "dir/inner").lastModified() / 1000, st.lastModified / 1000)
        assertNull(fs.stat(path("missing")))
    }

    @Test fun emptyFolderAndErrors() {
        File(tmp.root, "empty").mkdir()
        assertEquals(emptyList<Any>(), fs.list(path("empty")))
        assertThrows(VfsException::class.java) { fs.list(path("missing")) }
        File(tmp.root, "file").writeText("x")
        assertThrows(VfsException::class.java) { fs.list(path("file")) }
    }

    @Test fun followsSymlinkedFolders() {
        File(tmp.root, "real").mkdir()
        File(tmp.root, "real/f").writeText("x")
        Files.createSymbolicLink(File(tmp.root, "link").toPath(), File(tmp.root, "real").toPath())
        assertTrue(fs.stat(path("link"))!!.isDirectory)
        assertEquals(listOf("f"), fs.list(path("link")).map { it.name })
    }

    @Test fun createRenameDelete() {
        fs.createDirectory(path("new/deep"))
        assertTrue(File(tmp.root, "new/deep").isDirectory)
        fs.createFile(path("new/f.txt"))
        assertThrows(VfsException::class.java) { fs.createFile(path("new/f.txt")) }
        val renamed = fs.rename(path("new/f.txt"), "g's.txt")
        assertEquals("g's.txt", renamed.name)
        assertTrue(File(tmp.root, "new/g's.txt").exists())
        assertTrue(fs.renameTo(renamed, path("moved.txt")))
        assertFalse(fs.renameTo(path("moved.txt"), path("new"))) // target exists
        fs.delete(path("new"), recursive = true)
        assertFalse(File(tmp.root, "new").exists())
    }

    @Test fun readWriteAppend() {
        fs.openOutput(path("data.bin"), append = false).use { it.write(ByteArray(200_000) { i -> i.toByte() }) }
        fs.openOutput(path("data.bin"), append = true).use { it.write(byteArrayOf(1, 2, 3)) }
        val back = fs.openInput(path("data.bin")).use { it.readBytes() }
        assertEquals(200_003, back.size)
        assertEquals(3.toByte(), back.last())
        assertThrows(VfsException::class.java) { fs.openInput(path("nope")) }
        assertThrows(Exception::class.java) { fs.openOutput(path("no/such/dir/f"), false).use { it.write(1) } }
    }

    @Test fun copiesWithFileOperations() = runTest {
        File(tmp.root, "src").mkdir()
        File(tmp.root, "src/a.txt").writeText("alpha")
        val local = LocalFileSystem()
        val ops = FileOperations(Vfs(listOf(local, fs)))
        val target = VfsPath.local(tmp.newFolder("dst").path)
        val r = ops.copy(listOf(path("src")), target, move = false, resolver = ConflictResolver.ALWAYS_REPLACE)
        assertTrue(r.failures.isEmpty())
        assertEquals("alpha", File(target.path, "src/a.txt").readText())
    }

    @Test fun chmodChownAndInfo() {
        File(tmp.root, "f").writeText("x")
        fs.chmod(path("f"), "640")
        val info = fs.info(path("f"))
        assertEquals("640", info.mode)
        // chown to ourselves always works without privileges.
        val me = ProcessShell(listOf("sh")).run("id -un").out.first()
        val myGroup = ProcessShell(listOf("sh")).run("id -gn").out.first()
        fs.chown(path("f"), me, myGroup)
        assertEquals(me, fs.info(path("f")).owner)
        assertThrows(VfsException::class.java) { fs.chmod(path("f"), "999") }
        assertThrows(VfsException::class.java) { fs.chown(path("f"), "x;rm", "y") }
    }

    @Test fun localPathsAsRoot() {
        assertEquals("root:///storage/emulated/0/Android/data", RootFileSystem.asRoot(VfsPath.local("/storage/emulated/0/Android/data")).toString())
        assertEquals(RootFileSystem.ROOT, RootFileSystem.asRoot(VfsPath.local("/")))
        assertNull(RootFileSystem.asRoot(VfsPath("smb", "nas", "/share")))
    }

    @Test fun offWithoutShell() {
        enabled = false
        val e = assertThrows(VfsException::class.java) { fs.list(path()) }
        assertTrue(e.message!!.contains("Root access is off"))
    }

    @Test fun mountLookup() {
        val mounts = RootFileSystem.parseMounts(
            listOf(
                "/dev/root / ext4 ro,seclabel 0 0",
                "tmpfs /dev tmpfs rw,nosuid 0 0",
                "/dev/block/dm-1 /vendor ext4 ro 0 0",
                "/dev/fuse /storage/emulated fuse rw 0 0",
                "/dev/block/x /mnt/my\\040disk vfat rw 0 0",
            ),
        )
        assertEquals("/", RootFileSystem.mountFor("/system/app", mounts)!!.point)
        assertTrue(RootFileSystem.mountFor("/system/app", mounts)!!.readOnly)
        assertEquals("/vendor", RootFileSystem.mountFor("/vendor/lib", mounts)!!.point)
        assertEquals("/", RootFileSystem.mountFor("/vendorx", mounts)!!.point)
        assertEquals("/mnt/my disk", RootFileSystem.mountFor("/mnt/my disk/a", mounts)!!.point)
    }

    @Test fun quoting() {
        assertEquals("'it'\\''s'", shellQuote("it's"))
        assertEquals("No such file or directory", RootFileSystem.cleanError(listOf("rm: /x: No such file or directory").map { it.replace("/x: ", "") }))
    }
}
