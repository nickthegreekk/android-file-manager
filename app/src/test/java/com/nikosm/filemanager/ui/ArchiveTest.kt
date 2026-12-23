package com.nikosm.filemanager.ui

import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.LocalFs
import com.nikosm.filemanager.fs.readAllBytes
import com.nikosm.filemanager.fs.writeAllBytes
import io.airlift.compress.zstd.ZstdCompressor
import kotlinx.coroutines.runBlocking
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.apache.commons.compress.compressors.lz4.FramedLZ4CompressorOutputStream
import org.apache.commons.compress.compressors.lzma.LZMACompressorOutputStream
import org.apache.commons.compress.compressors.xz.XZCompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ArchiveTest {
    @get:Rule val tmp = TemporaryFolder()

    @Before
    fun hostZstd() {
        // The app's zstd decoder is JNI (libzstdJNI.so); the host test JVM uses aircompressor's.
        zstdStream = { io.airlift.compress.zstd.ZstdInputStream(it) }
    }

    private fun fs(dir: File): LocalFs = LocalFs(dir.toPath())
    private suspend fun LocalFs.put(name: String, bytes: ByteArray) = writeAllBytes(FsPath.of(name), bytes)
    private suspend fun LocalFs.text(name: String): String = readAllBytes(FsPath.of(name)).toString(Charsets.UTF_8)

    private fun zipWith(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, text) in entries) {
                z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray(Charsets.ISO_8859_1)); z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun tarOf(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        TarArchiveOutputStream(out).use { tar ->
            for ((name, text) in entries) {
                val b = text.toByteArray(Charsets.ISO_8859_1)
                val e = TarArchiveEntry(name)
                e.size = b.size.toLong()
                tar.putArchiveEntry(e); tar.write(b); tar.closeArchiveEntry()
            }
        }
        return out.toByteArray()
    }

    private fun compress(data: ByteArray, wrap: (OutputStream) -> OutputStream): ByteArray {
        val out = ByteArrayOutputStream()
        wrap(out).use { it.write(data) }
        return out.toByteArray()
    }

    private fun zstd(data: ByteArray): ByteArray {
        val zc = ZstdCompressor()
        val out = ByteArray(zc.maxCompressedLength(data.size))
        val n = zc.compress(data, 0, data.size, out, 0, out.size)
        return out.copyOf(n)
    }

    @Test
    fun nameClassification() {
        for (n in listOf("a.zip", "b.JAR", "c.tar", "d.tar.gz", "e.TGZ", "f.tbz2", "g.tar.xz", "h.txz",
                         "i.tar.zst", "j.tar.lz4", "k.tar.bz2", "l.7z", "m.rar", "n.deb", "o.ar", "p.cpio",
                         "q.arj", "r.gz", "s.bz2", "t.xz", "u.lzma", "v.zst", "w.lz4", "x.br", "y.Z",
                         "z.tar.Z", "aa.taz", "ab.tlz", "ac.tbz", "ad.tar.lzma", "ae.tar.br")) {
            assertTrue(n, isArchive(n))
        }
        for (n in listOf("a.txt", "b.png", "c.bin", "d.gzx", "e.targa", "f.zstx")) assertFalse(n, isArchive(n))
    }

    @Test
    fun zipExtractionSkipsUnsafeEntries() = runBlocking {
        val dir = tmp.newFolder()
        val f = fs(dir)
        f.put("t.zip", zipWith("a.txt" to "hello", "dir/b.txt" to "deep", "../evil.txt" to "bad"))
        assertEquals(listOf("a.txt", "dir/b.txt", "../evil.txt"),
            listArchive(f, FsPath.of("t.zip"), dir).map { it.name })
        val summary = extractArchive(f, FsPath.of("t.zip"), dir) { }
        assertEquals("hello", f.text("t/a.txt"))
        assertEquals("deep", f.text("t/dir/b.txt"))
        assertFalse(File(dir, "evil.txt").exists())
        assertFalse(File(dir.parentFile, "evil.txt").exists())
        assertTrue(summary, summary.contains("Extracted 2 file(s)"))
        assertTrue(summary, summary.contains("skipped 1"))
        val summary2 = extractArchive(f, FsPath.of("t.zip"), dir) { }
        assertTrue(summary2, summary2.contains("into t (2)/"))
    }

    @Test
    fun tarAndTarCompressors() = runBlocking {
        val dir = tmp.newFolder()
        val f = fs(dir)
        val tar = tarOf("x.txt" to "one", "sub/y.txt" to "two")
        f.put("a.tar", tar)
        f.put("b.tar.gz", compress(tar) { GzipCompressorOutputStream(it) })
        f.put("c.tar.bz2", compress(tar) { BZip2CompressorOutputStream(it) })
        f.put("d.tar.xz", compress(tar) { XZCompressorOutputStream(it) })
        f.put("e.tar.lzma", compress(tar) { LZMACompressorOutputStream(it) })
        f.put("f.tar.lz4", compress(tar) { FramedLZ4CompressorOutputStream(it) })
        f.put("g.tar.zst", zstd(tar))
        val names = listOf("a" to "a.tar", "b" to "b.tar.gz", "c" to "c.tar.bz2", "d" to "d.tar.xz",
            "e" to "e.tar.lzma", "f" to "f.tar.lz4", "g" to "g.tar.zst")
        for ((base, file) in names) {
            extractArchive(f, FsPath.of(file), dir) { }
            assertEquals(file, "one", f.text("$base/x.txt"))
            assertEquals(file, "two", f.text("$base/sub/y.txt"))
        }
    }

    @Test
    fun singleFileCompressors() = runBlocking {
        val dir = tmp.newFolder()
        val f = fs(dir)
        val data = "single payload".toByteArray()
        f.put("a.gz", compress(data) { GzipCompressorOutputStream(it) })
        f.put("b.bz2", compress(data) { BZip2CompressorOutputStream(it) })
        f.put("c.xz", compress(data) { XZCompressorOutputStream(it) })
        f.put("d.lzma", compress(data) { LZMACompressorOutputStream(it) })
        f.put("e.lz4", compress(data) { FramedLZ4CompressorOutputStream(it) })
        f.put("f.txt.zst", zstd(data))
        assertEquals(listOf("a"), listArchive(f, FsPath.of("a.gz"), dir).map { it.name })
        for (file in listOf("a.gz", "b.bz2", "c.xz", "d.lzma", "e.lz4")) {
            extractArchive(f, FsPath.of(file), dir) { }
            assertEquals(file, "single payload", f.text(file.substringBefore('.')))
        }
        extractArchive(f, FsPath.of("f.txt.zst"), dir) { }
        assertEquals("single payload", f.text("f.txt"))
    }

    @Test
    fun sevenZipExtraction() = runBlocking {
        val dir = tmp.newFolder()
        val f = fs(dir)
        val src = tmp.newFile("src1.txt").apply { writeText("first") }
        val src2 = tmp.newFile("src2.txt").apply { writeText("second") }
        val z = File(dir, "pack.7z")
        SevenZOutputFile(z).use { zz ->
            val e1 = zz.createArchiveEntry(src, "one.txt")
            zz.putArchiveEntry(e1); zz.write(src.readBytes()); zz.closeArchiveEntry()
            val e2 = zz.createArchiveEntry(src2, "folder/two.txt")
            zz.putArchiveEntry(e2); zz.write(src2.readBytes()); zz.closeArchiveEntry()
        }
        assertEquals(listOf("one.txt", "folder/two.txt"), listArchive(f, FsPath.of("pack.7z"), dir).map { it.name })
        val summary = extractArchive(f, FsPath.of("pack.7z"), dir) { }
        assertEquals("first", f.text("pack/one.txt"))
        assertEquals("second", f.text("pack/folder/two.txt"))
        assertTrue(summary, summary.contains("Extracted 2 file(s)"))
    }

    @Test
    fun renamedArchivesAreRecognisedByContent() = runBlocking {
        val dir = tmp.newFolder()
        val f = fs(dir)
        // A 7z whose name says ".z" (a single-file compressor) and one with no extension at all.
        val src = tmp.newFile("r1.txt").apply { writeText("first") }
        val src2 = tmp.newFile("r2.txt").apply { writeText("second") }
        val sevenZ = File(dir, "pack.7z")
        SevenZOutputFile(sevenZ).use { zz ->
            for ((srcFile, entry) in listOf(src to "one.txt", src2 to "folder/two.txt")) {
                val e = zz.createArchiveEntry(srcFile, entry)
                zz.putArchiveEntry(e); zz.write(srcFile.readBytes()); zz.closeArchiveEntry()
            }
        }
        val bytes = sevenZ.readBytes()
        sevenZ.delete()
        f.put("renamed.z", bytes)
        f.put("noext", bytes)
        assertEquals(listOf("one.txt", "folder/two.txt"), listArchive(f, FsPath.of("renamed.z"), dir).map { it.name })
        assertEquals(listOf("one.txt", "folder/two.txt"), listArchive(f, FsPath.of("noext"), dir).map { it.name })
        val summary = extractArchive(f, FsPath.of("renamed.z"), dir) { }
        assertTrue(summary, summary.contains("into renamed/"))
        assertEquals("first", f.text("renamed/one.txt"))
        assertEquals("second", f.text("renamed/folder/two.txt"))
        // The archive itself already holds the name "noext", so extraction picks "noext (2)".
        extractArchive(f, FsPath.of("noext"), dir) { }
        assertEquals("first", f.text("noext (2)/one.txt"))
    }

    @Test
    fun gzipNamedPlainStillOpensAsTarWhenItHoldsOne() = runBlocking {
        val dir = tmp.newFolder()
        val f = fs(dir)
        val tar = tarOf("x.txt" to "one", "sub/y.txt" to "two")
        f.put("plain.gz", compress(tar) { GzipCompressorOutputStream(it) })
        assertEquals(listOf("x.txt", "sub/y.txt"), listArchive(f, FsPath.of("plain.gz"), dir).map { it.name })
        val summary = extractArchive(f, FsPath.of("plain.gz"), dir) { }
        assertTrue(summary, summary.contains("into plain/"))
        assertEquals("one", f.text("plain/x.txt"))
        assertEquals("two", f.text("plain/sub/y.txt"))
        // A single compressed file with a wrong extension still decompresses by its content.
        val data = "payload".toByteArray()
        f.put("blob.bin", compress(data) { GzipCompressorOutputStream(it) })
        assertEquals(listOf("blob"), listArchive(f, FsPath.of("blob.bin"), dir).map { it.name })
        extractArchive(f, FsPath.of("blob.bin"), dir) { }
        assertEquals("payload", f.text("blob"))
    }

    @Test
    fun extractOneEntryToFile() = runBlocking {
        val dir = tmp.newFolder()
        val f = fs(dir)
        f.put("t.zip", zipWith("a.txt" to "hello", "dir/b.txt" to "deep", "img.png" to "notreallypng"))
        val out = File(dir, "out.txt")
        assertTrue(extractEntryTo(f, FsPath.of("t.zip"), dir, "dir/b.txt", out))
        assertEquals("deep", out.readText())
        assertFalse(extractEntryTo(f, FsPath.of("t.zip"), dir, "missing.txt", File(dir, "none.txt")))
        assertFalse(File(dir, "none.txt").exists())
        assertTrue(extractEntryTo(f, FsPath.of("t.zip"), dir, "a.txt", File(dir, "a.txt")))
        assertEquals("hello", File(dir, "a.txt").readText())
        // A nested archive pulled out of the outer one opens on its own.
        val inner = zipWith("inside.txt" to "in")
        val dir2 = tmp.newFolder()
        val f2 = fs(dir2)
        f2.put("outer.zip", zipWith("inner.zip" to String(inner, Charsets.ISO_8859_1)))
        val nested = File(dir2, "inner.zip")
        assertTrue(extractEntryTo(f2, FsPath.of("outer.zip"), dir2, "inner.zip", nested))
        assertEquals(listOf("inside.txt"), listArchive(LocalFs(dir2.toPath()), FsPath.of("inner.zip"), dir2).map { it.name })
        assertTrue(nested.length() > 0)
    }

    @Test
    fun extractArchiveIntoAnotherFolder() = runBlocking {
        val srcDir = tmp.newFolder()
        val dstDir = tmp.newFolder()
        val f = fs(srcDir)
        val dst = fs(dstDir)
        f.put("t.zip", zipWith("a.txt" to "hello", "d/b.txt" to "deep"))
        // Like a nested archive opened from the temp folder: the source is elsewhere, the files
        // must land in the destination folder / storage, not next to the source.
        val summary = extractArchive(f, FsPath.of("t.zip"), srcDir, destFs = dst, destParent = FsPath.Root) { }
        assertTrue(summary, summary.contains("into t/"))
        assertEquals("hello", dst.text("t/a.txt"))
        assertEquals("deep", dst.text("t/d/b.txt"))
        assertFalse(File(srcDir, "t").exists())
        assertFalse(File(srcDir, "t.zip").isDirectory)
    }
}
