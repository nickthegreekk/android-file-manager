package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import com.github.junrar.Archive as RarArchive
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.WriteMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.ar.ArArchiveInputStream
import org.apache.commons.compress.archivers.arj.ArjArchiveEntry
import org.apache.commons.compress.archivers.arj.ArjArchiveInputStream
import org.apache.commons.compress.archivers.cpio.CpioArchiveInputStream
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveInputStream
import org.apache.commons.compress.compressors.brotli.BrotliCompressorInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.lz4.FramedLZ4CompressorInputStream
import org.apache.commons.compress.compressors.lzma.LZMACompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import org.apache.commons.compress.compressors.z.ZCompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

internal data class ArchiveEntryInfo(val name: String, val size: Long, val isDirectory: Boolean)

private enum class Container { ZIP, TAR, SEVEN_Z, RAR, AR, CPIO, ARJ, SINGLE }
private enum class Comp { GZIP, BZIP2, XZ, LZMA, Z, ZSTD, LZ4, BROTLI }

private data class ArchiveSpec(val container: Container, val comp: Comp?, val stem: String)

private data class Suffix(val suffix: String, val container: Container, val comp: Comp? = null)

// Longest suffix wins (sorted below), so .tar.zst is tar+zstd, not a .tar plus ".zst".
private val SUFFIXES = listOf(
    Suffix(".tar.bz2", Container.TAR, Comp.BZIP2),
    Suffix(".tar.lzma", Container.TAR, Comp.LZMA),
    Suffix(".tar.zst", Container.TAR, Comp.ZSTD),
    Suffix(".tar.gz", Container.TAR, Comp.GZIP),
    Suffix(".tar.xz", Container.TAR, Comp.XZ),
    Suffix(".tar.lz4", Container.TAR, Comp.LZ4),
    Suffix(".tar.br", Container.TAR, Comp.BROTLI),
    Suffix(".tar.z", Container.TAR, Comp.Z),
    Suffix(".tbz2", Container.TAR, Comp.BZIP2),
    Suffix(".tbz", Container.TAR, Comp.BZIP2),
    Suffix(".tb2", Container.TAR, Comp.BZIP2),
    Suffix(".tzst", Container.TAR, Comp.ZSTD),
    Suffix(".tgz", Container.TAR, Comp.GZIP),
    Suffix(".taz", Container.TAR, Comp.Z),
    Suffix(".txz", Container.TAR, Comp.XZ),
    Suffix(".tlz", Container.TAR, Comp.LZMA),
    Suffix(".tar", Container.TAR),
    Suffix(".zip", Container.ZIP),
    Suffix(".jar", Container.ZIP),
    Suffix(".war", Container.ZIP),
    Suffix(".7z", Container.SEVEN_Z),
    Suffix(".rar", Container.RAR),
    Suffix(".deb", Container.AR),
    Suffix(".ar", Container.AR),
    Suffix(".cpio", Container.CPIO),
    Suffix(".arj", Container.ARJ),
    Suffix(".lzma", Container.SINGLE, Comp.LZMA),
    Suffix(".bz2", Container.SINGLE, Comp.BZIP2),
    Suffix(".zst", Container.SINGLE, Comp.ZSTD),
    Suffix(".lz4", Container.SINGLE, Comp.LZ4),
    Suffix(".gz", Container.SINGLE, Comp.GZIP),
    Suffix(".xz", Container.SINGLE, Comp.XZ),
    Suffix(".br", Container.SINGLE, Comp.BROTLI),
    Suffix(".z", Container.SINGLE, Comp.Z),
).sortedByDescending { it.suffix.length }

/**
 * How an archive file name is opened. null = not an archive this app reads:
 * zip/jar/war; tar (also .tar.gz/.tgz, .tar.bz2/.tbz2, .tar.xz/.txz, .tar.lzma/.tlz, .tar.zst/.tzst,
 * .tar.lz4, .tar.Z/.taz, .tar.br); 7z; rar; ar/.deb; cpio; arj; and single-file compressors
 * gz, bz2, xz, lzma, zst, lz4, br, Z.
 */
fun isArchive(name: String): Boolean = specOf(name) != null

private fun specOf(name: String): ArchiveSpec? {
    val lower = name.lowercase()
    val m = SUFFIXES.firstOrNull { lower.endsWith(it.suffix) } ?: return null
    return ArchiveSpec(m.container, m.comp, name.dropLast(m.suffix.length))
}

private fun outputName(spec: ArchiveSpec, name: String): String =
    spec.stem.ifEmpty { name.replace('.', '_') + "_out" }

/** The streaming zstd decoder: the bundled libzstd through JNI. Host unit tests swap in a Java one. */
internal var zstdStream: (InputStream) -> InputStream = { ZstdInputStream(it) }

private fun decompress(comp: Comp, raw: InputStream): InputStream {
    val buffered = BufferedInputStream(raw, 64 * 1024)
    return when (comp) {
        Comp.GZIP -> GzipCompressorInputStream(buffered, true)
        Comp.BZIP2 -> BZip2CompressorInputStream(buffered, true)
        Comp.XZ -> XZCompressorInputStream(buffered, true)
        Comp.LZMA -> LZMACompressorInputStream(buffered)
        Comp.Z -> ZCompressorInputStream(buffered)
        Comp.ZSTD -> zstdStream(buffered)
        Comp.LZ4 -> FramedLZ4CompressorInputStream(buffered)
        Comp.BROTLI -> BrotliCompressorInputStream(buffered)
    }
}

private fun openStreamArchive(container: Container, comp: Comp?, raw: InputStream): ArchiveInputStream<*> {
    val stream: InputStream = if (comp != null) decompress(comp, raw) else BufferedInputStream(raw, 64 * 1024)
    return when (container) {
        Container.ZIP -> {
            // ZipArchiveInputStream returns no entries for a non-zip file; check the PK signature
            // so a renamed/broken file reports an error (and the Open with fallback appears).
            val zipStream = BufferedInputStream(stream, 64 * 1024)
            zipStream.mark(4)
            val b0 = zipStream.read()
            val b1 = zipStream.read()
            zipStream.reset()
            if (b0 != 0x50 || b1 != 0x4B) throw IOException("Not a zip archive")
            ZipArchiveInputStream(zipStream)
        }
        Container.TAR -> TarArchiveInputStream(stream)
        Container.AR -> ArArchiveInputStream(stream)
        Container.CPIO -> CpioArchiveInputStream(stream)
        Container.ARJ -> ArjArchiveInputStream(stream)
        else -> throw IOException("Not a stream archive: $container")
    }
}

private fun passwordMessage(): String =
    Tr.t("This archive is password-protected — passwords are not supported.")

private fun archiveError(e: Exception): IOException {
    val msg = (e.message ?: "").lowercase()
    if (msg.contains("password") || msg.contains("encrypted") || msg.contains("encrypt")) {
        return IOException(passwordMessage(), e)
    }
    return if (e is IOException) e else IOException(e.message ?: e::class.java.simpleName, e)
}

/** The archive kind the first bytes of a file show, regardless of its name; null if unknown. */
private fun sniffSpec(head: ByteArray): ArchiveSpec? {
    fun b(i: Int) = if (i in head.indices) head[i].toInt() and 0xFF else -1
    fun a(i: Int, t: String): Boolean {
        if (i < 0 || i + t.length > head.size) return false
        for (k in t.indices) if (b(i + k) != t[k].code) return false
        return true
    }
    fun m(vararg v: Int): Boolean {
        if (head.size < v.size) return false
        for (k in v.indices) if (b(k) != v[k]) return false
        return true
    }
    return when {
        m(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C) -> ArchiveSpec(Container.SEVEN_Z, null, "")
        a(0, "Rar!") && b(4) == 0x1A -> ArchiveSpec(Container.RAR, null, "")
        b(0) == 0x50 && b(1) == 0x4B && (b(2) == 0x03 || b(2) == 0x05 || b(2) == 0x07) -> ArchiveSpec(Container.ZIP, null, "")
        m(0x1F, 0x8B) -> ArchiveSpec(Container.SINGLE, Comp.GZIP, "")
        a(0, "BZh") && b(3) in 0x31..0x39 -> ArchiveSpec(Container.SINGLE, Comp.BZIP2, "")
        m(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00) -> ArchiveSpec(Container.SINGLE, Comp.XZ, "")
        m(0x28, 0xB5, 0x2F, 0xFD) -> ArchiveSpec(Container.SINGLE, Comp.ZSTD, "")
        m(0x04, 0x22, 0x4D, 0x18) -> ArchiveSpec(Container.SINGLE, Comp.LZ4, "")
        m(0x1F, 0x9D) -> ArchiveSpec(Container.SINGLE, Comp.Z, "")
        a(257, "ustar") -> ArchiveSpec(Container.TAR, null, "")
        a(0, "!<arch>\n") -> ArchiveSpec(Container.AR, null, "")
        a(0, "070701") || a(0, "070702") || a(0, "070707") -> ArchiveSpec(Container.CPIO, null, "")
        m(0x60, 0xEA) -> ArchiveSpec(Container.ARJ, null, "")
        else -> null
    }
}

/**
 * How to open [path]: by its name when the content agrees (or says nothing), otherwise by what
 * the bytes are — so a renamed archive (a 7z named ".z", an archive with no extension) still
 * opens as what it really is. A compressed stream whose payload starts with a tar header is a
 * TAR archive (tar.gz, tar.xz, tar.zst, tar.bz2 …), even when the name does not say so.
 */
private suspend fun specFor(fs: Fs, path: FsPath): ArchiveSpec? {
    val named = specOf(path.name)
    val head = try {
        fs.openRead(path).use { Sniff.readHead(it) }
    } catch (e: Exception) {
        null
    } ?: return named
    var sniffed = sniffSpec(head) ?: return named
    if (sniffed.container == Container.SINGLE && sniffed.comp != null) {
        val inner = try {
            fs.openRead(path).use { raw -> decompress(sniffed.comp!!, raw).use { Sniff.readHead(it) } }
        } catch (e: Exception) {
            null
        }
        if (inner != null && sniffSpec(inner)?.container == Container.TAR) {
            sniffed = ArchiveSpec(Container.TAR, sniffed.comp, "")
        }
    }
    if (named != null && named.container == sniffed.container && named.comp == sniffed.comp) return named
    return ArchiveSpec(sniffed.container, sniffed.comp, path.name.substringBeforeLast('.'))
}

/** 7z and rar need random access (and junrar needs a File), so the archive is copied to the cache. */
private suspend fun copyToTemp(fs: Fs, path: FsPath, cacheDir: File): File {
    val tmp = File.createTempFile("afm_archive_", ".tmp", cacheDir)
    try {
        fs.openRead(path).use { input -> tmp.outputStream().use { input.copyTo(it) } }
    } catch (e: Exception) {
        tmp.delete()
        throw e
    }
    return tmp
}

/** Lists the entries of an archive. Call on an IO dispatcher. */
internal suspend fun listArchive(fs: Fs, path: FsPath, cacheDir: File): List<ArchiveEntryInfo> {
    val spec = specFor(fs, path) ?: throw IOException("Not a supported archive")
    val out = ArrayList<ArchiveEntryInfo>()
    when (spec.container) {
        Container.SINGLE -> out += ArchiveEntryInfo(outputName(spec, path.name), -1, false)
        Container.SEVEN_Z -> {
            val tmp = copyToTemp(fs, path, cacheDir)
            try {
                SevenZFile.builder().setFile(tmp).get().use { z ->
                    for (e in z.entries) out += ArchiveEntryInfo(e.name, e.size, e.isDirectory)
                }
            } catch (e: Exception) {
                throw archiveError(e)
            } finally {
                tmp.delete()
            }
        }
        Container.RAR -> {
            val tmp = copyToTemp(fs, path, cacheDir)
            try {
                RarArchive(tmp).use { a ->
                    for (h in a.fileHeaders) out += ArchiveEntryInfo(h.fileName, h.fullUnpackSize, h.isDirectory)
                }
            } catch (e: Exception) {
                throw archiveError(e)
            } finally {
                tmp.delete()
            }
        }
        else -> fs.openRead(path).use { raw ->
            openStreamArchive(spec.container, spec.comp, raw).use { arc ->
                while (true) {
                    val e = arc.nextEntry ?: break
                    out += ArchiveEntryInfo(e.name, e.size, e.isDirectory)
                }
            }
        }
    }
    return out
}

/** "." or "./" entries some tars put in front of the real paths: benign, not counted as skipped. */
private fun benignRootEntry(entryName: String): Boolean {
    val normalized = entryName.replace('\\', '/')
    if (normalized.startsWith("/")) return false
    return normalized.split('/').all { it.isEmpty() || it == "." }
}

private fun safeRelative(entryName: String): FsPath? {
    val normalized = entryName.replace('\\', '/')
    if (normalized.startsWith("/")) return null
    val parts = normalized.split('/').filter { it.isNotEmpty() && it != "." }
    if (parts.isEmpty() || parts.any { it == ".." }) return null
    return try {
        FsPath(parts)
    } catch (e: IllegalArgumentException) {
        null
    }
}

/** Archive entry name with backslashes normalised and any leading "./" segments removed. */
private fun normalizedEntry(name: String): String {
    var n = name.replace('\\', '/')
    while (n.startsWith("./")) n = n.removePrefix("./")
    return n
}

private suspend fun copyStream(input: InputStream, out: OutputStream): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        // Cancelling a sync/extraction must stop at the current chunk, not after the whole file.
        currentCoroutineContext().ensureActive()
        val n = input.read(buffer)
        if (n < 0) break
        out.write(buffer, 0, n)
        total += n
    }
    return total
}

/**
 * Extracts [path] next to itself (into a new folder named after the archive, or the single file
 * for a plain .gz/.xz/.bz2/…). Call on an IO dispatcher. Returns a human summary line. Entry names
 * that would escape the target (absolute, `..`) are skipped; tar symlinks/hard links are skipped.
 */
internal suspend fun extractArchive(fs: Fs, path: FsPath, cacheDir: File, destFs: Fs = fs, destParent: FsPath? = null, onProgress: (String) -> Unit): String {
    val spec = specFor(fs, path) ?: throw IOException("Not a supported archive")
    // Where the extracted files go: next to the archive by default, or in destParent on destFs
    // (a nested archive opened from the temporary folder extracts next to the outer archive).
    val parent = destParent ?: path.parent ?: FsPath.Root

    if (spec.container == Container.SINGLE) {
        val target = parent.child(uniqueExtractName(destFs, parent, outputName(spec, path.name)))
        val part = (target.parent ?: FsPath.Root).child(target.name + ".part")
        var written = 0L
        try {
            fs.openRead(path).use { raw ->
                decompress(spec.comp!!, raw).use { inp ->
                    destFs.openWrite(part, WriteMode.Truncate).use { out -> written = copyStream(inp, out) }
                }
            }
            destFs.rename(part, target, replace = false)
        } catch (e: CancellationException) {
            runCatching { destFs.delete(part) }
            throw e
        } catch (e: Exception) {
            runCatching { destFs.delete(part) }
            throw archiveError(e)
        }
        return "Extracted ${target.name} (${formatBytes(written)})"
    }

    val baseName = spec.stem.ifEmpty { path.name.replace('.', '_') + "_extracted" }
    val targetRoot = parent.child(uniqueExtractName(destFs, parent, baseName))
    destFs.createDirectory(targetRoot)
    var count = 0
    var skipped = 0
    var bytes = 0L

    suspend fun store(entryName: String, isDir: Boolean, input: InputStream?) {
        val rel = safeRelative(entryName)
        if (rel == null) {
            if (!benignRootEntry(entryName)) skipped++
            return
        }
        if (isDir) {
            destFs.createDirectory(rel.under(targetRoot))
            return
        }
        val dest = rel.under(targetRoot)
        dest.parent?.let { destFs.createDirectory(it) }
        onProgress("Extracting $entryName")
        // Write to a ".part" and rename on completion: an interrupted extraction (cancel, error)
        // never leaves a truncated file under the real name.
        val part = (dest.parent ?: FsPath.Root).child(dest.name + ".part")
        try {
            destFs.openWrite(part, WriteMode.Truncate).use { out -> bytes += copyStream(input!!, out) }
            destFs.rename(part, dest, replace = false)
        } catch (ex: Exception) {
            runCatching { destFs.delete(part) }
            throw ex
        }
        count++
    }

    try {
        when (spec.container) {
            Container.SEVEN_Z -> {
                val tmp = copyToTemp(fs, path, cacheDir)
                try {
                    SevenZFile.builder().setFile(tmp).get().use { z ->
                        while (true) {
                            val e = z.nextEntry ?: break
                            if (e.isDirectory) {
                                store(e.name, true, null)
                            } else {
                                z.getInputStream(e).use { store(e.name, false, it) }
                            }
                        }
                    }
                } finally {
                    tmp.delete()
                }
            }
            Container.RAR -> {
                val tmp = copyToTemp(fs, path, cacheDir)
                try {
                    RarArchive(tmp).use { a ->
                        val headers = a.fileHeaders
                        if (headers.any { it.isEncrypted }) throw IOException(passwordMessage())
                        for (h in headers) {
                            when {
                                h.isDirectory -> store(h.fileName, true, null)
                                // RAR5/RAR4 symlinks carry S_IFLNK in the Unix file attr; their data
                                // is a link target, not file content — skip them like tar links.
                                h.fileAttr and 0xF000 == 0xA000 -> skipped++
                                else -> a.getInputStream(h).use { store(h.fileName, false, it) }
                            }
                        }
                    }
                } finally {
                    tmp.delete()
                }
            }
            else -> fs.openRead(path).use { raw ->
                openStreamArchive(spec.container, spec.comp, raw).use { arc ->
                    while (true) {
                        val e = arc.nextEntry ?: break
                        when {
                            e.isDirectory -> store(e.name, true, null)
                            // tar symlinks / hard links cannot be created through Fs: skip them.
                            e is TarArchiveEntry && (e.isSymbolicLink || e.isLink) -> skipped++
                            e is ZipArchiveEntry && e.generalPurposeBit?.usesEncryption() == true -> throw IOException(passwordMessage())
                            e is ArjArchiveEntry && !arc.canReadEntryData(e) -> skipped++
                            else -> store(e.name, false, arc)
                        }
                    }
                }
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw archiveError(e)
    }
    val skippedNote = if (skipped > 0) ", skipped $skipped unsafe entries" else ""
    return "Extracted $count file(s), ${formatBytes(bytes)} into ${targetRoot.name}/$skippedNote"
}

/**
 * Extracts just the one entry [entryName] of the archive at [path] into the plain file [dest]
 * (e.g. a small text or photo tapped in the archive list, or a nested archive to open next).
 * Returns false when the archive has no such entry. Call on an IO dispatcher.
 */
internal suspend fun extractEntryTo(fs: Fs, path: FsPath, cacheDir: File, entryName: String, dest: File): Boolean {
    val spec = specFor(fs, path) ?: throw IOException("Not a supported archive")
    val want = normalizedEntry(entryName)
    dest.parentFile?.let { if (!it.exists()) it.mkdirs() }
    try {
        val found: Boolean = when (spec.container) {
            Container.SINGLE -> {
                if (want != outputName(spec, path.name)) return false
                fs.openRead(path).use { raw ->
                    decompress(spec.comp!!, raw).use { inp -> dest.outputStream().use { copyStream(inp, it) } }
                }
                true
            }
            Container.SEVEN_Z -> {
                val tmp = copyToTemp(fs, path, cacheDir)
                try {
                    SevenZFile.builder().setFile(tmp).get().use { z ->
                        while (true) {
                            val e = z.nextEntry ?: break
                            if (e.isDirectory || normalizedEntry(e.name) != want) continue
                            z.getInputStream(e).use { inp -> dest.outputStream().use { copyStream(inp, it) } }
                            return true
                        }
                    }
                    false
                } finally {
                    tmp.delete()
                }
            }
            Container.RAR -> {
                val tmp = copyToTemp(fs, path, cacheDir)
                try {
                    RarArchive(tmp).use { a ->
                        for (h in a.fileHeaders) {
                            if (h.isDirectory || normalizedEntry(h.fileName) != want) continue
                            if (h.isEncrypted) throw IOException(passwordMessage())
                            if (h.fileAttr and 0xF000 == 0xA000) return false
                            a.getInputStream(h).use { inp -> dest.outputStream().use { copyStream(inp, it) } }
                            return true
                        }
                    }
                    false
                } finally {
                    tmp.delete()
                }
            }
            else -> fs.openRead(path).use { raw ->
                openStreamArchive(spec.container, spec.comp, raw).use { arc ->
                    while (true) {
                        val e = arc.nextEntry ?: break
                        if (e.isDirectory || normalizedEntry(e.name) != want) continue
                        if (e is ZipArchiveEntry && e.generalPurposeBit?.usesEncryption() == true) throw IOException(passwordMessage())
                        if (e is TarArchiveEntry && (e.isSymbolicLink || e.isLink)) return false
                        dest.outputStream().use { out -> copyStream(arc, out) }
                        return true
                    }
                    false
                }
            }
        }
        if (!found) dest.delete()
        return found
    } catch (e: CancellationException) {
        dest.delete()
        throw e
    } catch (e: Exception) {
        dest.delete()
        if (e is IOException && e.message == passwordMessage()) throw e
        throw archiveError(e)
    }
}

/** A name in [parent] that is not taken yet: extraction never overwrites an existing entry. */
private suspend fun uniqueExtractName(fs: Fs, parent: FsPath, wanted: String): String {
    // A failed listing must not be treated as "empty folder": that could overwrite an existing
    // entry with the same name. Let the error propagate.
    val existing = fs.list(parent).map { it.path.name }.toSet()

    if (wanted !in existing) return wanted
    val dot = wanted.lastIndexOf('.')
    val base = if (dot > 0) wanted.substring(0, dot) else wanted
    val ext = if (dot > 0) wanted.substring(dot) else ""
    var i = 2
    while (true) {
        val candidate = "$base ($i)$ext"
        if (candidate !in existing) return candidate
        i++
    }
}
