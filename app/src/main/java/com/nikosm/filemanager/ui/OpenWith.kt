package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.FileProvider
import androidx.core.graphics.drawable.toBitmap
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

/** One installed app that can open a file: the activity handling ACTION_VIEW for its MIME type. */
data class OpenWithApp(val component: ComponentName, val label: String)

/**
 * The installed apps that can open [name] (ACTION_VIEW for its MIME type; for an unknown type
 * application/octet-stream, i.e. apps registered for any type), minus this app, sorted by label.
 */
fun openWithApps(context: Context, name: String): List<OpenWithApp> {
    val pm = context.packageManager
    val intent = Intent(Intent.ACTION_VIEW).setType(mimeTypeOf(name))
    val seen = HashSet<String>()
    return pm.queryIntentActivities(intent, 0).mapNotNull { ri ->
        val act = ri.activityInfo ?: return@mapNotNull null
        if (act.packageName == context.packageName) return@mapNotNull null
        val comp = ComponentName(act.packageName, act.name)
        if (!seen.add(comp.flattenToString())) return@mapNotNull null
        OpenWithApp(comp, ri.loadLabel(pm).toString())
    }.sortedBy { it.label.lowercase() }
}

/** The app's icon as a bitmap (load off the main thread; null when the app is gone). */
fun openWithIcon(context: Context, app: OpenWithApp): ImageBitmap? = try {
    context.packageManager.getActivityIcon(app.component).toBitmap(64, 64).asImageBitmap()
} catch (e: Exception) {
    null
}

/**
 * The local file for [path]: shared storage, app files and volumes are shared in place; remote
 * files (SMB/SFTP/…) are copied to `cacheDir/openwith` first, because the receiving app has no
 * way to read our Fs. The copy is cleared on next app start.
 */
suspend fun prepareOpenWithFile(context: Context, storageId: String, path: FsPath): File {
    localFileFor(context, storageId, path)?.let { return it }
    val store = AppStore(context)
    val fs = FsFactory.resolve(context, store, storageId) ?: error("Storage not available")
    val dir = File(context.cacheDir, "openwith").apply { mkdirs() }
    val dest = File(dir, path.name)
    withContext(Dispatchers.IO) {
        fs.openRead(path).use { input -> dest.outputStream().use { input.copyTo(it) } }
    }
    return dest
}

private fun viewIntent(context: Context, path: FsPath, file: File): Intent {
    val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    return Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mimeTypeOf(path.name))
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
}

/** Hands a file to one specific app (picked in [OpenWithDialog]). */
suspend fun launchOpenWithApp(context: Context, storageId: String, path: FsPath, app: OpenWithApp): Result<Unit> {
    return try {
        val file = prepareOpenWithFile(context, storageId, path)
        context.startActivity(viewIntent(context, path, file).setComponent(app.component))
        Result.success(Unit)
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/** Hands a file to another app through the system chooser ("Open with VLC / PDF viewer / …"). */
suspend fun launchOpenWith(context: Context, storageId: String, path: FsPath): Result<Unit> {
    return try {
        val file = prepareOpenWithFile(context, storageId, path)
        val intent = viewIntent(context, path, file)
        context.startActivity(Intent.createChooser(intent, Tr.t("Open with")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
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
