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
    class Timeout(path: FsPath, cause: Throwable? = null) : FsException("connection timed out: $path", cause)
    class Unsupported(what: String, path: FsPath) : FsException("$what is not supported by ${path}'s backend")
    class Other(path: FsPath, cause: Throwable) :
        FsException("$path: ${cause.message ?: cause::class.simpleName}", cause)
}

/** True when this throwable or one of its causes is a socket or operation timeout. */
fun Throwable.isTimeout(): Boolean {
    var t: Throwable? = this
    var depth = 0
    while (t != null && depth < 16) {
        if (t is java.net.SocketTimeoutException || t is java.util.concurrent.TimeoutException) return true
        t = t.cause
        depth++
    }
    return false
}

/** How a write stream starts. */
sealed interface WriteMode {
    /** Create the file, or truncate it, then write from the beginning. */
    data object Truncate : WriteMode

    /** Create the file, or continue at its current end. */
    data object Append : WriteMode

    /**
     * Continue an existing file at [offset] bytes — a resumed transfer. Never truncates, and fails
     * if the file is missing or shorter than [offset]. This is what makes an interrupted copy
     * resumable: the `.part` file's size *is* the offset.
     */
    data class Resume(val offset: Long) : WriteMode
}

/**
 * One filesystem. Implemented by a local directory, by an SMB share, and later by a SAF tree and
 * SFTP/FTP servers.
 *
 * Every method may block; each backend hops to its own dispatcher internally, so any caller may
 * invoke them from any coroutine.
 *
 * The exception is the two stream factories: a returned [InputStream]/[OutputStream] belongs to the
 * caller, must be closed, and must be **used on an IO thread** — the backend is no longer dispatching
 * for it. On Android a socket read on the main thread throws NetworkOnMainThreadException, which is
 * exactly how the SMB backend's first device run failed. [readAllBytes]/[writeAllBytes] already hop
 * to IO, and so does the sync engine's copy loop.
 */
interface Fs {
    /** Short scheme used in logs and in the UI: "file", "smb", "sftp". */
    val scheme: String

    suspend fun stat(path: FsPath): FsStat

    /** Both files and directories, directories first, then case-insensitive by name. */
    suspend fun list(path: FsPath): List<FsStat>

    /** A stream starting at [offset] — the read half of a resumed transfer. */
    suspend fun openRead(path: FsPath, offset: Long = 0L): InputStream

    suspend fun openWrite(path: FsPath, mode: WriteMode = WriteMode.Truncate): OutputStream

    suspend fun createDirectory(path: FsPath)

    suspend fun delete(path: FsPath, recursive: Boolean = false)

    suspend fun rename(from: FsPath, to: FsPath, replace: Boolean = false)

    suspend fun setMtime(path: FsPath, mtimeMillis: Long)
}

/**
 * What a recursive listing found, and — just as important — what it could not read.
 *
 * A listing gap must never be mistaken for an empty directory: the sync engine treats any failure as
 * "do not delete anything on the strength of this run" (see SyncExecutor).
 */
data class WalkResult(val files: List<FsStat>, val failures: List<Failure>) {

    data class Failure(val path: FsPath, val error: FsException)

    val isComplete: Boolean get() = failures.isEmpty()
}

/**
 * Every file at or below [root], directories excluded, sorted by path for a stable order.
 *
 * Unreadable directories are reported in [WalkResult.failures] instead of aborting the walk, and
 * `CancellationException` still propagates — cancellation is not a filesystem error.
 */
suspend fun Fs.listRecursive(root: FsPath, skip: (FsStat) -> Boolean = { false }): WalkResult {
    val files = ArrayList<FsStat>()
    val failures = ArrayList<WalkResult.Failure>()
    val pending = ArrayDeque<FsPath>()
    pending.addLast(root)

    while (pending.isNotEmpty()) {
        val directory = pending.removeLast()
        var listed: List<FsStat>? = null
        try {
            listed = list(directory)
        } catch (e: FsException) {
            failures += WalkResult.Failure(directory, e)
        }
        val children = listed ?: continue
        for (child in children) {
            if (skip(child)) continue
            if (child.isDirectory) pending.addLast(child.path) else files += child
        }
    }
    return WalkResult(files.sortedBy { it.path.toString() }, failures)
}

suspend fun Fs.readAllBytes(path: FsPath): ByteArray = withContext(Dispatchers.IO) {
    openRead(path).use { it.readBytes() }
}

suspend fun Fs.writeAllBytes(path: FsPath, bytes: ByteArray): Unit = withContext(Dispatchers.IO) {
    openWrite(path, WriteMode.Truncate).use { it.write(bytes) }
}
