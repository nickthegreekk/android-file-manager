package com.nikosm.filemanager.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.ExifHead
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest

/**
 * Small photo / video thumbnails for the browser lists and the Photos/Videos screens.
 *
 * Cached as 256 px JPEGs in `filesDir/thumbs/<storage>/<hash>.jpg`, where the hash covers
 * storage id, path, size and mtime — so a replaced or edited file gets a new key. A tiny
 * in-memory LRU avoids re-reading the disk cache while scrolling.
 *
 * Images are downsampled while decoding through the [Fs] stream and rotated by EXIF; videos are
 * read with MediaMetadataRetriever through a block-caching [MediaDataSource] over the Fs, so an
 * SMB/SFTP video does not have to be copied anywhere. Anything that fails returns null and the caller keeps the
 * plain kind icon.
 */
object Thumbs {
    private const val MAX = 256
    private val memory = LruCache<String, ImageBitmap>(128)
    private val gate = Semaphore(4)

    fun cacheDir(context: Context): File = File(context.applicationContext.filesDir, "thumbs").apply { mkdirs() }

    private fun hash(storageId: String, path: FsPath, size: Long, mtimeMillis: Long): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$storageId|${path.toString()}|$size|$mtimeMillis".toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun cacheFile(context: Context, storageId: String, path: FsPath, size: Long, mtimeMillis: Long): File {
        val safeStorage = storageId.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        val dir = File(cacheDir(context), safeStorage).apply { mkdirs() }
        return File(dir, hash(storageId, path, size, mtimeMillis) + ".jpg")
    }

    suspend fun load(context: Context, storageId: String, path: FsPath, size: Long, mtimeMillis: Long): ImageBitmap? {
        val name = path.name
        val isVault = storageId == com.nikosm.filemanager.vault.VaultManager.STORAGE_VAULT
        if (isVault && !com.nikosm.filemanager.vault.VaultManager.isUnlocked()) return null
        if (!isImage(name) && !isVideo(name)) return null
        val app = context.applicationContext
        val file = if (isVault) vaultFile(app, path, size, mtimeMillis) else cacheFile(app, storageId, path, size, mtimeMillis)
        memory.get(file.absolutePath)?.let { return it }
        return withContext(Dispatchers.IO) {
            prune(app)
            decodeCached(file, isVault)?.let { return@withContext it }
            // Only a few thumbnails are generated at once: scrolling a big SMB/SFTP folder queues
            // the rest instead of opening dozens of parallel reads on the same server.
            gate.withPermit {
                // Another load may have produced this file while this one waited for a slot.
                decodeCached(file, isVault)?.let { return@withPermit it }
                val fs = FsFactory.resolve(app, AppStore(app), storageId) ?: return@withPermit null
                val bitmap = try {
                    if (isImage(name)) imageThumb(fs, path, size) else videoThumb(fs, path, size)
                } catch (e: Exception) {
                    null
                } ?: return@withPermit null
                runCatching {
                    if (isVault) saveVault(file, bitmap) else file.outputStream().use { out -> bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out) }
                }
                val image = bitmap.asImageBitmap()
                memory.put(file.absolutePath, image)
                image
            }
        }
    }

    /** The disk-cached thumbnail of [file], or null (a broken cache file is deleted). */
    private fun decodeCached(file: File, isVault: Boolean): ImageBitmap? {
        if (!file.exists()) return null
        val cached = if (isVault) decodeVault(file) else runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
        if (cached == null) {
            file.delete()
            return null
        }
        val image = cached.asImageBitmap()
        memory.put(file.absolutePath, image)
        return image
    }

    private val rnd = java.security.SecureRandom()

    /** File name of the encrypted thumbnail for a vault entry (path inside the vault). */
    fun vaultThumbName(path: FsPath, size: Long, mtimeMillis: Long): String =
        hash(com.nikosm.filemanager.vault.VaultManager.STORAGE_VAULT, path, size, mtimeMillis) + ".enc"

    private fun vaultFile(context: Context, path: FsPath, size: Long, mtimeMillis: Long): File {
        val dir = com.nikosm.filemanager.vault.VaultManager.thumbsDir(context).apply { mkdirs() }
        return File(dir, vaultThumbName(path, size, mtimeMillis))
    }

    private fun decodeVault(file: File): Bitmap? {
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        if (bytes.size < 12 + 16) return null
        val nonce = bytes.copyOfRange(0, 12)
        val ct = bytes.copyOfRange(12, bytes.size)
        val plain = runCatching { com.nikosm.filemanager.vault.AesGcm.open(com.nikosm.filemanager.vault.VaultManager.key(), nonce, ct) }.getOrNull() ?: return null
        return BitmapFactory.decodeByteArray(plain, 0, plain.size)
    }

    private fun saveVault(file: File, bitmap: Bitmap) {
        val out = java.io.ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
        val nonce = ByteArray(12).also { rnd.nextBytes(it) }
        val ct = com.nikosm.filemanager.vault.AesGcm.seal(com.nikosm.filemanager.vault.VaultManager.key(), nonce, out.toByteArray())
        file.writeBytes(nonce + ct)
    }

    fun clearMemory() {
        memory.evictAll()
    }

    private suspend fun imageThumb(fs: Fs, path: FsPath, size: Long): Bitmap? {
        // Small/medium images are read once and decoded from memory; big ones use three streamed
        // passes (bounds, decode, EXIF) so the whole file never sits in RAM.
        if (size in 1..16L * 1024 * 1024) {
            val bytes = fs.openRead(path).use { it.readBytes() }
            if (bytes.isNotEmpty() && bytes.size <= 16 * 1024 * 1024) return decodeImageBytes(bytes)
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        fs.openRead(path).use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX && bounds.outHeight / (sample * 2) >= MAX) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = fs.openRead(path).use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        // EXIF sits in the header: read a small head instead of streaming the whole photo again.
        val orientation = try {
            ExifHead.read(fs, path, size)?.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val rotated = applyExifOrientation(decoded, orientation)
        return scaleToMax(rotated, MAX)
    }

    private fun decodeImageBytes(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX && bounds.outHeight / (sample * 2) >= MAX) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null
        val orientation = try {
            ExifInterface(ByteArrayInputStream(bytes))
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        return scaleToMax(applyExifOrientation(decoded, orientation), MAX)
    }

    @Volatile
    private var lastPrune = 0L

    /** Keeps filesDir/thumbs bounded: files older than 30 days or beyond 100 MB are deleted. */
    private fun prune(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastPrune < 60_000) return
        lastPrune = now
        runCatching {
            val maxBytes = 100L * 1024 * 1024
            val maxAge = 30L * 24 * 3600 * 1000
            var total = 0L
            cacheDir(context).walkTopDown().filter { it.isFile }
                .sortedByDescending { it.lastModified() }
                .forEach { f ->
                    total += f.length()
                    if (total > maxBytes || now - f.lastModified() > maxAge) f.delete()
                }
        }
    }

    private suspend fun videoThumb(fs: Fs, path: FsPath, size: Long): Bitmap? {
        if (size <= 0) return null
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(FsMediaDataSource(fs, path, size))
            val frame = retriever.frameAtTime ?: retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            return scaleToMax(frame, MAX)
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun scaleToMax(bitmap: Bitmap, max: Int): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val longest = maxOf(w, h)
        if (longest <= max) return bitmap
        val ratio = max.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(bitmap, (w * ratio).toInt().coerceAtLeast(1), (h * ratio).toInt().coerceAtLeast(1), true)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    /**
     * MediaMetadataRetriever reads a video through this; blocks of 256 KiB are fetched from the
     * Fs on demand (a few kept in memory), so only the parts it asks for travel over SMB/SFTP.
     */
    private class FsMediaDataSource(
        private val fs: Fs,
        private val path: FsPath,
        private val length: Long,
    ) : MediaDataSource() {
        private val blockSize = 256 * 1024
        private val blocks = object : LinkedHashMap<Long, ByteArray>(8, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?) = size > 8
        }

        private suspend fun block(index: Long): ByteArray? {
            synchronized(blocks) { blocks[index]?.let { return it } }
            val buffer = ByteArray(blockSize)
            var filled = 0
            fs.openRead(path, index * blockSize).use { input ->
                while (filled < blockSize) {
                    val n = input.read(buffer, filled, blockSize - filled)
                    if (n <= 0) break
                    filled += n
                }
            }
            if (filled <= 0) return null
            val data = if (filled == blockSize) buffer else buffer.copyOf(filled)
            synchronized(blocks) { blocks[index] = data }
            return data
        }

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (position >= length) return -1
            if (size == 0) return 0
            val index = position / blockSize
            val inBlock = (position % blockSize).toInt()
            val data = runBlocking(Dispatchers.IO) { block(index) } ?: return -1
            if (inBlock >= data.size) return -1
            val n = minOf(size.toLong(), (data.size - inBlock).toLong(), length - position).toInt()
            System.arraycopy(data, inBlock, buffer, offset, n)
            return n
        }

        override fun getSize(): Long = length

        override fun close() {
            synchronized(blocks) { blocks.clear() }
        }
    }
}

/** State for a thumbnail of [path]: null while loading, stays null when there is none. */
@Composable
fun rememberThumb(context: Context, storageId: String, path: FsPath, size: Long, mtimeMillis: Long): ImageBitmap? {
    if (!isImage(path.name) && !isVideo(path.name)) return null
    val bitmap by produceState<ImageBitmap?>(initialValue = null, storageId, path, size, mtimeMillis) {
        value = Thumbs.load(context, storageId, path, size, mtimeMillis)
    }
    return bitmap
}
