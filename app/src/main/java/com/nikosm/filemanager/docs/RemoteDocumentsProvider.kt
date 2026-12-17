package com.nikosm.filemanager.docs
import com.nikosm.filemanager.i18n.Tr

import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.Environment
import android.os.Handler
import android.os.HandlerThread
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import android.util.Base64
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.data.FsSessions
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsException
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.FsStat
import com.nikosm.filemanager.ui.mimeTypeOf
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * Exposes the configured storages (SMB/SFTP), app files, shared storage and removable volumes as
 * SAF document roots, so other apps' file pickers ("Open with…", "Save to…") can see them without
 * root and without a mount.
 *
 * Read-only by design: openDocument only hands out a read-only descriptor (a pipe for remote files,
 * because the remote file has no seekable local descriptor). Write/create support is a later step.
 */
class RemoteDocumentsProvider : DocumentsProvider() {

    private val store: AppStore by lazy { AppStore(context!!.applicationContext) }

    override fun onCreate(): Boolean = true

    // ---- document ids: base64url("<storageId>\n/<path>") ----

    private fun encode(storageId: String, path: FsPath): String =
        Base64.encodeToString(
            "$storageId\n${path.toString()}".toByteArray(Charsets.UTF_8),
            Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING,
        )

    private fun decode(documentId: String): Pair<String, FsPath> {
        val raw = String(Base64.decode(documentId, Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING), Charsets.UTF_8)
        val newline = raw.indexOf('\n')
        if (newline < 0) throw FileNotFoundException("Bad document id")
        return raw.substring(0, newline) to FsPath.of(raw.substring(newline + 1))
    }

    private fun fsFor(storageId: String): Fs =
        FsFactory.resolve(context!!, store, storageId) ?: throw FileNotFoundException("Storage not available")

    // ---- roots ----

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val columns = projection ?: arrayOf(
            Root.COLUMN_ROOT_ID, Root.COLUMN_DOCUMENT_ID, Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY, Root.COLUMN_FLAGS, Root.COLUMN_ICON, Root.COLUMN_AVAILABLE_BYTES,
        )
        val out = MatrixCursor(columns)
        val ctx = context!!

        if (FsFactory.hasSharedAccess()) {
            out.newRow()
                .add(Root.COLUMN_ROOT_ID, "local")
                .add(Root.COLUMN_DOCUMENT_ID, encode(FsFactory.STORAGE_LOCAL, FsPath.Root))
                .add(Root.COLUMN_TITLE, Tr.t("Internal storage"))
                .add(Root.COLUMN_SUMMARY, Tr.t("This device"))
                .add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY)
                .add(Root.COLUMN_ICON, android.R.drawable.ic_menu_agenda)
        }
        out.newRow()
            .add(Root.COLUMN_ROOT_ID, FsFactory.STORAGE_APP_FILES)
            .add(Root.COLUMN_DOCUMENT_ID, encode(FsFactory.STORAGE_APP_FILES, FsPath.Root))
            .add(Root.COLUMN_TITLE, Tr.t("App files"))
            .add(Root.COLUMN_SUMMARY, Tr.t("File Manager private folder"))
            .add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY)
            .add(Root.COLUMN_ICON, android.R.drawable.ic_menu_manage)

        for (storage in store.storages()) {
            out.newRow()
                .add(Root.COLUMN_ROOT_ID, storage.id)
                .add(Root.COLUMN_DOCUMENT_ID, encode(storage.id, FsPath.Root))
                .add(Root.COLUMN_TITLE, storage.name)
                .add(Root.COLUMN_SUMMARY, storage.url)
                .add(Root.COLUMN_FLAGS, 0)
                .add(Root.COLUMN_ICON, android.R.drawable.ic_menu_share)
        }
        for (volume in FsFactory.removableVolumes(ctx)) {
            out.newRow()
                .add(Root.COLUMN_ROOT_ID, volume.id)
                .add(Root.COLUMN_DOCUMENT_ID, encode(volume.id, FsPath.Root))
                .add(Root.COLUMN_TITLE, volume.label)
                .add(Root.COLUMN_SUMMARY, Tr.t("Removable storage"))
                .add(Root.COLUMN_FLAGS, Root.FLAG_LOCAL_ONLY)
                .add(Root.COLUMN_ICON, android.R.drawable.ic_menu_save)
        }
        return out
    }

    private fun includeStat(out: MatrixCursor, documentId: String, displayName: String, stat: FsStat) {
        val row = out.newRow()
        row.add(Document.COLUMN_DOCUMENT_ID, documentId)
        row.add(Document.COLUMN_DISPLAY_NAME, displayName)
        row.add(Document.COLUMN_MIME_TYPE, if (stat.isDirectory) Document.MIME_TYPE_DIR else mimeTypeOf(DisplayNames.forStat(displayName)))
        row.add(Document.COLUMN_SIZE, if (stat.isDirectory) 0L else stat.size)
        row.add(Document.COLUMN_LAST_MODIFIED, stat.mtimeMillis)
        row.add(Document.COLUMN_FLAGS, if (stat.isDirectory) Document.FLAG_DIR_PREFERS_GRID else 0)
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val out = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val (storageId, path) = decode(documentId)
        val stat = runBlocking { fsFor(storageId).stat(path) }
        val name = if (path.isRoot) rootTitle(storageId) else path.name
        includeStat(out, documentId, name, stat)
        return out
    }

    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor {
        val out = MatrixCursor(projection ?: DEFAULT_DOCUMENT_PROJECTION)
        val (storageId, parent) = decode(parentDocumentId)
        val children = runBlocking { fsFor(storageId).list(parent) }
        for (child in children) {
            includeStat(out, encode(storageId, child.path), child.path.name, child)
        }
        return out
    }

    override fun getDocumentType(documentId: String): String {
        val (storageId, path) = decode(documentId)
        val stat = runBlocking { fsFor(storageId).stat(path) }
        return if (stat.isDirectory) Document.MIME_TYPE_DIR else mimeTypeOf(path.name)
    }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        if (signal?.isCanceled == true) throw OperationCanceledException()
        val ctx = context!!
        val (storageId, path) = decode(documentId)
        val localRoot = FsFactory.localRootFor(ctx, storageId)
        if (localRoot != null) {
            val file = File(localRoot, path.segments.joinToString("/"))
            val flags = when {
                mode == "r" -> ParcelFileDescriptor.MODE_READ_ONLY
                mode.startsWith("w") || mode.startsWith("rw") ->
                    ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or
                        (if (mode.contains('t')) ParcelFileDescriptor.MODE_TRUNCATE else 0)
                else -> ParcelFileDescriptor.MODE_READ_ONLY
            }
            return ParcelFileDescriptor.open(file, flags)
        }
        if (mode != "r") throw UnsupportedOperationException("Writing to remote storage is not supported yet")
        // A pipe is not seekable: MediaPlayer (gallery preview, etc.) fails on it with
        // "setDataSourceFD failed". A proxy file descriptor is seekable and reads through Fs.
        val fs = fsFor(storageId)
        val storageManager = ctx.getSystemService(Context.STORAGE_SERVICE) as StorageManager
        return storageManager.openProxyFileDescriptor(
            ParcelFileDescriptor.MODE_READ_ONLY,
            FsProxyFileCallback(fs, path),
            proxyThreadHandler,
        )
    }

    private val proxyThreadHandler: Handler by lazy {
        Handler(HandlerThread("docs-proxy").apply { start() }.looper)
    }

    private fun rootTitle(storageId: String): String = when (storageId) {
        FsFactory.STORAGE_LOCAL -> Tr.t("Internal storage")
        FsFactory.STORAGE_APP_FILES -> Tr.t("App files")
        else -> store.storage(storageId)?.name
            ?: FsFactory.removableVolumes(context!!).firstOrNull { it.id == storageId }?.label
            ?: Tr.t("Storage")
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        return try {
            val (ps, pp) = decode(parentDocumentId)
            val (cs, cp) = decode(documentId)
            ps == cs && cp.relativeTo(pp) != null
        } catch (e: Exception) {
            false
        }
    }

    companion object {
        private val DEFAULT_DOCUMENT_PROJECTION = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
        )
    }
}

/** Tiny helper so the mime lookup gets the display name, not a path. */
private object DisplayNames {
    fun forStat(name: String): String = name
}

/**
 * Serves a remote file through a seekable proxy file descriptor: onRead(offset, …) reopens the Fs
 * stream at the requested offset when it is not sequential. Runs on the provider's handler thread.
 */
private class FsProxyFileCallback(private val fs: Fs, private val path: FsPath) : ProxyFileDescriptorCallback() {

    private var size = -1L
    private var input: InputStream? = null
    private var position = -1L

    // ProxyFileDescriptorCallback callers expect ErrnoException, not raw Fs/IO exceptions.
    private fun <T> errno(block: () -> T): T = try {
        block()
    } catch (e: android.system.ErrnoException) {
        throw e
    } catch (e: FsException.NotFound) {
        throw android.system.ErrnoException("open", android.system.OsConstants.ENOENT)
    } catch (e: FsException.AccessDenied) {
        throw android.system.ErrnoException("open", android.system.OsConstants.EACCES)
    } catch (e: Exception) {
        throw android.system.ErrnoException("read", android.system.OsConstants.EIO)
    }

    override fun onGetSize(): Long = errno {
        if (size < 0) size = runBlocking { fs.stat(path).size }
        size
    }

    override fun onRead(offset: Long, length: Int, data: ByteArray): Int = errno {
        var stream = input
        if (stream == null || offset != position) {
            runCatching { stream?.close() }
            stream = runBlocking { fs.openRead(path, offset) }
            input = stream
            position = offset
        }
        val n = stream.read(data, 0, length)
        if (n > 0) position += n
        if (n < 0) 0 else n
    }

    override fun onRelease() {
        runCatching { input?.close() }
        input = null
    }
}
