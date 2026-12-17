package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Hands files to another app through the system share sheet (ACTION_SEND /
 * ACTION_SEND_MULTIPLE). Same rules as "Open with": local files are shared in place through
 * [FileProvider] as content:// URIs; remote files (SMB/SFTP) are copied to `cacheDir/share`
 * first, because the receiving app cannot read our Fs. That copy is cleared on the next app
 * start. Folders are not shared (Android shares files, not directories) — callers skip them.
 *
 * Returns the number of URIs shared, or a failure if nothing could be prepared.
 */
suspend fun launchShare(context: Context, storageId: String, paths: List<FsPath>): Result<Int> =
    launchShareItems(context, paths.map { storageId to it })

/** Shares files that may live on different storages through one chooser. */
suspend fun launchShareItems(context: Context, items: List<Pair<String, FsPath>>): Result<Int> {
    return try {
        val store = AppStore(context)
        val fss = HashMap<String, Fs>()
        fun fsFor(id: String): Fs =
            fss.getOrPut(id) {
                FsFactory.resolve(context, store, id) ?: throw IllegalStateException("Storage not available")
            }
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val uris = ArrayList<Uri>()
        val mimes = ArrayList<String>()
        val names = HashSet<String>()
        for ((storageId, path) in items) {
            val fs = fsFor(storageId)
            val stat = withContext(Dispatchers.IO) { fs.stat(path) }
            if (stat.isDirectory) continue
            var name = path.name
            if (!names.add(name)) {
                val dot = name.lastIndexOf('.')
                val base = if (dot > 0) name.substring(0, dot) else name
                val ext = if (dot > 0) name.substring(dot) else ""
                var i = 2
                while (true) {
                    val candidate = "$base ($i)$ext"
                    if (names.add(candidate)) {
                        name = candidate
                        break
                    }
                    i++
                }
            }
            val local = if (name == path.name) localFileFor(context, storageId, path) else null
            val file = if (local != null) {
                local
            } else {
                val dest = File(dir, name)
                withContext(Dispatchers.IO) {
                    fs.openRead(path).use { input -> dest.outputStream().use { input.copyTo(it) } }
                }
                dest
            }
            uris += FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            mimes += mimeTypeOf(path.name)
        }
        if (uris.isEmpty()) return Result.success(0)
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND)
                .setType(mimes[0])
                .putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            val type = if (mimes.all { it == mimes[0] }) mimes[0] else "*/*"
            Intent(Intent.ACTION_SEND_MULTIPLE)
                .setType(type)
                .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        // ClipData is what carries the read grant to the targets the chooser picks on Android 4.1+.
        val clip = ClipData.newRawUri("files", uris[0])
        for (i in 1 until uris.size) clip.addItem(ClipData.Item(uris[i]))
        intent.clipData = clip
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(
            Intent.createChooser(intent, Tr.t("Share")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        Result.success(uris.size)
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/** Deletes copies made for sharing — called when the app starts. */
fun clearShareCache(context: Context) {
    runCatching { File(context.cacheDir, "share").deleteRecursively() }
}
