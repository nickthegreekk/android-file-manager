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

/**
 * Office document types, spelled out instead of trusting the device's MimeTypeMap (older ROMs do
 * not know ODF/OOXML, and an unknown type would hide every office app from the Open with list).
 */
private val OFFICE_MIME = mapOf(
    "doc" to "application/msword",
    "dot" to "application/msword",
    "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "dotx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
    "docm" to "application/vnd.ms-word.document.macroEnabled.12",
    "xls" to "application/vnd.ms-excel",
    "xlt" to "application/vnd.ms-excel",
    "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "xltx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.template",
    "xlsm" to "application/vnd.ms-excel.sheet.macroEnabled.12",
    "ppt" to "application/vnd.ms-powerpoint",
    "pot" to "application/vnd.ms-powerpoint",
    "pps" to "application/vnd.ms-powerpoint",
    "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "potx" to "application/vnd.openxmlformats-officedocument.presentationml.template",
    "ppsx" to "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
    "pptm" to "application/vnd.ms-powerpoint.presentation.macroEnabled.12",
    "odt" to "application/vnd.oasis.opendocument.text",
    "ods" to "application/vnd.oasis.opendocument.spreadsheet",
    "odp" to "application/vnd.oasis.opendocument.presentation",
    "odg" to "application/vnd.oasis.opendocument.graphics",
    "odf" to "application/vnd.oasis.opendocument.formula",
    "odm" to "application/vnd.oasis.opendocument.text-master",
    "rtf" to "application/rtf",
)

/** MIME type for a file name, or application/octet-stream when unknown. */
fun mimeTypeOf(name: String): String {
    val ext = extensionOf(name)
    OFFICE_MIME[ext]?.let { return it }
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
 * The installed apps that can open [name] (ACTION_VIEW for its MIME type), minus this app,
 * sorted by label. Queried twice: once with the type only (apps whose filter has no scheme) and
 * once with a content:// URI (apps like LibreOffice whose filter declares the "content" scheme
 * only — a type-only query misses them). One row per package (aliases of the same app collapse).
 */
fun openWithApps(context: Context, name: String): List<OpenWithApp> {
    val pm = context.packageManager
    val mime = mimeTypeOf(name)
    // A placeholder content URI just to match "content" scheme filters; the real file is sent as
    // a FileProvider content URI in launchOpenWithApp().
    val probe = Uri.parse("content://com.nikosm.filemanager.openwith/${Uri.encode(name)}")
    val intents = listOf(
        Intent(Intent.ACTION_VIEW).setType(mime),
        Intent(Intent.ACTION_VIEW).setDataAndType(probe, mime),
    )
    val seen = HashSet<String>()
    val seenPackages = HashSet<String>()
    val out = ArrayList<OpenWithApp>()
    for (intent in intents) {
        for (ri in pm.queryIntentActivities(intent, 0)) {
            val act = ri.activityInfo ?: continue
            if (act.packageName == context.packageName) continue
            // One row per app: an app whose aliases all match the type may be listed twice by
            // the system (e.g. OpenDocument Reader's STRICT_CATCH and CATCH_ALL); the first wins.
            val comp = ComponentName(act.packageName, act.name)
            if (!seen.add(comp.flattenToString()) || !seenPackages.add(act.packageName)) continue
            out += OpenWithApp(comp, ri.loadLabel(pm).toString())
        }
    }
    return out.sortedBy { it.label.lowercase() }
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
    // Unique per storage + path (two files with the same name from different folders must not
    // overwrite each other), and ".part" then rename so a failed/cancelled copy never looks
    // complete. Vault copies live here in plaintext until the vault locks or the app restarts.
    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest("$storageId|${path.toString()}".toByteArray())
        .joinToString("") { "%02x".format(it) }.take(10)
    val dot = path.name.lastIndexOf('.')
    val stem = if (dot > 0) path.name.substring(0, dot) else path.name
    val ext = if (dot > 0) path.name.substring(dot) else ""
    val dest = File(dir, "$stem-$digest$ext")
    val part = File(dir, dest.name + ".part")
    withContext(Dispatchers.IO) {
        try {
            fs.openRead(path).use { input -> part.outputStream().use { input.copyTo(it) } }
            if (!part.renameTo(dest)) {
                dest.delete()
                if (!part.renameTo(dest)) throw java.io.IOException("could not commit " + dest.name)
            }
        } catch (e: Exception) {
            runCatching { part.delete() }
            throw e
        }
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

/**
 * Deletes copies made for "Open with" — called when the app starts (everything) and when the
 * vault locks ([olderThan] = the lock time, so only files written before the lock go and an
 * immediate re-unlock's fresh copy survives).
 */
fun clearOpenWithCache(context: Context, olderThan: Long = Long.MAX_VALUE) {
    runCatching {
        val dir = File(context.cacheDir, "openwith")
        if (olderThan == Long.MAX_VALUE) {
            dir.deleteRecursively()
        } else {
            dir.listFiles()?.forEach { f -> if (f.isFile && f.lastModified() <= olderThan) f.delete() }
        }
    }
}
