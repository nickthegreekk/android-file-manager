package com.nikosm.filemanager.ui

import com.nikosm.filemanager.data.TextCodec
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream

/** What a file's bytes say it is, regardless of the name it carries. */
enum class SniffKind { IMAGE, VIDEO, AUDIO, PDF, ARCHIVE, TEXT }

/**
 * Content sniffing for files whose extension is missing or unknown (a renamed 7z, an MP4 with no
 * ".mp4", a text file called "notes.bak", …). Reads a small head of the file and matches the magic
 * numbers of the common containers: archives (7z, rar, zip, gzip, bzip2, xz, zstd, lz4, Z, tar, ar,
 * cpio, arj), images, video (MP4/MOV/3GP/Matroska/AVI/FLV/MPEG-TS/PS/WMV), audio, PDF, and plain
 * text (UTF-8/UTF-16 without control characters).
 */
object Sniff {
    /** 512 bytes is enough: tar's "ustar" sits at offset 257. */
    const val HEAD = 512

    internal fun readHead(input: InputStream, n: Int = HEAD): ByteArray {
        val buf = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = input.read(buf, off, n - off)
            if (r < 0) break
            off += r
        }
        return if (off == n) buf else buf.copyOf(off)
    }

    /** Sniffs the first bytes of [path]; null when it cannot be read or nothing matches. */
    suspend fun kind(fs: Fs, path: FsPath): SniffKind? = withContext(Dispatchers.IO) {
        val head = try {
            fs.openRead(path).use { readHead(it) }
        } catch (e: Exception) {
            null
        } ?: return@withContext null
        kindOf(head)
    }

    internal fun ByteArray.u8(i: Int): Int = if (i in indices) this[i].toInt() and 0xFF else -1

    internal fun ByteArray.ascii(i: Int, s: String): Boolean {
        if (i < 0 || i + s.length > size) return false
        for (k in s.indices) if ((this[i + k].toInt() and 0xFF) != s[k].code) return false
        return true
    }

    internal fun ByteArray.starts(vararg bytes: Int): Boolean {
        if (size < bytes.size) return false
        for (k in bytes.indices) if ((this[k].toInt() and 0xFF) != bytes[k]) return false
        return true
    }

    /** What the bytes of [head] say the file is; null when they say nothing useful. */
    fun kindOf(head: ByteArray): SniffKind? {
        if (head.isEmpty()) return null

        // Documents.
        if (head.ascii(0, "%PDF-")) return SniffKind.PDF

        // UTF-16 text with a byte-order mark (checked before audio: FF FE would also match an
        // MPEG frame sync, and a BOM is the far more likely meaning of those first two bytes).
        if ((head.starts(0xFF, 0xFE) || head.starts(0xFE, 0xFF)) && head.size >= 4) return SniffKind.TEXT

        // Archives.
        if (head.starts(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C)) return SniffKind.ARCHIVE           // 7z
        if (head.ascii(0, "Rar!") && head.u8(4) == 0x1A) return SniffKind.ARCHIVE                  // rar 4/5
        if (head.starts(0x50, 0x4B) && (head.u8(2) == 0x03 || head.u8(2) == 0x05 || head.u8(2) == 0x07)) {
            return SniffKind.ARCHIVE                                                               // zip
        }
        if (head.starts(0x1F, 0x8B)) return SniffKind.ARCHIVE                                      // gzip
        if (head.ascii(0, "BZh") && head.u8(3) in 0x31..0x39) return SniffKind.ARCHIVE             // bzip2
        if (head.starts(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00)) return SniffKind.ARCHIVE              // xz
        if (head.starts(0x28, 0xB5, 0x2F, 0xFD)) return SniffKind.ARCHIVE                          // zstd
        if (head.starts(0x04, 0x22, 0x4D, 0x18)) return SniffKind.ARCHIVE                          // lz4 frame
        if (head.starts(0x1F, 0x9D)) return SniffKind.ARCHIVE                                      // compress .Z
        if (head.ascii(257, "ustar")) return SniffKind.ARCHIVE                                     // tar
        if (head.ascii(0, "!<arch>\n")) return SniffKind.ARCHIVE                                   // ar / deb
        if (head.ascii(0, "070701") || head.ascii(0, "070702") || head.ascii(0, "070707")) return SniffKind.ARCHIVE // cpio
        if (head.starts(0x60, 0xEA)) return SniffKind.ARCHIVE                                      // arj

        // Images.
        if (head.starts(0xFF, 0xD8, 0xFF)) return SniffKind.IMAGE                                  // jpeg
        if (head.starts(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)) return SniffKind.IMAGE   // png
        if (head.ascii(0, "GIF87a") || head.ascii(0, "GIF89a")) return SniffKind.IMAGE              // gif
        if (head.starts(0x49, 0x49, 0x2A, 0x00) || head.starts(0x4D, 0x4D, 0x00, 0x2A)) return SniffKind.IMAGE // tiff
        if (head.starts(0x00, 0x00, 0x01, 0x00)) return SniffKind.IMAGE                             // ico
        if (head.ascii(0, "BM") && head.size >= 14) return SniffKind.IMAGE                          // bmp

        // RIFF containers.
        if (head.ascii(0, "RIFF")) {
            if (head.ascii(8, "WEBP")) return SniffKind.IMAGE
            if (head.ascii(8, "AVI ")) return SniffKind.VIDEO
            if (head.ascii(8, "WAVE")) return SniffKind.AUDIO
        }

        // ISO base media (MP4/MOV/3GP/M4A and HEIF/AVIF images): a "ftyp" box with a brand.
        if (head.ascii(4, "ftyp")) {
            // A short "ftyp" file (fewer than 12 bytes) has no brand to read: an ISO base media
            // header still counts as video rather than throwing IndexOutOfBounds.
            if (head.size < 12) return SniffKind.VIDEO
            val brand = String(head, 8, 4, Charsets.ISO_8859_1)
            return when {
                brand in setOf("heic", "heix", "hevc", "hevx", "mif1", "msf1", "avif", "avis") -> SniffKind.IMAGE
                brand in setOf("M4A ", "M4B ", "M4P ", "F4A ", "F4B ") -> SniffKind.AUDIO
                else -> SniffKind.VIDEO
            }
        }
        if (head.ascii(4, "moov") || head.ascii(4, "mdat") || head.ascii(4, "wide")) return SniffKind.VIDEO

        // Video.
        if (head.starts(0x1A, 0x45, 0xDF, 0xA3)) return SniffKind.VIDEO                            // matroska / webm
        if (head.ascii(0, "FLV") && head.u8(3) == 1) return SniffKind.VIDEO                         // flv
        if (head.starts(0x00, 0x00, 0x01, 0xBA)) return SniffKind.VIDEO                            // mpeg-ps
        if (head.starts(0x00, 0x00, 0x01, 0xB3)) return SniffKind.VIDEO                            // mpeg video
        if (head.starts(0x30, 0x26, 0xB2, 0x75, 0x8E, 0x66, 0xCF, 0x11)) return SniffKind.VIDEO    // asf / wmv
        if (head.size > 188 && head.u8(0) == 0x47 && head.u8(188) == 0x47) return SniffKind.VIDEO   // mpeg-ts

        // Audio.
        if (head.ascii(0, "fLaC")) return SniffKind.AUDIO                                          // flac
        if (head.ascii(0, "OggS")) return SniffKind.AUDIO                                          // ogg
        if (head.ascii(0, "ID3")) return SniffKind.AUDIO                                           // mp3 with ID3
        if (head.u8(0) == 0xFF && head.u8(1) and 0xE0 == 0xE0 && head.u8(1) and 0x06 != 0) return SniffKind.AUDIO // mp3 frame
        if (head.ascii(0, "#!AMR")) return SniffKind.AUDIO                                         // amr
        if (head.ascii(0, "FORM") && (head.ascii(8, "AIFF") || head.ascii(8, "AIFC"))) return SniffKind.AUDIO
        if (head.ascii(0, ".snd")) return SniffKind.AUDIO                                          // au

        // Plain text: UTF-8 without binary control characters.
        val decoded = String(head, Charsets.UTF_8)
        val broken = decoded.count { it == '\uFFFD' }
        if (broken <= decoded.length / 10 && !TextCodec.looksBinary(decoded)) return SniffKind.TEXT

        return null
    }
}
