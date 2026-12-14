package com.nikosm.filemanager.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.Settings
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.LocalFs
import com.nikosm.filemanager.sftp.SftpFs
import com.nikosm.filemanager.sftp.SftpTarget
import com.nikosm.filemanager.smb.SmbFs
import com.nikosm.filemanager.smb.SmbTarget
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object FsFactory {

    fun open(storage: Storage, String: String): Fs = when (storage.kind) {
        StorageKind.SMB -> SmbFs(
            SmbTarget(host = storage.host, share = storage.share, username = storage.username, port = storage.port),
            String,
        )

        StorageKind.SFTP -> SftpFs(
            SftpTarget(host = storage.host, username = storage.username, port = storage.port),
            String,
        )
    }

    fun localFolder(context: Context, name: String): LocalFs =
        LocalFs(File(context.getExternalFilesDir(null), name).apply { mkdirs() }.toPath())

    fun localRoot(context: Context): LocalFs =
        LocalFs(context.getExternalFilesDir(null)!!.toPath())

    const val STORAGE_LOCAL = "local"
    const val STORAGE_APP_FILES = "appfiles"

    /** True when the user granted "All files access" (MANAGE_EXTERNAL_STORAGE). */
    fun hasSharedAccess(): Boolean = Environment.isExternalStorageManager()

    /** Resolves a route's storage id to an [Fs]: app files, shared storage, or a configured server. */
    fun resolve(context: Context, store: AppStore, storageId: String): Fs? = when (storageId) {
        STORAGE_APP_FILES -> localRoot(context)
        STORAGE_LOCAL -> if (hasSharedAccess()) LocalFs(Environment.getExternalStorageDirectory().toPath()) else null
        else -> store.storage(storageId)?.let { FsSessions.get(store, it) }
    }

    /** Opens the system "All files access" page for this app, with a fallback to the list page. */
    fun openAllFilesSettings(context: Context) {
        val intent = Intent(
            Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
    }

    fun close(fs: Fs?) {
        (fs as? Closeable)?.let { runCatching { it.close() } }
    }
}

/**
 * One live [Fs] per storage, reused across screens — navigating folder to folder must not cost a new
 * SMB session or SSH handshake each time. Evicted when the storage is deleted.
 */
object FsSessions {
    private val sessions = ConcurrentHashMap<String, Fs>()

    fun get(store: AppStore, storage: Storage): Fs =
        sessions.getOrPut(storage.id) { FsFactory.open(storage, store.String(storage.id)) }

    fun evict(id: String) {
        sessions.remove(id)?.let { FsFactory.close(it) }
    }
}
