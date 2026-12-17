package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** MIME type for a file name, or application/octet-stream when unknown. */
fun mimeTypeOf(name: String): String {
    val ext = extensionOf(name)
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
        ?: when (ext) {
            "md" -> "text/markdown"
            "mkv" -> "video/x-matroska"
            "yaml", "yml" -> "text/yaml"
            else -> "application/octet-stream"
        }
}

/**
 * Hands a file to another app ("Open with VLC / PDF viewer / …").
 *
 * - Local files (shared storage, app files, removable volume) are shared in place through
 *   [FileProvider] as a `content://` URI — no copy.
 * - Remote files (SMB/SFTP) are copied to `cacheDir/openwith` first, because the receiving app has
 *   no way to read our [com.nikosm.filemanager.fs.Fs]. That copy is cleared on next app start.
 */
suspend fun launchOpenWith(context: Context, storageId: String, path: FsPath): Result<Unit> {
    return try {
        val store = AppStore(context)
        val local = localFileFor(context, storageId, path)
        val file = if (local != null) {
            local
        } else {
            val fs = FsFactory.resolve(context, store, storageId)
                ?: return Result.failure(IllegalStateException("Storage not available"))
            val dir = File(context.cacheDir, "openwith").apply { mkdirs() }
            val dest = File(dir, path.name)
            withContext(Dispatchers.IO) {
                fs.openRead(path).use { input -> dest.outputStream().use { input.copyTo(it) } }
            }
            dest
        }
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mimeTypeOf(path.name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(
            Intent.createChooser(intent, Tr.t("Open with")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        Result.success(Unit)
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/** The real file for a local storage id, or null when the file lives on a server. */
fun localFileFor(context: Context, storageId: String, path: FsPath): File? {
    val root = FsFactory.localRootFor(context, storageId) ?: return null
    return File(root, path.segments.joinToString("/"))
}

/** Deletes copies made for "Open with" — called when the app starts. */
fun clearOpenWithCache(context: Context) {
    runCatching { File(context.cacheDir, "openwith").deleteRecursively() }
}
