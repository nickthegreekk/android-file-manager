package com.nikosm.filemanager.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextCodecTest {
    @Test fun plainUtf8StaysUtf8() {
        val d = TextCodec.decode("café ✓".toByteArray(Charsets.UTF_8))
        assertEquals("café ✓", d.text)
        assertEquals(TextCodec.Encoding.UTF8, d.encoding)
    }

    @Test fun utf8BomIsKeptOnSave() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "hello".toByteArray(Charsets.UTF_8)
        val d = TextCodec.decode(bytes)
        assertEquals("hello", d.text)
        assertEquals(TextCodec.Encoding.UTF8_BOM, d.encoding)
        assertArrayEquals(bytes, TextCodec.encode(d.text, d.encoding).bytes)
    }

    @Test fun utf16WithBomRoundTrips() {
        val le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "hi ✓".toByteArray(Charsets.UTF_16LE)
        val d = TextCodec.decode(le)
        assertEquals("hi ✓", d.text)
        assertEquals(TextCodec.Encoding.UTF16_LE, d.encoding)
        assertArrayEquals(le, TextCodec.encode(d.text, d.encoding).bytes)
        val be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + "hi ✓".toByteArray(Charsets.UTF_16BE)
        val db = TextCodec.decode(be)
        assertEquals(TextCodec.Encoding.UTF16_BE, db.encoding)
        assertArrayEquals(be, TextCodec.encode(db.text, db.encoding).bytes)
    }

    @Test fun latin1BytesAreNotReplaced() {
        val bytes = "café".toByteArray(Charsets.ISO_8859_1)
        val d = TextCodec.decode(bytes)
        assertEquals("café", d.text)
        assertEquals(TextCodec.Encoding.LATIN1, d.encoding)
        assertArrayEquals(bytes, TextCodec.encode(d.text, d.encoding).bytes)
    }

    @Test fun latin1FileThatGainsOutsideCharsIsSavedAsUtf8() {
        val enc = TextCodec.encode("café Ελλάδα", TextCodec.Encoding.LATIN1)
        assertEquals(TextCodec.Encoding.UTF8, enc.encoding)
        assertEquals("café Ελλάδα", enc.bytes.toString(Charsets.UTF_8))
    }

    @Test fun binaryContentIsDetected() {
        assertTrue(TextCodec.looksBinary(TextCodec.decode(ByteArray(512) { (it * 37 + 11).toByte() }).text))
        assertTrue(TextCodec.looksBinary("plain\u0000text"))
        assertFalse(TextCodec.looksBinary("just some text\nwith lines\tand tabs\r\n"))
        assertFalse(TextCodec.looksBinary("café ✓ Ελληνικά"))
        assertFalse(TextCodec.looksBinary(""))
    }
}
