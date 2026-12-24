package com.nikosm.filemanager.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SniffTest {
    private fun bytes(vararg v: Int): ByteArray = ByteArray(v.size) { v[it].toByte() }

    private fun withAscii(prefix: ByteArray, offset: Int, text: String, total: Int = 512): ByteArray {
        val out = ByteArray(total)
        prefix.copyInto(out)
        for (i in text.indices) out[offset + i] = text[i].code.toByte()
        return out
    }

    @Test
    fun archivesByMagic() {
        assertEquals(SniffKind.ARCHIVE, Sniff.kindOf(bytes(0x37, 0x7A, 0xBC, 0xAF, 0x27, 0x1C, 0x00, 0x04)))
        assertEquals(SniffKind.ARCHIVE, Sniff.kindOf(bytes(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00)))
        assertEquals(SniffKind.ARCHIVE, Sniff.kindOf(bytes(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00)))
        assertEquals(SniffKind.ARCHIVE, Sniff.kindOf(bytes(0x1F, 0x8B, 0x08, 0x00, 0x00)))
        assertEquals(SniffKind.ARCHIVE, Sniff.kindOf(bytes(0x42, 0x5A, 0x68, 0x39, 0x31, 0x41, 0x59)))
        assertEquals(SniffKind.ARCHIVE, Sniff.kindOf(bytes(0xFD, 0x37, 0x7A, 0x58, 0x5A, 0x00, 0x00, 0x00)))
        assertEquals(SniffKind.ARCHIVE, Sniff.kindOf(bytes(0x28, 0xB5, 0x2F, 0xFD, 0x00, 0x00)))
        assertEquals(SniffKind.ARCHIVE, Sniff.kindOf(bytes(0x04, 0x22, 0x4D, 0x18, 0x00, 0x00)))
        assertEquals(SniffKind.ARCHIVE, Sniff.kindOf(bytes(0x1F, 0x9D, 0x90, 0x00)))
        assertEquals(SniffKind.ARCHIVE, Sniff.kindOf(withAscii(ByteArray(0), 257, "ustar")))
        assertEquals(SniffKind.ARCHIVE, Sniff.kindOf(withAscii(ByteArray(0), 0, "!<arch>\n")))
        assertEquals(SniffKind.ARCHIVE, Sniff.kindOf(withAscii(ByteArray(0), 0, "070701")))
        assertEquals(SniffKind.ARCHIVE, Sniff.kindOf(bytes(0x60, 0xEA, 0x00, 0x00)))
    }

    @Test
    fun imagesAudioVideoPdfByMagic() {
        assertEquals(SniffKind.IMAGE, Sniff.kindOf(bytes(0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10)))
        assertEquals(SniffKind.IMAGE, Sniff.kindOf(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
        assertEquals(SniffKind.IMAGE, Sniff.kindOf(withAscii(ByteArray(0), 0, "GIF89a")))
        assertEquals(SniffKind.IMAGE, Sniff.kindOf(withAscii(withAscii(ByteArray(0), 0, "RIFF"), 8, "WEBP")))
        assertEquals(SniffKind.VIDEO, Sniff.kindOf(withAscii(withAscii(ByteArray(0), 4, "ftyp"), 8, "isom")))
        assertEquals(SniffKind.VIDEO, Sniff.kindOf(withAscii(withAscii(ByteArray(0), 4, "ftyp"), 8, "qt  ")))
        assertEquals(SniffKind.IMAGE, Sniff.kindOf(withAscii(withAscii(ByteArray(0), 4, "ftyp"), 8, "heic")))
        assertEquals(SniffKind.AUDIO, Sniff.kindOf(withAscii(withAscii(ByteArray(0), 4, "ftyp"), 8, "M4A ")))
        assertEquals(SniffKind.VIDEO, Sniff.kindOf(bytes(0x1A, 0x45, 0xDF, 0xA3, 0x9F, 0x42, 0x86, 0x81)))
        assertEquals(SniffKind.VIDEO, Sniff.kindOf(withAscii(withAscii(ByteArray(0), 0, "RIFF"), 8, "AVI ")))
        assertEquals(SniffKind.AUDIO, Sniff.kindOf(withAscii(withAscii(ByteArray(0), 0, "RIFF"), 8, "WAVE")))
        assertEquals(SniffKind.VIDEO, Sniff.kindOf(bytes(0x00, 0x00, 0x01, 0xBA, 0x44, 0x00)))
        assertEquals(SniffKind.VIDEO, Sniff.kindOf(bytes(0x30, 0x26, 0xB2, 0x75, 0x8E, 0x66, 0xCF, 0x11)))
        assertEquals(SniffKind.AUDIO, Sniff.kindOf(withAscii(ByteArray(0), 0, "fLaC")))
        assertEquals(SniffKind.AUDIO, Sniff.kindOf(withAscii(ByteArray(0), 0, "ID3")))
        assertEquals(SniffKind.AUDIO, Sniff.kindOf(bytes(0xFF, 0xFB, 0x90, 0x00)))
        assertEquals(SniffKind.AUDIO, Sniff.kindOf(withAscii(ByteArray(0), 0, "OggS")))
        assertEquals(SniffKind.PDF, Sniff.kindOf(withAscii(ByteArray(0), 0, "%PDF-1.7")))
        // A truncated "ftyp" header (8-11 bytes) must not crash the sniffer.
        assertEquals(SniffKind.VIDEO, Sniff.kindOf(withAscii(ByteArray(0), 4, "ftyp", total = 8)))
        assertEquals(SniffKind.VIDEO, Sniff.kindOf(withAscii(ByteArray(0), 4, "ftyp", total = 10)))
    }

    @Test
    fun textAndUnknownBytes() {
        assertEquals(SniffKind.TEXT, Sniff.kindOf("hello, notes\nsecond line".toByteArray()))
        assertEquals(SniffKind.TEXT, Sniff.kindOf(bytes(0xFF, 0xFE, 0x68, 0x00, 0x69, 0x00)))
        assertNull(Sniff.kindOf(ByteArray(0)))
        // Random high bytes with no known magic are not claimed as text.
        val binary = ByteArray(300) { ((it * 37 + 129) and 0xFF).toByte() }
        assertNull(Sniff.kindOf(binary)?.takeIf { it == SniffKind.TEXT })
    }
}
