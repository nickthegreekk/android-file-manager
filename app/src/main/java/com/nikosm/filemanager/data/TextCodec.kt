package com.nikosm.filemanager.data

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Encoding used when the editor opens a text file and when text is printed.
 *
 * [decode] keeps the file as it is: a UTF-8 or UTF-16 byte-order mark is honoured, a valid UTF-8
 * stream is read as UTF-8, and anything else falls back to ISO-8859-1 so no byte is lost to a
 * replacement character. [encode] writes the text back in the same encoding; if a Latin-1 file
 * has gained characters outside Latin-1, it is saved as UTF-8 instead.
 */
object TextCodec {
    enum class Encoding { UTF8, UTF8_BOM, UTF16_LE, UTF16_BE, LATIN1 }

    class Decoded(val text: String, val encoding: Encoding)
    class Encoded(val bytes: ByteArray, val encoding: Encoding)

    fun decode(bytes: ByteArray): Decoded {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return Decoded(String(bytes, 3, bytes.size - 3, Charsets.UTF_8), Encoding.UTF8_BOM)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return Decoded(String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE), Encoding.UTF16_LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return Decoded(String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE), Encoding.UTF16_BE)
        }
        return try {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            Decoded(decoder.decode(ByteBuffer.wrap(bytes)).toString(), Encoding.UTF8)
        } catch (e: CharacterCodingException) {
            Decoded(String(bytes, Charsets.ISO_8859_1), Encoding.LATIN1)
        }
    }

    /**
     * True when decoded text looks like binary data rather than text: a NUL character, or more
     * than 3% control characters (other than tab, newline, carriage return, form feed) in the
     * first 8192 characters. Encrypted or compressed files decoded through Latin-1 look like this.
     */
    fun looksBinary(text: String): Boolean {
        if (text.isEmpty()) return false
        val n = minOf(text.length, 8192)
        var bad = 0
        for (i in 0 until n) {
            val c = text[i]
            if (c == '\u0000') return true
            if (c < ' ' && c != '\t' && c != '\n' && c != '\r' && c != '\u000C') bad++
        }
        return bad * 100 > n * 3
    }

    fun encode(text: String, encoding: Encoding): Encoded = when {
        encoding == Encoding.LATIN1 && text.any { it.code > 0xFF } ->
            Encoded(text.toByteArray(Charsets.UTF_8), Encoding.UTF8)
        else -> {
            val cs: Charset = when (encoding) {
                Encoding.UTF8, Encoding.UTF8_BOM -> Charsets.UTF_8
                Encoding.UTF16_LE -> Charsets.UTF_16LE
                Encoding.UTF16_BE -> Charsets.UTF_16BE
                Encoding.LATIN1 -> Charsets.ISO_8859_1
            }
            val body = text.toByteArray(cs)
            // Write back the byte-order mark the file came with (UTF-8 with BOM, UTF-16 LE/BE).
            val prefix: ByteArray = when (encoding) {
                Encoding.UTF8_BOM -> byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
                Encoding.UTF16_LE -> byteArrayOf(0xFF.toByte(), 0xFE.toByte())
                Encoding.UTF16_BE -> byteArrayOf(0xFE.toByte(), 0xFF.toByte())
                else -> ByteArray(0)
            }
            Encoded(if (prefix.isEmpty()) body else prefix + body, encoding)
        }
    }
}
