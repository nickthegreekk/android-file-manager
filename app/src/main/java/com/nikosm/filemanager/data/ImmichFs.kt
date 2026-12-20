package com.nikosm.filemanager.data

import android.content.Context
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsException
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.FsStat
import com.nikosm.filemanager.fs.WriteMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The Immich library as a read-only [Fs], so the image viewer, the player, picture info, share and
 * print work on Immich assets unchanged.
 *
 * Layout: "/" lists one folder per timeline bucket (YYYY-MM); inside a bucket the files are the
 * assets, named by their original file name (uniquified within the bucket). A path is resolved
 * back to the asset id through an in-memory map filled by [list] (and refilled from the API when
 * missing); originals stream from /api/assets/{id}/original with Range requests.
 */
class ImmichFs(private val context: Context) : Fs {
    override val scheme: String = ImmichApi.STORAGE_ID

    private val store: AppStore get() = AppStore(context)

    companion object {
        private val assets = HashMap<String, ImmichAsset>()
        private val sizes = HashMap<String, Long>()
        private val buckets = HashMap<String, String>()
        private val lock = Any()

        fun clearCache() {
            synchronized(lock) {
                assets.clear()
                sizes.clear()
                buckets.clear()
            }
        }

        private fun key(path: FsPath): String = path.segments.joinToString("/")

        /** File names for the assets of one bucket, unique within the bucket. */
        fun uniqueNames(list: List<ImmichAsset>): List<String> {
            val used = HashSet<String>()
            return list.map { a ->
                var name = a.name
                if (!used.add(name)) {
                    val dot = name.lastIndexOf('.')
                    val base = if (dot > 0) name.substring(0, dot) else name
                    val ext = if (dot > 0) name.substring(dot) else ""
                    var i = 2
                    while (!used.add("$base ($i)$ext")) i++
                    name = "$base ($i)$ext"
                }
                name
            }
        }

        /** Remember a bucket's assets under their display names, so stat/openRead need no extra listing. */
        fun remember(bucket: String, list: List<ImmichAsset>, names: List<String>) {
            synchronized(lock) {
                list.forEachIndexed { i, a -> assets["$bucket/${names[i]}"] = a }
            }
        }
    }

    private suspend fun <T> apiCall(path: FsPath, block: suspend () -> T): T = try {
        block()
    } catch (e: ImmichException) {
        throw FsException.Other(path, IOException(e.message ?: "Immich error", e))
    }

    private suspend fun bucketTimeBucket(path: FsPath, name: String): String {
        synchronized(lock) { buckets[name]?.let { return it } }
        val list = apiCall(path) { ImmichApi.buckets(store) }
        synchronized(lock) {
            buckets.clear()
            for (b in list) buckets[b.name] = b.timeBucket
            return buckets[name] ?: throw FsException.NotFound(path)
        }
    }

    private suspend fun assetFor(path: FsPath): ImmichAsset? {
        synchronized(lock) { assets[key(path)]?.let { return it } }
        val parent = path.parent ?: return null
        if (parent.segments.size != 1) return null
        try {
            list(parent)
        } catch (e: FsException) {
            return null
        }
        synchronized(lock) { return assets[key(path)] }
    }

    override suspend fun stat(path: FsPath): FsStat = withContext(Dispatchers.IO) {
        val segs = path.segments
        when {
            segs.isEmpty() -> FsStat(FsPath.Root, true, 0L, 0L)
            segs.size == 1 -> {
                val tb = bucketTimeBucket(path, segs[0])
                FsStat(path, true, 0L, 0L, tb)
            }
            segs.size == 2 -> {
                val asset = apiCall(path) { assetFor(path) } ?: throw FsException.NotFound(path)
                val cached = synchronized(lock) { sizes[key(path)] }
                val size = asset.size.takeIf { it > 0 } ?: cached
                    ?: apiCall(path) { ImmichApi.originalSize(store, asset.id) }.also { s ->
                        if (s > 0) synchronized(lock) { sizes[key(path)] = s }
                    }
                FsStat(path, false, size, asset.createdAt, asset.id)
            }
            else -> throw FsException.NotFound(path)
        }
    }

    override suspend fun list(path: FsPath): List<FsStat> = withContext(Dispatchers.IO) {
        val segs = path.segments
        when {
            segs.isEmpty() -> {
                val list = apiCall(path) { ImmichApi.buckets(store) }
                synchronized(lock) {
                    buckets.clear()
                    for (b in list) buckets[b.name] = b.timeBucket
                }
                list.map { FsStat(path.child(it.name), true, 0L, 0L, it.timeBucket) }
            }
            segs.size == 1 -> {
                val tb = bucketTimeBucket(path, segs[0])
                val list = apiCall(path) { ImmichApi.bucketAssets(store, tb) }
                val names = uniqueNames(list)
                remember(segs[0], list, names)
                list.mapIndexed { i, a -> FsStat(path.child(names[i]), false, a.size, a.createdAt, a.id) }
            }
            else -> throw FsException.NotFound(path)
        }
    }

    override suspend fun openRead(path: FsPath, offset: Long): InputStream {
        val asset = apiCall(path) { assetFor(path) } ?: throw FsException.NotFound(path)
        return apiCall(path) { ImmichApi.openOriginal(store, asset.id, offset) }
    }

    override suspend fun openWrite(path: FsPath, mode: WriteMode): OutputStream =
        throw FsException.Unsupported("writing to Immich", path)

    override suspend fun createDirectory(path: FsPath) =
        throw FsException.Unsupported("creating folders in Immich", path)

    override suspend fun delete(path: FsPath, recursive: Boolean) =
        throw FsException.Unsupported("deleting from Immich", path)

    override suspend fun rename(from: FsPath, to: FsPath, replace: Boolean) =
        throw FsException.Unsupported("renaming in Immich", from)

    override suspend fun setMtime(path: FsPath, mtimeMillis: Long) =
        throw FsException.Unsupported("changing times in Immich", path)
}
