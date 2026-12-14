package com.nikosm.filemanager.data

import android.content.Context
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
