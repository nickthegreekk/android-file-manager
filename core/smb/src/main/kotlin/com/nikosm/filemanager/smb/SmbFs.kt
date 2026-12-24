package com.nikosm.filemanager.smb

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msdtyp.FileTime
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileAllInformation
import com.hierynomus.msfscc.fileinformation.FileBasicInformation
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation
import com.hierynomus.msfscc.fileinformation.FileStandardInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsException
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.FsStat
import com.nikosm.filemanager.fs.isTimeout
import com.nikosm.filemanager.fs.WriteMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/**
 * An SMB2/3 share as an [Fs], over smbj.
 *
 * One SMB session per instance, opened on first use and reused: reconnecting per operation is what
 * makes naive SMB clients slow. All calls run on [Dispatchers.IO], and every smbj error is
 * translated into an [FsException] so callers never see NTSTATUS.
 *
 * Still missing before this is useful against a real share, and known on purpose:
 * writes at an offset for resumed transfers (smbj's File.write(buffer, offset) is there, the
 * bookkeeping is not), and verification of [setMtime] against Samba — see docs/DECISIONS.md.
 */
/** TCP connect / negotiate timeout and socket read timeout for every SMB session. */
private const val CONNECT_TIMEOUT_SECONDS = 15L
private const val IO_TIMEOUT_SECONDS = 30L

class SmbFs(
    private val target: SmbTarget,
    private val password: String,
) : Fs, Closeable {

    override val scheme: String = "smb"

    private val lock = Any()
    private var client: SMBClient? = null
    private var diskShare: DiskShare? = null

    private fun share(): DiskShare = synchronized(lock) {
        diskShare ?: run {
            val newClient = SMBClient(
                SmbConfig.builder()
                    .withTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .withSoTimeout(IO_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .build(),
            )
            try {
                val connection = newClient.connect(target.host, target.port)
                val session = connection.authenticate(
                    AuthenticationContext(target.username, password.toCharArray(), target.domain),
                )
                val connected = session.connectShare(target.share) as? DiskShare
                    ?: throw FsException.Unsupported(
                        "connect to \"${target.share}\" as a disk share",
                        FsPath.Root,
                    )
                client = newClient
                connected.also { diskShare = it }
            } catch (e: Exception) {
                runCatching { newClient.close() }
                throw when {
                    e is FsException -> e
                    e is SMBApiException -> e.translate(FsPath.Root)
                    e.isTimeout() -> FsException.Timeout(FsPath.Root, e)
                    else -> FsException.Other(FsPath.Root, e)
                }
            } catch (t: Throwable) {
                // Errors (not Exceptions) would otherwise escape with the client still open.
                runCatching { newClient.close() }
                throw t
            }
        }
    }

    /**
     * smbj addresses the share root as "" and separates segments with '\', which is why an [FsPath]
     * holding a literal backslash cannot be represented on SMB.
     */
    private fun smbPath(path: FsPath): String {
        path.segments.firstOrNull { '\\' in it }?.let {
            throw FsException.Unsupported("a filename containing a backslash", path)
        }
        return path.segments.joinToString("\\")
    }

    private fun reset() {
        synchronized(lock) {
            runCatching { diskShare?.close() }
            runCatching { client?.close() }
            diskShare = null
            client = null
        }
    }

    /**
     * Runs [block] on the share. A connection-level failure (Wi-Fi dropped, device sleep, the server
     * closing an idle session) leaves the cached session permanently dead — smbj then says e.g.
     * "… has already been closed" forever, even after a Retry. So drop the session and retry once
     * on a fresh connection. Server answers ([SMBApiException]) are real results and are
     * never retried.
     */
    private suspend fun <T> onShare(on: FsPath, block: DiskShare.() -> T): T =
        withContext(Dispatchers.IO) {
            try {
                share().block()
            } catch (e: SMBApiException) {
                throw e.translate(on)
            } catch (e: FsException) {
                throw e
            } catch (e: Exception) {
                // A timeout means the server is not answering: report it at once (a retry would
                // only double the wait). The session is dropped anyway — after a timeout it can be
                // half-dead, and the next attempt (Retry) should dial a fresh connection.
                // Other connection-level failures get one fresh attempt.
                if (e.isTimeout()) {
                    reset()
                    throw FsException.Timeout(on, e)
                }
                reset()
                try {
                    share().block()
                } catch (e2: SMBApiException) {
                    throw e2.translate(on)
                } catch (e2: FsException) {
                    throw e2
                } catch (e2: Exception) {
                    if (e2.isTimeout()) {
                        reset()
                        throw FsException.Timeout(on, e2)
                    }
                    throw FsException.Other(on, e2)
                }
            }
        }

    private fun SMBApiException.translate(path: FsPath): FsException = when (status) {
        NtStatus.STATUS_OBJECT_NAME_NOT_FOUND,
        NtStatus.STATUS_OBJECT_PATH_NOT_FOUND,
        -> FsException.NotFound(path, this)

        NtStatus.STATUS_ACCESS_DENIED -> FsException.AccessDenied(path, this)
        else -> FsException.Other(path, this)
    }

    override suspend fun stat(path: FsPath): FsStat = onShare(path) {
        val info = getFileInformation(smbPath(path), FileAllInformation::class.java)
        FsStat(
            path = path,
            isDirectory = info.standardInformation.isDirectory,
            size = info.standardInformation.endOfFile,
            mtimeMillis = info.basicInformation.lastWriteTime.toEpochMillis(),
            fileId = info.internalInformation.indexNumber.toString(),
        )
    }

    override suspend fun list(path: FsPath): List<FsStat> = onShare(path) {
        listFresh(smbPath(path))
            .filter { it.fileName != "." && it.fileName != ".." }
            .map { entry ->
                FsStat(
                    path = path.child(entry.fileName),
                    // smbj exposes the directory-entry attributes as the raw 32-bit mask, not a set.
                    isDirectory = entry.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L,
                    size = entry.endOfFile,
                    mtimeMillis = entry.lastWriteTime.toEpochMillis(),
                    fileId = entry.fileId.toString(),
                )
            }
            .sortedWith(compareBy({ !it.isDirectory }, { it.path.name.lowercase() }))
    }

    /**
     * Lists a directory by opening a handle and querying it, the same call the non-leased branch
     * of [DiskShare.list] makes, instead of [DiskShare.list] itself.
     *
     * smbj 0.15 routes list() through a client-side directory-lease cache when the server
     * negotiates directory leasing (Samba 4.22 does). That cache is not invalidated by our own
     * writes: a folder pasted or created through this class did not appear when the listing was
     * fetched again. A direct query always asks the server.
     */
    private fun DiskShare.listFresh(remote: String): List<FileIdBothDirectoryInformation> {
        val dir = openDirectory(
            remote,
            setOf(AccessMask.FILE_LIST_DIRECTORY, AccessMask.FILE_READ_ATTRIBUTES, AccessMask.FILE_READ_EA),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null,
        )
        try {
            return dir.list(FileIdBothDirectoryInformation::class.java, "*")
        } finally {
            dir.closeSilently()
        }
    }

    override suspend fun openRead(path: FsPath, offset: Long): InputStream = onShare(path) {
        val file = openFile(
            smbPath(path),
            setOf(AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null,
        )
        val stream = file.inputStream
        try {
            var left = offset
            while (left > 0) {
                val skipped = stream.skip(left)
                if (skipped <= 0) break
                left -= skipped
            }
        } catch (e: Exception) {
            // Do not leak the SMB handle when positioning fails.
            runCatching { file.close() }
            throw e
        }
        ClosingInputStream(file, stream)
    }

    override suspend fun openWrite(path: FsPath, mode: WriteMode): OutputStream = onShare(path) {
        val disposition = when (mode) {
            WriteMode.Truncate -> SMB2CreateDisposition.FILE_OVERWRITE_IF
            WriteMode.Append -> SMB2CreateDisposition.FILE_OPEN_IF
            is WriteMode.Resume -> SMB2CreateDisposition.FILE_OPEN
        }
        if (mode is WriteMode.Resume) {
            val size = getFileInformation(smbPath(path), FileStandardInformation::class.java).endOfFile
            if (size < mode.offset) {
                throw FsException.Other(
                    path,
                    IOException("cannot resume at ${mode.offset}: the file is only $size bytes"),
                )
            }
        }
        val handle = openFile(
            smbPath(path),
            setOf(AccessMask.GENERIC_WRITE, AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            disposition,
            null,
        )
        when (mode) {
            WriteMode.Truncate -> ClosingOutputStream(handle, handle.getOutputStream(false))
            WriteMode.Append -> ClosingOutputStream(handle, handle.getOutputStream(true))
            is WriteMode.Resume -> OffsetOutputStream(handle, mode.offset)
        }
    }

    override suspend fun createDirectory(path: FsPath): Unit = onShare(path) {
        // SMB has no mkdir -p: every missing level is created on its own.
        for (depth in 1..path.segments.size) {
            val prefix = FsPath(path.segments.take(depth))
            if (!folderExists(smbPath(prefix))) mkdir(smbPath(prefix))
        }
    }

    override suspend fun delete(path: FsPath, recursive: Boolean): Unit = onShare(path) {
        val remote = smbPath(path)
        if (folderExists(remote)) {
            if (recursive) deleteTree(remote) else rmdir(remote, false)
        } else {
            rm(remote)
        }
    }

    /**
     * Deletes a directory tree without smbj's rmdir(path, true). That one enumerates through
     * [DiskShare.list], whose directory-lease cache keeps a handle on the folder open and can
     * serve a listing from before our own deletes: the top folder was left behind, and retrying
     * failed on a stale "not empty". Here every level is listed directly, its files removed, its
     * subfolders recursed into, and the folder itself removed last.
     */
    private fun DiskShare.deleteTree(remote: String) {
        for (entry in listFresh(remote)) {
            if (entry.fileName == "." || entry.fileName == "..") continue
            val child = remote + "\\" + entry.fileName
            if (entry.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L) {
                deleteTree(child)
            } else {
                rm(child)
            }
        }
        rmdir(remote, false)
    }

    override suspend fun rename(from: FsPath, to: FsPath, replace: Boolean): Unit = onShare(from) {
        // smbj 0.15 exposes no rename on the share: it is an operation on an open handle
        // (FileRenameInformation), so the source is opened with DELETE access first. This is still
        // a server-side rename, not a copy-then-delete, so it stays atomic within the directory —
        // which is what committing a ".part" transfer relies on.
        val src = smbPath(from)
        val handle = try {
            openFile(
                src,
                setOf(AccessMask.DELETE, AccessMask.GENERIC_READ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Directories often refuse GENERIC_READ: a rename only needs DELETE access.
            openFile(
                src,
                setOf(AccessMask.DELETE),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null,
            )
        }
        try {
            handle.rename(smbPath(to), replace)
        } finally {
            // Wait for the close: a closeNoWait here raced with a following stat/setMtime/rename.
            handle.close()
        }
    }

    override suspend fun setMtime(path: FsPath, mtimeMillis: Long): Unit = onShare(path) {
        // SMB has no "set the mtime" call, only "replace the whole basic-information record", so
        // every other field is read first and passed back unchanged.
        val current = getFileInformation(smbPath(path), FileBasicInformation::class.java)
        setFileInformation(
            smbPath(path),
            FileBasicInformation(
                current.creationTime,
                current.lastAccessTime,
                FileTime.ofEpochMillis(mtimeMillis),
                current.changeTime,
                current.fileAttributes,
            ),
        )
    }

    override fun close() = reset()
}

/**
 * Writes at an absolute offset, which is how a resumed transfer continues a file.
 *
 * smbj's own FileOutputStream only starts at 0 (or at the end, for append), but `File.write` takes
 * an offset, so the bookkeeping is ours. The handle is closed synchronously (close(), not
 * closeNoWait()): a close still in flight raced with the setMtime/rename/stat that followed.
 */
/**
 * smbj's file streams do not own the SMB handle: FileInputStream.close() only drops its buffer
 * and FileOutputStream.close() just flushes, leaving the handle open on the server until the
 * whole session ends. That kept a copied file from being deleted (the delete stayed pending)
 * and its write time unfinalised until the app was killed. Closing the stream must close the
 * handle, as [OffsetOutputStream] already did.
 */
private class ClosingInputStream(private val handle: File, stream: InputStream) : FilterInputStream(stream) {
    override fun close() {
        try {
            super.close()
        } finally {
            handle.close()
        }
    }
}

private class ClosingOutputStream(private val handle: File, stream: OutputStream) : FilterOutputStream(stream) {
    override fun close() {
        try {
            super.close()
        } finally {
            handle.close()
        }
    }
}

private class OffsetOutputStream(private val file: File, start: Long) : OutputStream() {

    private var position = start
    private var closed = false

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        var done = 0
        while (done < len) {
            val written = file.write(b, position + done, off + done, len - done)
            if (written <= 0L) throw IOException("short write at ${position + done}")
            done += written.toInt()
        }
        position += len
    }

    override fun close() {
        if (closed) return
        closed = true
        file.close()
    }
}
