package com.nikosm.filemanager.data
import com.nikosm.filemanager.i18n.Tr

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.Settings
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.LocalFs
import com.nikosm.filemanager.fs.RootFs
import com.nikosm.filemanager.fs.SuRootShell
import com.nikosm.filemanager.sftp.SftpFs
import com.nikosm.filemanager.sftp.SftpTarget
import com.nikosm.filemanager.smb.SmbFs
import com.nikosm.filemanager.smb.SmbTarget
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object FsFactory {

    fun open(context: Context, storage: Storage, String: String, keyPem: String?? = null): Fs = when (storage.kind) {
        StorageKind.SMB -> SmbFs(
            SmbTarget(host = storage.host, share = storage.share, username = storage.username, port = storage.port),
            String,
        )

        StorageKind.SFTP -> SftpFs(
            SftpTarget(host = storage.host, username = storage.username, port = storage.port),
            String,
            PinnedHostKeys.get(context),
            keyPem = keyPem ?: AppStore(context).sftpKey(storage.id),
        )
    }

    fun localFolder(context: Context, name: String): LocalFs {
        // A name starting with "/" is a folder in shared phone storage (e.g. "/Download/Sync");
        // anything else is a folder under the app's own external files dir, as before.
        val root = if (name.startsWith("/")) Environment.getExternalStorageDirectory() else context.getExternalFilesDir(null)
        return LocalFs(File(root, name.trimStart('/')).apply { mkdirs() }.toPath())
    }

    /** Shared phone storage as an Fs, when "All files access" has been granted. */
    fun sharedRoot(context: Context): LocalFs? =
        if (hasSharedAccess()) LocalFs(Environment.getExternalStorageDirectory().toPath()) else null

    fun localRoot(context: Context): LocalFs =
        LocalFs(context.getExternalFilesDir(null)!!.toPath())

    const val STORAGE_LOCAL = "local"
    const val STORAGE_VAULT = "vault"
    const val STORAGE_APP_FILES = "appfiles"
    const val STORAGE_SYSTEM = "system"
    const val STORAGE_TEMP = "temp"

    /** Scratch folder for files opened straight out of an archive (cacheDir/archive_tmp). */
    fun tempRoot(context: Context): File = File(context.applicationContext.cacheDir, "archive_tmp").apply { mkdirs() }

    /** Deletes the archive scratch files (called when the app starts; they are rebuilt on demand). */
    fun clearTempRoot(context: Context) {
        val dir = File(context.applicationContext.cacheDir, "archive_tmp")
        runCatching {
            dir.listFiles()?.forEach { it.deleteRecursively() }
        }
    }

    /** True when the user granted "All files access" (MANAGE_EXTERNAL_STORAGE). */
    fun hasSharedAccess(): Boolean = Environment.isExternalStorageManager()

    /** The real directory behind a local storage id, or null (remote storage, or no permission). */
    fun localRootFor(context: Context, storageId: String): java.io.File? = when {
        storageId == STORAGE_APP_FILES -> context.getExternalFilesDir(null)
        storageId == STORAGE_LOCAL -> if (hasSharedAccess()) Environment.getExternalStorageDirectory() else null
        storageId == STORAGE_SYSTEM -> File("/")
        storageId.startsWith("volume:") -> {
            val uuid = storageId.removePrefix("volume:")
            val manager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
            manager?.storageVolumes?.firstOrNull { it.uuid == uuid }?.directory
        }
        else -> null
    }

    data class RemovableVolume(val id: String, val label: String, val path: String = "")

    /** Mounted removable volumes (USB OTG, SD card), each usable as storage id "volume:<uuid>". */
    fun removableVolumes(context: Context): List<RemovableVolume> {
        val manager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager ?: return emptyList()
        return manager.storageVolumes.mapNotNull { volume ->
            val uuid = volume.uuid ?: return@mapNotNull null
            if (!volume.isRemovable) return@mapNotNull null
            val state = volume.state
            if (state != Environment.MEDIA_MOUNTED && state != Environment.MEDIA_MOUNTED_READ_ONLY) return@mapNotNull null
            val label = runCatching { volume.getDescription(context) }.getOrNull() ?: Tr.t("Removable storage")
            RemovableVolume("volume:$uuid", label, volume.directory?.absolutePath ?: "")
        }
    }

    /**
     * A fresh, private connection for [storageId] that the caller closes — never the shared
     * FsSessions entry, so a long transfer cannot collide with browsing or thumbnails on the same
     * backend session. Local storages are plain LocalFs instances (nothing to close).
     */
    fun openPrivate(context: Context, store: AppStore, storageId: String): Fs? {
        if (storageId == STORAGE_SYSTEM) return systemFs()
        if (storageId == STORAGE_TEMP) return LocalFs(tempRoot(context).toPath())
        localRootFor(context, storageId)?.let { return localFs(storageId, it) }
        if (storageId == STORAGE_VAULT) return com.nikosm.filemanager.vault.VaultManager.fs(context)
        if (storageId == ImmichApi.STORAGE_ID) return if (ImmichApi.account(store) != null) ImmichFs(context) else null
        val storage = store.storage(storageId) ?: return null
        return open(context, storage, store.storagePassword(storage.id))
    }

    // What an app without root may list at "/": SELinux denies listing the root directory itself,
    // while these top-level directories are readable. The System storage shows them under "/".
    private val SYSTEM_ROOT_ENTRIES = listOf("system", "vendor", "product", "system_ext", "odm", "etc", "mnt")

    private fun localFs(storageId: String, root: File): LocalFs =
        LocalFs(root.toPath(), if (storageId == STORAGE_SYSTEM) SYSTEM_ROOT_ENTRIES else null)

    /** System storage: read-only LocalFs by default; the real "/" through su when root is on. */
    private fun systemFs(): Fs =
        if (Prefs.rootEnabled.value) RootFs(SuRootShell) else localFs(STORAGE_SYSTEM, File("/"))

    /** Resolves a route's storage id to an [Fs]: app files, shared storage, a volume, or a server. */
    fun resolve(context: Context, store: AppStore, storageId: String): Fs? {
        if (storageId == STORAGE_SYSTEM) return systemFs()
        if (storageId == STORAGE_TEMP) return LocalFs(tempRoot(context).toPath())
        localRootFor(context, storageId)?.let { return localFs(storageId, it) }
        if (storageId == STORAGE_VAULT) return com.nikosm.filemanager.vault.VaultManager.fs(context)
        if (storageId == ImmichApi.STORAGE_ID) return if (ImmichApi.account(store) != null) ImmichFs(context) else null
        return store.storage(storageId)?.let { FsSessions.get(store, it) }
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
        sessions.getOrPut(storage.id) { FsFactory.open(store.appContext, storage, store.storagePassword(storage.id)) }

    fun evict(id: String) {
        sessions.remove(id)?.let { FsFactory.close(it) }
    }
}
