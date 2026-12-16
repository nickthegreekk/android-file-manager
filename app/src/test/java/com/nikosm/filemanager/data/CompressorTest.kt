package com.nikosm.filemanager.data

import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.LocalFs
import com.nikosm.filemanager.fs.readAllBytes
import com.nikosm.filemanager.fs.writeAllBytes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class CompressorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var root: File

    private fun newFs(): LocalFs {
        root = tmp.newFolder()
        return LocalFs(root.toPath())
    }

    private fun names(zip: File): List<String> =
        ZipFile(zip).use { z -> z.entries().asSequence().map { it.name }.toList() }

    private fun content(zip: File, name: String): String =
        ZipFile(zip).use { z -> z.getInputStream(z.getEntry(name)).use { String(it.readBytes()) } }

    @Test
    fun `zips a file next to it and leaves the original in place`(): Unit = runBlocking {
        val fs = newFs()
        fs.writeAllBytes(FsPath.of("notes.txt"), "hello".toByteArray())

        val r = Compressor.zipOn(fs, FsPath.of("notes.txt"))

        assertEquals("notes.zip", r.archive.name)
        assertEquals(FsPath.of("notes.txt").parent, r.archive.parent)
        assertEquals(1, r.files)
        assertEquals(5L, r.bytes)
        val zip = File(root, "notes.zip")
        assertEquals(listOf("notes.txt"), names(zip))
        assertEquals("hello", content(zip, "notes.txt"))
        assertFalse(File(root, ".notes.zip.part").exists())
        assertEquals("hello", String(fs.readAllBytes(FsPath.of("notes.txt"))))
    }

    @Test
    fun `zips a folder under its own name and never overwrites an existing archive`(): Unit = runBlocking {
        val fs = newFs()
        fs.writeAllBytes(FsPath.of("test/a.txt"), "A".toByteArray())
        fs.writeAllBytes(FsPath.of("test/sub/b.txt"), "BB".toByteArray())

        val r1 = Compressor.zipOn(fs, FsPath.of("test"))
        val r2 = Compressor.zipOn(fs, FsPath.of("test"))

        assertEquals("test.zip", r1.archive.name)
        assertEquals(2, r1.files)
        assertEquals(3L, r1.bytes)
        assertEquals("test (2).zip", r2.archive.name)
        val zip = File(root, "test.zip")
        assertEquals(setOf("test/a.txt", "test/sub/b.txt"), names(zip).toSet())
        assertEquals("BB", content(zip, "test/sub/b.txt"))
        assertEquals(setOf("test/a.txt", "test/sub/b.txt"), names(File(root, "test (2).zip")).toSet())
    }

    @Test
    fun `zips several entries into one named archive`(): Unit = runBlocking {
        val fs = newFs()
        fs.writeAllBytes(FsPath.of("a.txt"), "A".toByteArray())
        fs.writeAllBytes(FsPath.of("folder/b.txt"), "BB".toByteArray())

        val r = Compressor.zipManyOn(fs, listOf(FsPath.of("a.txt"), FsPath.of("folder")), "my pack")

        assertEquals("my pack.zip", r.archive.name)
        assertEquals(2, r.files)
        assertEquals(3L, r.bytes)
        val zip = File(root, "my pack.zip")
        assertEquals(setOf("a.txt", "folder/b.txt"), names(zip).toSet())
        assertEquals("A", content(zip, "a.txt"))
        assertEquals("BB", content(zip, "folder/b.txt"))
    }

    @Test
    fun `a custom name ending in zip is not doubled and bad names are refused`(): Unit = runBlocking {
        val fs = newFs()
        fs.writeAllBytes(FsPath.of("a.txt"), "A".toByteArray())
        val r = Compressor.zipManyOn(fs, listOf(FsPath.of("a.txt")), "backup.ZIP")
        assertEquals("backup.zip", r.archive.name)
        for (bad in listOf("", "  ", "x/y", "..", "a\\b")) {
            try {
                Compressor.zipManyOn(fs, listOf(FsPath.of("a.txt")), bad)
                throw AssertionError("name '$bad' should be refused")
            } catch (e: IllegalStateException) {
                // expected
            }
        }
    }

    @Test
    fun `an empty folder still makes a valid archive`(): Unit = runBlocking {
        val fs = newFs()
        fs.createDirectory(FsPath.of("empty"))

        val r = Compressor.zipOn(fs, FsPath.of("empty"))

        assertEquals("empty.zip", r.archive.name)
        assertEquals(0, r.files)
        assertEquals(listOf("empty/"), names(File(root, "empty.zip")))
    }
}
