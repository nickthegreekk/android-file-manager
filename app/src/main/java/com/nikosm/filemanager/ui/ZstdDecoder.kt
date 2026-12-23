package com.nikosm.filemanager.ui

import java.io.IOException
import java.io.InputStream

/**
 * Streaming zstd decoder on the bundled libzstd (app/src/main/jni/zstd, JNI bridge zstd_jni.c):
 * the Java libraries either ship desktop-only native builds (zstd-jni) or use sun.misc.Unsafe
 * fields that Android's runtime does not have (aircompressor).
 */
internal object ZstdDecoder {
    init {
        System.loadLibrary("zstdJNI")
    }

    external fun nativeCreate(): Long
    external fun nativeFree(handle: Long)

    /**
     * One ZSTD_decompressStream step: bytes written to dst (>= 0) or a negative error code;
     * info[0] = input bytes consumed, info[1] = zstd hint (0 = current frame complete).
     */
    external fun nativeDecompress(
        handle: Long, src: ByteArray, srcOff: Int, srcLen: Int,
        dst: ByteArray, dstOff: Int, dstCap: Int, info: IntArray,
    ): Int
}

/** Decompresses one or more concatenated zstd frames from [source]. */
internal class ZstdInputStream(private val source: InputStream) : InputStream() {
    private val handle: Long = ZstdDecoder.nativeCreate().also {
        if (it == 0L) throw IOException("zstd: cannot create decoder")
    }
    private val inBuf = ByteArray(64 * 1024)
    private var inPos = 0
    private var inLen = 0
    private var eof = false
    private var closed = false
    private var hint = 1
    private val one = ByteArray(1)

    override fun read(): Int {
        val n = read(one, 0, 1)
        return if (n < 0) -1 else one[0].toInt() and 0xFF
    }

    private fun refill() {
        val n = source.read(inBuf, 0, inBuf.size)
        if (n < 0) eof = true else {
            inPos = 0
            inLen = n
        }
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (closed) throw IOException("stream closed")
        if (len == 0) return 0
        val info = IntArray(2)
        while (true) {
            if (inPos >= inLen) {
                if (eof) {
                    // hint 0 = the last frame finished; anything else means the data ended mid-frame.
                    if (hint == 0) return -1
                    throw IOException("zstd: truncated stream")
                }
                refill()
                continue
            }
            val n = ZstdDecoder.nativeDecompress(handle, inBuf, inPos, inLen - inPos, b, off, len, info)
            inPos += info[0]
            if (n < 0) throw IOException("zstd error ${-n}")
            hint = info[1]
            if (n > 0) return n
            // No output this step: either a frame boundary (hint 0) or more input is needed.
            if (hint == 0) continue
            if (inPos >= inLen) {
                if (eof) throw IOException("zstd: truncated stream")
                refill()
            } else if (info[0] == 0) {
                throw IOException("zstd: truncated stream")
            }
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        ZstdDecoder.nativeFree(handle)
        source.close()
    }
}
