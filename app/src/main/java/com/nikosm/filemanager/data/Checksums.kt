package com.nikosm.filemanager.data

import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.MessageDigest

/** Streaming file checksums (SHA-256 and MD5 in one pass), for any Fs. */
object Checksums {
    suspend fun of(fs: Fs, path: FsPath): Pair<String, String> = withContext(Dispatchers.IO) {
        val sha = MessageDigest.getInstance("SHA-256")
        val md5 = MessageDigest.getInstance("MD5")
        fs.openRead(path).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                sha.update(buf, 0, n)
                md5.update(buf, 0, n)
            }
        }
        hex(sha.digest()) to hex(md5.digest())
    }

    private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
}
