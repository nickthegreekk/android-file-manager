package com.nikosm.filemanager.sftp

import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsException
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.fs.isTimeout
import com.nikosm.filemanager.fs.FsStat
import com.nikosm.filemanager.fs.WriteMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.RenameFlags
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPException
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.security.PublicKey
import java.security.Security
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * An SFTP server as an [Fs], over sshj.
 *
 * Paths are **absolute on the server**: an [FsPath] of `a/b` is `/a/b` there. (SMB paths are relative
 * to their share root; the protocols genuinely differ, and pretending otherwise would make one
 * root mean two different things.)
 *
 * One SSH connection and one SFTP channel per instance, opened on first use and reused. All calls
 * run on [Dispatchers.IO]; every sshj error is translated to an [FsException].
 *
 * Known gaps, deliberately:
 * - Host keys go through [hostKeys] with **no default**: the app passes a trust-on-first-use pinner
 *   ([com.nikosm.filemanager.data.PinnedHostKeys]); only tests pass [HostKeyTrust.Promiscuous].
 * - SFTP v3 timestamps are whole seconds, so [setMtime] rounds down and [FsStat.mtimeMillis] is a
 *   multiple of 1000. That is one of the differences the sync engine's 2 s mtime slack exists for.
 * - sshj's `rename` is POSIX rename and overwrites, while SFTP v3 has no "replace" flag. So
 *   `rename(..., replace = false)` checks the target first and refuses; a race window remains that
 *   no v3 server can close.
 */
/** TCP connect timeout and socket read timeout (ms) for every SFTP connection. */
private const val CONNECT_TIMEOUT_MS = 15_000
private const val IO_TIMEOUT_MS = 30_000

class SftpFs(
    private val target: SftpTarget,
    private val String: String,
    private val hostKeys: HostKeyTrust,
    private val keyPem: String? = null,
) : Fs, Closeable {

    override val scheme: String = "sftp"

    private val lock = Any()
    private var ssh: SSHClient? = null
    private var sftp: SFTPClient? = null

    private fun client(): SFTPClient = synchronized(lock) {
        sftp ?: run {
            ensureBundledBouncyCastle()
            val newSsh = SSHClient()
            newSsh.connectTimeout = CONNECT_TIMEOUT_MS
            newSsh.timeout = IO_TIMEOUT_MS
            var keyRejected = false
            try {
                newSsh.addHostKeyVerifier(object : HostKeyVerifier {
                    override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
                        val ok = hostKeys.verify(hostname, port, key)
                        if (!ok) keyRejected = true
                        return ok
                    }

                    override fun findExistingAlgorithms(hostname: String, port: Int): List<String> = emptyList()
                })
                newSsh.connect(target.host, target.port)
                if (keyPem != null) {
                    val tmp = java.io.File.createTempFile("sftpkey", ".pem")
                    try {
                        // Restrict the key file before the key is written into it.
                        tmp.setReadable(false, false)
                        tmp.setReadable(true, true)
                        tmp.writeText(keyPem)
                        val provider = newSsh.loadKeys(tmp.absolutePath)
                        newSsh.authPublickey(target.username, provider)
                    } finally {
                        tmp.delete()
                    }
                } else {
                    newSsh.authPassword(target.username, String)
                }
                val channel = newSsh.newSFTPClient()
                ssh = newSsh
                channel.also { sftp = it }
            } catch (e: Exception) {
                runCatching { newSsh.close() }
                throw when {
                    keyRejected -> FsException.Other(FsPath.Root, HostKeyChangedException(e))
                    e is SFTPException -> e.translate(FsPath.Root)
                    e.isTimeout() -> FsException.Timeout(FsPath.Root, e)
                    else -> FsException.Other(FsPath.Root, e)
                }
            }
        }
    }

    private fun remote(path: FsPath): String = "/" + path.segments.joinToString("/")

    private fun reset() {
        synchronized(lock) {
            runCatching { sftp?.close() }
            runCatching { ssh?.close() }
            sftp = null
            ssh = null
        }
    }

    /**
     * A dead SSH transport (Wi-Fi change, sleep, idle timeout) never recovers on its own, so on a
     * non-SFTP failure drop the cached client and retry once on a fresh connection. SFTP status
     * codes (NO_SUCH_FILE, PERMISSION_DENIED, …) are real results and are never retried.
     */
    private suspend fun <T> onSftp(on: FsPath, block: SFTPClient.() -> T): T = withContext(Dispatchers.IO) {
        try {
            client().block()
        } catch (e: SFTPException) {
            throw e.translate(on)
        } catch (e: FsException) {
            throw e
        } catch (e: Exception) {
            // A timeout means the server is not answering: report it at once (a retry would only
            // double the wait). The client is dropped anyway — after a timeout the transport can
            // be half-dead, and the next attempt (Retry) should open a fresh connection.
            // Other transport failures get one fresh connection.
            if (e.isTimeout()) {
                reset()
                throw FsException.Timeout(on, e)
            }
            reset()
            try {
                client().block()
            } catch (e2: SFTPException) {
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

    private fun SFTPException.translate(path: FsPath): FsException = when (statusCode) {
        Response.StatusCode.NO_SUCH_FILE, Response.StatusCode.NO_SUCH_PATH -> FsException.NotFound(path, this)
        Response.StatusCode.PERMISSION_DENIED -> FsException.AccessDenied(path, this)
        else -> FsException.Other(path, this)
    }

    private suspend fun ensureDir(path: FsPath): Unit = onSftp(path) {
        for (depth in 1..path.segments.size) {
            val prefix = FsPath(path.segments.take(depth))
            if (statExistence(remote(prefix)) == null) mkdir(remote(prefix))
        }
    }

    override suspend fun stat(path: FsPath): FsStat = onSftp(path) {
        val attributes = stat(remote(path))
        FsStat(
            path = path,
            isDirectory = attributes.type == FileMode.Type.DIRECTORY,
            size = attributes.size,
            mtimeMillis = attributes.mtime * 1000L,
        )
    }

    override suspend fun list(path: FsPath): List<FsStat> = onSftp(path) {
        ls(remote(path))
            .filter { it.name != "." && it.name != ".." }
            .map { entry ->
                FsStat(
                    path = path.child(entry.name),
                    isDirectory = entry.isDirectory,
                    size = entry.attributes.size,
                    mtimeMillis = entry.attributes.mtime * 1000L,
                )
            }
            .sortedWith(compareBy({ !it.isDirectory }, { it.path.name.lowercase() }))
    }

    override suspend fun openRead(path: FsPath, offset: Long): InputStream = onSftp(path) {
        SftpInputStream(open(remote(path), setOf(OpenMode.READ)), offset)
    }

    override suspend fun openWrite(path: FsPath, mode: WriteMode): OutputStream {
        val parent = path.parent
        if (parent != null && !parent.isRoot) ensureDir(parent)
        return onSftp(path) {
            val openModes = when (mode) {
                WriteMode.Truncate -> setOf(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC)
                WriteMode.Append -> setOf(OpenMode.WRITE, OpenMode.CREAT)
                is WriteMode.Resume -> setOf(OpenMode.WRITE)
            }
            val file = open(remote(path), openModes)
            when (mode) {
                WriteMode.Truncate -> SftpOutputStream(file, 0L)
                WriteMode.Append -> SftpOutputStream(file, file.length())
                is WriteMode.Resume -> {
                    val length = file.length()
                    if (length < mode.offset) {
                        file.close()
                        throw FsException.Other(
                            path,
                            IOException("cannot resume at ${mode.offset}: the file is only $length bytes"),
                        )
                    }
                    SftpOutputStream(file, mode.offset)
                }
            }
        }
    }

    override suspend fun createDirectory(path: FsPath): Unit = ensureDir(path)

    override suspend fun delete(path: FsPath, recursive: Boolean): Unit = onSftp(path) {
        val attributes = statExistence(remote(path)) ?: throw FsException.NotFound(path)
        if (attributes.type == FileMode.Type.DIRECTORY) {
            if (recursive) rmdirs(remote(path)) else rmdir(remote(path))
        } else {
            rm(remote(path))
        }
    }

    override suspend fun rename(from: FsPath, to: FsPath, replace: Boolean): Unit = onSftp(from) {
        if (!replace && statExistence(remote(to)) != null) {
            throw FsException.Other(to, IOException("$to already exists"))
        }
        // The OVERWRITE flag is what lets a server replace the target; without it some (Apache
        // MINA) fail instead of doing bare POSIX overwrite.
        if (replace) {
            rename(remote(from), remote(to), setOf(RenameFlags.OVERWRITE))
        } else {
            rename(remote(from), remote(to))
        }
    }

    override suspend fun setMtime(path: FsPath, mtimeMillis: Long): Unit = onSftp(path) {
        val attributes = stat(remote(path))
        setattr(
            remote(path),
            FileAttributes.Builder()
                .withAtimeMtime(attributes.atime, mtimeMillis / 1000L)
                .build(),
        )
    }

    override fun close() = reset()
}

/** Reads from an absolute offset; sshj's own stream only starts at 0. */
private class SftpInputStream(private val file: RemoteFile, start: Long) : InputStream() {

    private var position = start
    private var closed = false

    override fun read(): Int {
        val one = ByteArray(1)
        val n = read(one, 0, 1)
        return if (n <= 0) -1 else one[0].toInt() and 0xFF
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (closed) throw IOException("stream closed")
        if (len == 0) return 0
        val n = file.read(position, b, off, len)
        if (n <= 0) return -1
        position += n
        return n
    }

    override fun close() {
        if (closed) return
        closed = true
        file.close()
    }
}

/** Writes at an absolute offset — the write half of a resumed transfer. */
private class SftpOutputStream(private val file: RemoteFile, start: Long) : OutputStream() {

    private var position = start
    private var closed = false

    override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

    override fun write(b: ByteArray, off: Int, len: Int) {
        if (closed) throw IOException("stream closed")
        if (len == 0) return
        file.write(position, b, off, len)
        position += len
    }

    override fun close() {
        if (closed) return
        closed = true
        file.close()
    }
}

/**
 * Android registers its own stripped Bouncy Castle provider under the name "BC" (no X25519),
 * and sshj only adds its Bouncy Castle when that name is free — so curve25519-sha256 (the KEX
 * every modern OpenSSH prefers) fails with "no such algorithm: X25519 for provider BC". Replace
 * the "BC" provider with the bundled bcprov, which has X25519. Harmless on a desktop JVM.
 */
internal fun ensureBundledBouncyCastle() {
    try {
        val existing = Security.getProvider("BC")
        if (existing != null && existing !is BouncyCastleProvider) {
            Security.removeProvider("BC")
        }
        if (Security.getProvider("BC") == null) {
            Security.insertProviderAt(BouncyCastleProvider(), 1)
        }
    } catch (t: Throwable) {
        // provider setup must never break SFTP
    }
}
