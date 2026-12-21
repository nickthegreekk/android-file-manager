package com.nikosm.filemanager.fs

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

class RootFsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    /** Runs the script with the host's /bin/sh instead of su; same interface as SuRootShell. */
    private object Sh : RootShell {
        override suspend fun exec(script: String): ShellResult = withContext(Dispatchers.IO) {
            val p = ProcessBuilder("/bin/sh", "-c", script).start()
            val err = ByteArrayOutputStream()
            val t = Thread {
                try {
                    p.errorStream.use { it.copyTo(err) }
                } catch (e: IOException) {
                }
            }
            t.start()
            val out = p.inputStream.use { it.readBytes() }
            val exit = p.waitFor()
            t.join()
            ShellResult(exit, out, err.toByteArray().toString(Charsets.UTF_8).trim())
        }

        override fun start(script: String): Process = ProcessBuilder("/bin/sh", "-c", script).start()
    }

    private fun fsPath(file: File): FsPath = FsPath.of(file.toPath().toString().trimStart('/'))

    @Test
    fun `write, stat, list, read and offset read`(): Unit = runBlocking {
        val fs = RootFs(Sh)
        val dirFile = tmp.newFolder()
        val dir = fsPath(dirFile)
        fs.writeAllBytes(dir.child("b.txt"), "hello world".toByteArray())
        fs.writeAllBytes(dir.child("A.txt"), ByteArray(0))
        fs.writeAllBytes(dir.child("space name.txt"), "s".toByteArray())
        fs.createDirectory(dir.child("sub"))
        fs.writeAllBytes(dir.child("sub/x.bin"), ByteArray(100) { it.toByte() })

        assertEquals(listOf("sub", "A.txt", "b.txt", "space name.txt"), fs.list(dir).map { it.path.name })
        val stat = fs.stat(dir.child("b.txt"))
        assertFalse(stat.isDirectory)
        assertEquals(11L, stat.size)
        assertTrue(stat.mtimeMillis > 0)
        assertTrue(fs.stat(dir.child("sub")).isDirectory)
        assertEquals("hello world", fs.readAllBytes(dir.child("b.txt")).toString(Charsets.UTF_8))
        fs.openRead(dir.child("b.txt"), 6).use { assertEquals("world", it.readBytes().toString(Charsets.UTF_8)) }
        assertTrue(fs.list(dir.child("sub")).single().path.name == "x.bin")
        assertTrue(fs.list(dir.child("sub")).single().size == 100L)
    }

    @Test
    fun `names with quotes and spaces roundtrip through the listing`(): Unit = runBlocking {
        val fs = RootFs(Sh)
        val dir = fsPath(tmp.newFolder())
        fs.writeAllBytes(dir.child("it's a 'test' $$.txt"), "ok".toByteArray())
        assertEquals(listOf("it's a 'test' $$.txt"), fs.list(dir).map { it.path.name })
        assertEquals("ok", fs.readAllBytes(dir.child("it's a 'test' $$.txt")).toString(Charsets.UTF_8))
    }

    @Test
    fun `append and resume modes`(): Unit = runBlocking {
        val fs = RootFs(Sh)
        val dir = fsPath(tmp.newFolder())
        val f = dir.child("r.bin")
        fs.writeAllBytes(f, "abc".toByteArray())
        fs.openWrite(f, WriteMode.Append).use { it.write("def".toByteArray()) }
        assertEquals("abcdef", fs.readAllBytes(f).toString(Charsets.UTF_8))
        fs.openWrite(f, WriteMode.Resume(4)).use { it.write("XY".toByteArray()) }
        assertEquals("abcdXY", fs.readAllBytes(f).toString(Charsets.UTF_8))
        val e = assertThrows(FsException.Other::class.java) {
            runBlocking { fs.openWrite(f, WriteMode.Resume(20)).close() }
        }
        assertTrue(e.message!!.contains("cannot resume"))
    }

    @Test
    fun `rename refuses to clobber unless replace is asked`(): Unit = runBlocking {
        val fs = RootFs(Sh)
        val dir = fsPath(tmp.newFolder())
        val a = dir.child("a.txt")
        val b = dir.child("b.txt")
        fs.writeAllBytes(a, "a".toByteArray())
        fs.writeAllBytes(b, "b".toByteArray())
        assertThrows(FsException.Other::class.java) {
            runBlocking { fs.rename(a, b) }
        }
        assertEquals("b", fs.readAllBytes(b).toString(Charsets.UTF_8))
        fs.rename(a, b, replace = true)
        assertEquals("a", fs.readAllBytes(b).toString(Charsets.UTF_8))
        val moved = dir.child("new")
        fs.createDirectory(dir.child("newparent"))
        fs.rename(b, moved, replace = false)
        assertEquals("a", fs.readAllBytes(moved).toString(Charsets.UTF_8))
    }

    @Test
    fun `delete recursive and non-recursive, setMtime, missing files`(): Unit = runBlocking {
        val fs = RootFs(Sh)
        val dirFile = tmp.newFolder()
        val dir = fsPath(dirFile)
        fs.writeAllBytes(dir.child("d/e/f.txt"), "x".toByteArray())
        fs.writeAllBytes(dir.child("empty/keep"), "k".toByteArray())
        fs.delete(dir.child("empty/keep"))
        assertFalse(File(dirFile, "empty/keep").exists())
        fs.delete(dir.child("d"), recursive = true)
        assertFalse(File(dirFile, "d").exists())

        val m = dir.child("m.txt")
        fs.writeAllBytes(m, "m".toByteArray())
        fs.setMtime(m, 1_000_000_000_000L)
        assertEquals(1_000_000_000_000L, fs.stat(m).mtimeMillis)

        assertThrows(FsException.NotFound::class.java) { runBlocking { fs.stat(dir.child("nope")) } }
        assertThrows(FsException.NotFound::class.java) { runBlocking { fs.list(dir.child("nope")) } }
    }
}
