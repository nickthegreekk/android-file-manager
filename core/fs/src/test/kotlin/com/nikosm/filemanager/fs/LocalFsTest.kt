package com.nikosm.filemanager.fs

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files

class LocalFsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun newFs(): LocalFs = LocalFs(tmp.newFolder().toPath())

    @Test
    fun `write then read roundtrip creates parent directories`(): Unit = runBlocking {
        val fs = newFs()
        val text = "héllo wörld\n"
        fs.writeAllBytes(FsPath.of("a/b/hello.txt"), text.toByteArray())

        assertEquals(text, String(fs.readAllBytes(FsPath.of("a/b/hello.txt"))))
        val stat = fs.stat(FsPath.of("a/b/hello.txt"))
        assertFalse(stat.isDirectory)
        assertEquals(text.toByteArray().size.toLong(), stat.size)
        assertTrue(stat.mtimeMillis > 0L)
        assertTrue(stat.fileId != null)
    }

    @Test
    fun `list puts directories first, then names case-insensitively`(): Unit = runBlocking {
        val fs = newFs()
        fs.createDirectory(FsPath.of("dir"))
        fs.writeAllBytes(FsPath.of("b.txt"), ByteArray(0))
        fs.writeAllBytes(FsPath.of("A.txt"), ByteArray(0))

        assertEquals(listOf("dir", "A.txt", "b.txt"), fs.list(FsPath.Root).map { it.path.name })
    }

    @Test
    fun `offset read resumes mid-file`(): Unit = runBlocking {
        val fs = newFs()
        fs.writeAllBytes(FsPath.of("x.bin"), "0123456789".toByteArray())

        assertEquals("456789", String(fs.openRead(FsPath.of("x.bin"), offset = 4).use { it.readBytes() }))
    }

    @Test
    fun `rename moves, and replaces only when asked`(): Unit = runBlocking {
        val fs = newFs()
        fs.writeAllBytes(FsPath.of("one.txt"), "1".toByteArray())
        fs.writeAllBytes(FsPath.of("two.txt"), "2".toByteArray())

        fs.rename(FsPath.of("one.txt"), FsPath.of("three.txt"))
        assertEquals("1", String(fs.readAllBytes(FsPath.of("three.txt"))))

        // An existing target is an error, never a silent overwrite: that is what makes a
        // ".part" file + rename the safe way to commit a transfer.
        assertThrows(FsException.Other::class.java) {
            runBlocking { fs.rename(FsPath.of("three.txt"), FsPath.of("two.txt")) }
        }

        fs.rename(FsPath.of("three.txt"), FsPath.of("two.txt"), replace = true)
        assertEquals("1", String(fs.readAllBytes(FsPath.of("two.txt"))))
    }

    @Test
    fun `delete recursive removes the tree`(): Unit = runBlocking {
        val fs = newFs()
        fs.writeAllBytes(FsPath.of("d/e/f.txt"), "x".toByteArray())

        fs.delete(FsPath.of("d"), recursive = true)

        assertThrows(FsException.NotFound::class.java) {
            runBlocking { fs.stat(FsPath.of("d")) }
        }
    }

    @Test
    fun `stat of a missing path is NotFound`(): Unit = runBlocking {
        assertThrows(FsException.NotFound::class.java) {
            runBlocking { newFs().stat(FsPath.of("nope")) }
        }
    }

    @Test
    fun `setMtime is observable in stat`(): Unit = runBlocking {
        val fs = newFs()
        fs.writeAllBytes(FsPath.of("t.txt"), "x".toByteArray())
        val stamp = 1_600_000_000_000L

        fs.setMtime(FsPath.of("t.txt"), stamp)

        assertEquals(stamp, fs.stat(FsPath.of("t.txt")).mtimeMillis)
    }

    @Test
    fun `a path cannot escape its root`() {
        assertEquals(listOf("a", "c"), FsPath.of("a/b/../c").segments)
        assertEquals(listOf("a", "b"), FsPath.of("a\\b").segments)
        assertThrows(IllegalArgumentException::class.java) { FsPath.of("../etc/passwd") }
        assertThrows(IllegalArgumentException::class.java) { FsPath(listOf("..")) }
    }

    @Test
    fun `write modes truncate, append and start over where they say`(): Unit = runBlocking {
        val fs = newFs()
        val p = FsPath.of("m.txt")

        fs.openWrite(p, WriteMode.Truncate).use { it.write("abc".toByteArray()) }
        assertEquals("abc", String(fs.readAllBytes(p)))

        fs.openWrite(p, WriteMode.Append).use { it.write("de".toByteArray()) }
        assertEquals("abcde", String(fs.readAllBytes(p)))

        fs.openWrite(p, WriteMode.Truncate).use { it.write("x".toByteArray()) }
        assertEquals("x", String(fs.readAllBytes(p)))
    }

    @Test
    fun `resume overwrites from the offset and keeps the prefix`(): Unit = runBlocking {
        val fs = newFs()
        val p = FsPath.of("r.bin")
        fs.writeAllBytes(p, "0123456789".toByteArray())

        fs.openWrite(p, WriteMode.Resume(4)).use { it.write("AB".toByteArray()) }

        assertEquals("0123AB6789", String(fs.readAllBytes(p)))
    }

    @Test
    fun `resume past the end of the file is refused`(): Unit = runBlocking {
        val fs = newFs()
        val p = FsPath.of("short.bin")
        fs.writeAllBytes(p, "0123".toByteArray())

        assertThrows(FsException.Other::class.java) {
            runBlocking { fs.openWrite(p, WriteMode.Resume(10)).close() }
        }
    }

    @Test
    fun `listRecursive reaches every depth and honours the skip filter`(): Unit = runBlocking {
        val fs = newFs()
        fs.writeAllBytes(FsPath.of("a.txt"), ByteArray(0))
        fs.writeAllBytes(FsPath.of("d/e/f.txt"), ByteArray(0))
        fs.writeAllBytes(FsPath.of("d/skip.part"), ByteArray(0))

        val walk = fs.listRecursive(FsPath.Root) { it.path.name.endsWith(".part") }

        assertTrue(walk.isComplete)
        assertEquals(listOf("/a.txt", "/d/e/f.txt"), walk.files.map { it.path.toString() })
    }

    @Test
    fun `a dangling symlink does not break the listing`(): Unit = runBlocking {
        val root = tmp.newFolder().toPath()
        val fs = LocalFs(root)
        Files.write(root.resolve("real.txt"), "x".toByteArray())
        Files.createSymbolicLink(root.resolve("broken"), root.resolve("does-not-exist"))

        assertEquals(listOf("real.txt"), fs.list(FsPath.Root).map { it.path.name })
    }

    @Test
    fun `a virtual root lists the given entries and skips missing ones`(): Unit = runBlocking {
        val root = tmp.newFolder().toPath()
        Files.createDirectories(root.resolve("system"))
        Files.createDirectories(root.resolve("vendor"))
        Files.createDirectories(root.resolve("hidden"))
        val fs = LocalFs(root, listOf("system", "missing", "vendor"))

        assertEquals(listOf("system", "vendor"), fs.list(FsPath.Root).map { it.path.name })
        assertTrue(fs.list(FsPath.of("system")).isEmpty())
    }
}
