package com.nikosm.filemanager.vault

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom

/**
 * Encrypted blob format for vault files. All integers are big-endian.
 *
 * header (81 bytes):
 *   0..7    magic "FMVLT002"
 *   8       format version (2)
 *   9..12   chunk size in plaintext bytes
 *   13..20  file nonce (8 random bytes)
 *   21..32  key nonce (12 random bytes)
 *   33..80  wrapped file key: AES-256-GCM(vault key, key nonce, file key[32], aad = header[0..32])
 *
 * then frames, one per chunk:  [u32 ciphertext length][ciphertext]
 * a data chunk is AES-256-GCM(file key, nonce = fileNonce || u32 i, aad = header[0..32] || u32 i);
 * ciphertext length = plaintext length + 16 (tag). The last frame is a terminator: a chunk with a
 * zero-length plaintext (16 bytes). The length prefix makes the sequential stream unambiguous.
 */
object ChunkedFile {
    const val MAGIC = "FMVLT002"
    const val VERSION = 2
    const val DEFAULT_CHUNK_SIZE = 1 shl 20
    const val TAG_SIZE = 16
    const val FILE_NONCE_SIZE = 8
    const val KEY_NONCE_SIZE = 12
    const val PREFIX_SIZE = 33
    const val HEADER_SIZE = 81
    const val FRAME_LEN_SIZE = 4
    const val TERMINATOR_FRAME_SIZE = FRAME_LEN_SIZE + TAG_SIZE
    private const val FILE_KEY_SIZE = 32
    private const val MIN_CHUNK = 512
    private const val MAX_CHUNK = 64 shl 20

    private val WRAP_AAD = "fmvault:filekey:v2".toByteArray(Charsets.US_ASCII)
    private val random = SecureRandom()

    class CorruptException(message: String) : IOException(message)

    class Header(val chunkSize: Int, val fileNonce: ByteArray, val fileKey: ByteArray, val prefix: ByteArray)

    fun readHeader(input: InputStream, vaultKey: ByteArray): Header {
        val buf = ByteArray(HEADER_SIZE)
        if (readUpTo(input, buf) != HEADER_SIZE) throw CorruptException("truncated header")
        if (String(buf, 0, 8, Charsets.US_ASCII) != MAGIC) throw CorruptException("not a vault file")
        if (buf[8].toInt() != VERSION) throw CorruptException("unsupported version ${buf[8]}")
        val chunkSize = readInt(buf, 9)
        if (chunkSize < MIN_CHUNK || chunkSize > MAX_CHUNK) throw CorruptException("bad chunk size $chunkSize")
        val prefix = buf.copyOfRange(0, PREFIX_SIZE)
        val fileNonce = buf.copyOfRange(13, 21)
        val keyNonce = buf.copyOfRange(21, 33)
        val wrapped = buf.copyOfRange(PREFIX_SIZE, HEADER_SIZE)
        val fileKey = try {
            AesGcm.open(vaultKey, keyNonce, wrapped, WRAP_AAD)
        } catch (e: Exception) {
            throw CorruptException("cannot unwrap file key")
        }
        if (fileKey.size != FILE_KEY_SIZE) throw CorruptException("bad file key")
        return Header(chunkSize, fileNonce, fileKey, prefix)
    }

    /** Plaintext layout derived from the ciphertext length. */
    class Layout(val chunkSize: Int, val fullChunks: Long, val partialLen: Int, val plainSize: Long) {
        val dataChunks: Long get() = fullChunks + if (partialLen > 0) 1 else 0

        /** Byte offset of the frame (length prefix) of data chunk [index]. */
        fun frameOffset(index: Long): Long = HEADER_SIZE + index * (FRAME_LEN_SIZE + chunkSize.toLong() + TAG_SIZE)

        fun chunkPlainSize(index: Long): Int = if (index < fullChunks) chunkSize else partialLen
    }

    fun layout(totalLen: Long, chunkSize: Int): Layout {
        val frame = FRAME_LEN_SIZE.toLong() + chunkSize + TAG_SIZE
        val term = TERMINATOR_FRAME_SIZE.toLong()
        val t = totalLen - HEADER_SIZE
        if (t < term) throw CorruptException("truncated blob")
        if (t == term) return Layout(chunkSize, 0, 0, 0L)
        val x = t - term
        val q = x / frame
        val rem = (x % frame).toInt()
        if (rem == 0) return Layout(chunkSize, q, 0, q * chunkSize)
        if (rem <= FRAME_LEN_SIZE + TAG_SIZE) throw CorruptException("bad chunk boundary")
        val partial = rem - FRAME_LEN_SIZE - TAG_SIZE
        if (partial >= chunkSize) throw CorruptException("bad last chunk")
        return Layout(chunkSize, q, partial, q * chunkSize + partial)
    }

    private fun chunkNonce(fileNonce: ByteArray, index: Long): ByteArray {
        val n = ByteArray(KEY_NONCE_SIZE)
        System.arraycopy(fileNonce, 0, n, 0, FILE_NONCE_SIZE)
        writeInt(n, FILE_NONCE_SIZE, index.toInt())
        return n
    }

    private fun chunkAad(prefix: ByteArray, index: Long): ByteArray {
        val a = ByteArray(PREFIX_SIZE + 4)
        System.arraycopy(prefix, 0, a, 0, PREFIX_SIZE)
        writeInt(a, PREFIX_SIZE, index.toInt())
        return a
    }

    fun encryptChunk(fileKey: ByteArray, prefix: ByteArray, fileNonce: ByteArray, index: Long, plain: ByteArray, len: Int): ByteArray =
        AesGcm.seal(fileKey, chunkNonce(fileNonce, index), if (len == plain.size) plain else plain.copyOf(len), chunkAad(prefix, index))

    fun decryptChunk(header: Header, index: Long, cipher: ByteArray): ByteArray {
        return try {
            AesGcm.open(header.fileKey, chunkNonce(header.fileNonce, index), cipher, chunkAad(header.prefix, index))
        } catch (e: Exception) {
            throw CorruptException("chunk $index failed authentication")
        }
    }

    fun encryptAll(plain: ByteArray, vaultKey: ByteArray, chunkSize: Int = DEFAULT_CHUNK_SIZE): ByteArray {
        val out = ByteArrayOutputStream()
        Output(out, vaultKey, chunkSize).use { it.write(plain) }
        return out.toByteArray()
    }

    fun decryptAll(cipher: ByteArray, vaultKey: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        SequentialInput(ByteArrayInputStream(cipher), vaultKey).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    /** Streaming encrypting output. Close writes the terminator and closes the underlying stream. */
    class Output(
        private val out: OutputStream,
        vaultKey: ByteArray,
        private val chunkSize: Int = DEFAULT_CHUNK_SIZE,
    ) : OutputStream() {
        private val fileKey = ByteArray(FILE_KEY_SIZE).also { random.nextBytes(it) }
        private val fileNonce = ByteArray(FILE_NONCE_SIZE).also { random.nextBytes(it) }
        private val prefix: ByteArray
        private val buf = ByteArray(chunkSize)
        private var bufLen = 0
        private var chunkIndex = 0L
        private var closed = false

        init {
            if (chunkSize < MIN_CHUNK || chunkSize > MAX_CHUNK) throw IllegalArgumentException("bad chunk size $chunkSize")
            val keyNonce = ByteArray(KEY_NONCE_SIZE).also { random.nextBytes(it) }
            prefix = ByteArray(PREFIX_SIZE)
            MAGIC.toByteArray(Charsets.US_ASCII).copyInto(prefix, 0)
            prefix[8] = VERSION.toByte()
            writeInt(prefix, 9, chunkSize)
            fileNonce.copyInto(prefix, 13)
            keyNonce.copyInto(prefix, 21)
            val wrapped = AesGcm.seal(vaultKey, keyNonce, fileKey, WRAP_AAD)
            out.write(prefix)
            out.write(wrapped)
        }

        private fun writeFrame(cipher: ByteArray) {
            val lb = ByteArray(FRAME_LEN_SIZE)
            writeInt(lb, 0, cipher.size)
            out.write(lb)
            out.write(cipher)
        }

        override fun write(b: Int) {
            write(byteArrayOf(b.toByte()), 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (closed) throw IOException("stream closed")
            var o = off
            var left = len
            while (left > 0) {
                val n = minOf(left, chunkSize - bufLen)
                System.arraycopy(b, o, buf, bufLen, n)
                bufLen += n
                o += n
                left -= n
                if (bufLen == chunkSize) flushChunk()
            }
        }

        private fun flushChunk() {
            writeFrame(encryptChunk(fileKey, prefix, fileNonce, chunkIndex, buf, bufLen))
            chunkIndex++
            bufLen = 0
        }

        override fun close() {
            if (closed) return
            closed = true
            if (bufLen > 0) flushChunk()
            writeFrame(encryptChunk(fileKey, prefix, fileNonce, chunkIndex, buf, 0))
            out.flush()
            out.close()
        }
    }

    /** Streaming decrypting input (sequential). Requires the terminator and rejects trailing data. */
    class SequentialInput(input: InputStream, vaultKey: ByteArray) : InputStream() {
        private val input = input
        private val header = readHeader(input, vaultKey)
        private var chunkIndex = 0L
        private var buf = ByteArray(0)
        private var pos = 0
        private var done = false

        private fun prepare(): Boolean {
            if (buf.isNotEmpty() && pos < buf.size) return true
            if (done) return false
            val lb = ByteArray(FRAME_LEN_SIZE)
            if (readUpTo(input, lb) != FRAME_LEN_SIZE) throw CorruptException("missing terminator")
            val clen = readInt(lb, 0)
            if (clen < TAG_SIZE || clen > header.chunkSize + TAG_SIZE) throw CorruptException("bad chunk length $clen")
            val cipher = ByteArray(clen)
            if (readUpTo(input, cipher) != clen) throw CorruptException("truncated chunk")
            val p = decryptChunk(header, chunkIndex, cipher)
            if (p.isEmpty()) {
                if (clen != TAG_SIZE) throw CorruptException("bad terminator")
                if (input.read() != -1) throw CorruptException("trailing data after terminator")
                done = true
                return false
            }
            if (p.size > header.chunkSize) throw CorruptException("oversize chunk")
            chunkIndex++
            buf = p
            pos = 0
            return true
        }

        override fun read(): Int {
            if (!prepare()) return -1
            return buf[pos++].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!prepare()) return -1
            val n = minOf(len, buf.size - pos)
            System.arraycopy(buf, pos, b, off, n)
            pos += n
            return n
        }
    }

    /**
     * Random-access decrypting input: plaintext from [startOffset] to the end. [openAt] opens the
     * blob at a ciphertext offset, [totalLen] is the blob's ciphertext length.
     */
    class RangeInput(
        private val openAt: (Long) -> InputStream,
        totalLen: Long,
        vaultKey: ByteArray,
        startOffset: Long = 0L,
    ) : InputStream() {
        private val header: Header
        private val layout: Layout
        private var chunkIndex: Long
        private var buf = ByteArray(0)
        private var pos = 0
        private var remaining: Long

        init {
            if (startOffset < 0) throw IllegalArgumentException("negative offset")
            val h = openAt(0L)
            header = try {
                readHeader(h, vaultKey)
            } finally {
                h.close()
            }
            layout = layout(totalLen, header.chunkSize)
            if (startOffset > layout.plainSize) throw IOException("offset beyond end of file")
            remaining = layout.plainSize - startOffset
            chunkIndex = startOffset / header.chunkSize
            val skip = (startOffset % header.chunkSize).toInt()
            if (remaining > 0L) loadChunk()
            pos = minOf(skip, buf.size)
        }

        private fun loadChunk() {
            if (chunkIndex >= layout.dataChunks) {
                buf = ByteArray(0)
                pos = 0
                return
            }
            val expectedPlain = layout.chunkPlainSize(chunkIndex)
            val expectedCipher = expectedPlain + TAG_SIZE
            val s = openAt(layout.frameOffset(chunkIndex))
            val cipher = ByteArray(expectedCipher)
            try {
                val lb = ByteArray(FRAME_LEN_SIZE)
                if (readUpTo(s, lb) != FRAME_LEN_SIZE) throw CorruptException("truncated chunk")
                if (readInt(lb, 0) != expectedCipher) throw CorruptException("bad chunk length")
                if (readUpTo(s, cipher) != expectedCipher) throw CorruptException("truncated chunk")
            } finally {
                s.close()
            }
            buf = decryptChunk(header, chunkIndex, cipher)
            pos = 0
        }

        override fun read(): Int {
            if (remaining <= 0L) return -1
            if (pos >= buf.size) {
                chunkIndex++
                loadChunk()
                if (buf.isEmpty()) return -1
            }
            remaining--
            return buf[pos++].toInt() and 0xff
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (remaining <= 0L) return -1
            var written = 0
            while (written < len && remaining > 0L) {
                if (pos >= buf.size) {
                    chunkIndex++
                    loadChunk()
                    if (buf.isEmpty()) break
                }
                val n = minOf(len - written, buf.size - pos, remaining.toInt())
                System.arraycopy(buf, pos, b, off + written, n)
                pos += n
                written += n
                remaining -= n
            }
            return if (written == 0) -1 else written
        }

        override fun available(): Int = minOf(remaining, (buf.size - pos).toLong()).toInt()
    }

    internal fun readUpTo(input: InputStream, buf: ByteArray): Int {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) break
            off += n
        }
        return off
    }

    private fun readInt(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xff) shl 24) or ((b[off + 1].toInt() and 0xff) shl 16) or
            ((b[off + 2].toInt() and 0xff) shl 8) or (b[off + 3].toInt() and 0xff)

    private fun writeInt(b: ByteArray, off: Int, v: Int) {
        b[off] = (v ushr 24).toByte()
        b[off + 1] = (v ushr 16).toByte()
        b[off + 2] = (v ushr 8).toByte()
        b[off + 3] = v.toByte()
    }
}
