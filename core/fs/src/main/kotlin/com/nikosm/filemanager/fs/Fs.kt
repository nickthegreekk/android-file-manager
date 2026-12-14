package com.nikosm.filemanager.fs

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

/** What one backend knows about one path. */
data class FsStat(
    val path: FsPath,
    val isDirectory: Boolean,
    val size: Long,
    val mtimeMillis: Long,
    /**
     * A backend-supplied stable id, when there is one: the inode ("dev=...,ino=...") on a Linux
     * filesystem, the SMB2 index number on a share. The sync engine uses it to tell a rename from a
     * delete plus a create, so it is a hint and never a key.
     */
    val fileId: String? = null,
)

sealed class FsException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class NotFound(path: FsPath, cause: Throwable? = null) : FsException("no such file: $path", cause)
    class AccessDenied(path: FsPath, cause: Throwable? = null) : FsException("access denied: $path", cause)
    class Unsupported(what: String, path: FsPath) : FsException("$what is not supported by ${path}'s backend")
    class Other(path: FsPath, cause: Throwable) :
        FsException("$path: ${cause.message ?: cause::class.simpleName}", cause)
}

/**
 * One filesystem. Implemented by a local directory, by an SMB share, and later by a SAF tree.
 *
 * Everything above this interface (browsers, viewers, the sync engine) is written once. Every
 * method may block; the backend hops to its own dispatcher internally, so any caller may invoke
 * them from any coroutine.
 *
 * The exception is the two stream factories: a returned [InputStream]/[OutputStream] belongs to the
 * caller, must be closed, and must be **used on an IO thread** — the backend is no longer dispatching
 * for it. On Android a socket read on the main thread throws NetworkOnMainThreadException, which is
 * exactly how the SMB backend's first device run failed. [readAllBytes]/[writeAllBytes] already hop
 * to IO, so whole-file work from any dispatcher is safe.
 */
interface Fs {
    /** Short scheme used in logs and in the UI: "file", "smb", "saf". */
    val scheme: String

    suspend fun stat(path: FsPath): FsStat

    /** Both files and directories, directories first, then case-insensitive by name. */
    suspend fun list(path: FsPath): List<FsStat>

    /** A stream starting at [offset] — the resume point for interrupted transfers. */
    suspend fun openRead(path: FsPath, offset: Long = 0L): InputStream

    suspend fun openWrite(path: FsPath, append: Boolean = false): OutputStream

    suspend fun createDirectory(path: FsPath)

    suspend fun delete(path: FsPath, recursive: Boolean = false)

    suspend fun rename(from: FsPath, to: FsPath, replace: Boolean = false)

    suspend fun setMtime(path: FsPath, mtimeMillis: Long)
}

suspend fun Fs.readAllBytes(path: FsPath): ByteArray = withContext(Dispatchers.IO) {
    openRead(path).use { it.readBytes() }
}

suspend fun Fs.writeAllBytes(path: FsPath, bytes: ByteArray): Unit = withContext(Dispatchers.IO) {
    openWrite(path).use { it.write(bytes) }
}
