package com.nikosm.filemanager.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.WriteMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * What another app handed us: files to save (ACTION_SEND / ACTION_SEND_MULTIPLE) or a file to
 * open (ACTION_VIEW on a zip/tar/gzip/7z/rar/apk mime type — the name decides archive or install).
 */
data class Incoming(
    val uris: List<Uri>,
    val archive: Boolean,
    /** MIME type carried by the intent (e.g. application/vnd.android.package-archive). */
    val mimeType: String? = null,
)

fun incomingFrom(intent: Intent?): Incoming? {
    val action = intent?.action ?: return null
    return when (action) {
        Intent.ACTION_SEND -> {
            val uri = intent.uriExtra(Intent.EXTRA_STREAM) ?: intent.clipData?.getItemAt(0)?.uri
            if (uri == null) null else Incoming(listOf(uri), archive = false)
        }
        Intent.ACTION_SEND_MULTIPLE -> {
            val list = ArrayList<Uri>()
            intent.parcelableUris(Intent.EXTRA_STREAM)?.let { list.addAll(it) }
            if (list.isEmpty()) {
                intent.clipData?.let { c ->
                    for (i in 0 until c.itemCount) c.getItemAt(i).uri?.let { list.add(it) }
                }
            }
            if (list.isEmpty()) null else Incoming(list, archive = false)
        }
        Intent.ACTION_VIEW -> intent.data?.let {
            Incoming(listOf(it), archive = true, mimeType = intent.type)
        }
        else -> null
    }
}

private fun Intent.uriExtra(key: String): Uri? =
    if (Build.VERSION.SDK_INT >= 33) getParcelableExtra(key, Uri::class.java)
    else @Suppress("DEPRECATION") getParcelableExtra(key) as? Uri

private fun Intent.parcelableUris(key: String): List<Uri>? =
    if (Build.VERSION.SDK_INT >= 33) getParcelableArrayListExtra(key, Uri::class.java)
    else @Suppress("DEPRECATION") getParcelableArrayListExtra<Uri>(key)

private fun displayName(context: Context, uri: Uri): String {
    val fromQuery = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (e: Exception) {
        null
    }
    val raw = fromQuery ?: uri.lastPathSegment?.substringAfterLast('/') ?: "shared_${System.currentTimeMillis()}"
    // A provider-supplied DISPLAY_NAME is untrusted: separators and "." / ".." would resolve to
    // another folder once handed to FsPath.resolve (which splits on both '/' and '\').
    val cleaned = raw.replace('/', '_').replace('\\', '_').replace("\u0000", "").trim()
    return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "shared_${System.currentTimeMillis()}" else cleaned
}

/**
 * Copies the shared URIs into [dir] on [storageId] (each as "name.part" then renamed, a taken
 * name becomes "name (2).ext"). returns the count saved, or a failure.
 */
suspend fun saveIncoming(
    context: Context,
    uris: List<Uri>,
    storageId: String,
    dir: FsPath,
): Result<Int> = withContext(Dispatchers.IO) {
    try {
        val app = context.applicationContext
        val fs = FsFactory.resolve(app, AppStore(app), storageId)
            ?: return@withContext Result.failure(IllegalStateException("Storage not available"))
        val existing = try {
            fs.list(dir).map { it.path.name }.toMutableSet()
        } catch (e: Exception) {
            mutableSetOf<String>()
        }
        var saved = 0
        for (uri in uris) {
            var name = displayName(app, uri)
            if (name in existing) {
                val dot = name.lastIndexOf('.')
                val base = if (dot > 0) name.substring(0, dot) else name
                val ext = if (dot > 0) name.substring(dot) else ""
                var i = 2
                while ("$base ($i)$ext" in existing) i++
                name = "$base ($i)$ext"
            }
            existing += name
            val part = dir.child("$name.part")
            val dest = dir.child(name)
            try {
                val input = app.contentResolver.openInputStream(uri)
                    ?: throw IllegalStateException("Cannot read the shared file")
                input.use { src -> fs.openWrite(part, WriteMode.Truncate).use { src.copyTo(it) } }
                fs.rename(part, dest, replace = true)
                saved++
            } catch (e: Exception) {
                runCatching { fs.delete(part) }
                throw e
            }
        }
        Result.success(saved)
    } catch (e: Exception) {
        Result.failure(e)
    }
}

/**
 * Copies an incoming archive URI into the app-files storage under incoming/ and returns its FsPath
 * there (null on failure), ready for the archive viewer.
 */
suspend fun copyIncomingArchive(context: Context, uri: Uri): FsPath? = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val name = displayName(app, uri)
    val dir = File(app.getExternalFilesDir(null), "incoming").apply { mkdirs() }
    val part = File(dir, "$name.part")
    val dest = File(dir, name)
    try {
        val input = app.contentResolver.openInputStream(uri) ?: return@withContext null
        input.use { src -> part.outputStream().use { src.copyTo(it) } }
        if (!part.renameTo(dest)) {
            dest.delete()
            if (!part.renameTo(dest)) throw IOException("could not commit $name")
        }
        FsPath.of("incoming/$name")
    } catch (e: Exception) {
        runCatching { part.delete() }
        null
    }
}
