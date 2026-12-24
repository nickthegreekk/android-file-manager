package com.nikosm.filemanager.fs

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * The real filesystem through a root shell (su): the literal "/" that Android's SELinux policy
 * denies an app, /data and the rest, read and written as root where the filesystem allows it (a
 * read-only system partition still answers "Read-only file system" to a write). Each call runs a
 * small shell script, so it relies on the device's toybox (stat, tail, truncate, rm, mv, touch).
 */
class RootFs(private val shell: RootShell) : Fs {
    override val scheme = "root"

    private fun absolute(path: FsPath): String = "/" + path.segments.joinToString("/")

    private fun quote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun parentOf(abs: String): String = if (abs.lastIndexOf('/') <= 0) "/" else abs.substringBeforeLast('/')

    private fun start(path: FsPath, script: String): Process = try {
        shell.start(script)
    } catch (e: IOException) {
        throw FsException.Other(path, IOException("root shell not available: ${e.message ?: e::class.simpleName}", e))
    }

    private suspend fun run(path: FsPath, script: String): ShellResult {
        val r = shell.exec(script)
        if (r.exit != 0) throw rootError(path, r.exit, r.err)
        return r
    }

    override suspend fun stat(path: FsPath): FsStat = withContext(Dispatchers.IO) {
        val p = quote(absolute(path))
        val script = "if [ ! -e $p ] && [ ! -L $p ]; then echo \"No such file or directory\" >&2; exit 44; fi\n" +
            "if [ -d $p ]; then t=d; else t=f; fi\n" +
            "s=\$(stat -L -c '%s|%Y|%i' -- $p 2>/dev/null) || { echo \"stat failed\" >&2; exit 45; }\n" +
            "printf '%s|%s' \"\$t\" \"\$s\""
        val r = run(path, script)
        val parts = r.out.toString(Charsets.UTF_8).trimEnd('\n').split('|', limit = 4)
        if (parts.size < 4) throw FsException.Other(path, IOException("unexpected stat output"))
        FsStat(
            path = path,
            isDirectory = parts[0] == "d",
            size = parts[1].toLongOrNull() ?: 0L,
            mtimeMillis = (parts[2].toLongOrNull() ?: 0L) * 1000,
            fileId = "ino=" + parts[3],
        )
    }

    override suspend fun list(path: FsPath): List<FsStat> = withContext(Dispatchers.IO) {
        val p = quote(absolute(path))
        val script = """
            cd $p 2>/dev/null || { echo "No such file or directory" >&2; exit 44; }
            for f in * .*; do
              case "${'$'}f" in .|..) continue;; esac
              [ -e "${'$'}f" ] || [ -L "${'$'}f" ] || continue
              if [ -d "${'$'}f" ]; then t=d; else t=f; fi
              s=${'$'}(stat -L -c '%s|%Y|%i' -- "${'$'}f" 2>/dev/null) || continue
              printf '%s|%s|%s\0' "${'$'}t" "${'$'}s" "${'$'}f"
            done
        """.trimIndent()
        val r = run(path, script)
        val out = ArrayList<FsStat>()
        for (record in r.out.toString(Charsets.UTF_8).split('\u0000')) {
            if (record.isEmpty()) continue
            val parts = record.split('|', limit = 5)
            if (parts.size < 5) continue
            out += FsStat(
                path = path.child(parts[4]),
                isDirectory = parts[0] == "d",
                size = parts[1].toLongOrNull() ?: 0L,
                mtimeMillis = (parts[2].toLongOrNull() ?: 0L) * 1000,
                fileId = "ino=" + parts[3],
            )
        }
        out.sortedWith(compareBy({ !it.isDirectory }, { it.path.name.lowercase() }))
    }

    override suspend fun openRead(path: FsPath, offset: Long): InputStream = withContext(Dispatchers.IO) {
        val p = quote(absolute(path))
        val script = if (offset > 0) "exec tail -c +${offset + 1} $p" else "exec cat $p"
        RootInputStream(path, start(path, script))
    }

    override suspend fun openWrite(path: FsPath, mode: WriteMode): OutputStream = withContext(Dispatchers.IO) {
        val abs = absolute(path)
        val p = quote(abs)
        val dir = quote(parentOf(abs))
        val script = when (mode) {
            WriteMode.Truncate -> "mkdir -p $dir || exit 1\nexec cat > $p"
            WriteMode.Append -> "mkdir -p $dir || exit 1\nexec cat >> $p"
            is WriteMode.Resume -> {
                val off = mode.offset
                "if [ ! -f $p ]; then echo \"no such file: $abs\" >&2; exit 46; fi\n" +
                    "sz=\$(stat -c %s -- $p) || exit 46\n" +
                    "if [ \"\$sz\" -lt $off ]; then echo \"cannot resume at $off: the file is only \$sz bytes\" >&2; exit 47; fi\n" +
                    "if [ \"\$sz\" -gt $off ]; then truncate -s $off $p || exit 48; fi\n" +
                    "exec cat >> $p"
            }
        }
        RootOutputStream(path, start(path, script))
    }

    override suspend fun createDirectory(path: FsPath) {
        withContext(Dispatchers.IO) { run(path, "mkdir -p ${quote(absolute(path))}") }
    }

    override suspend fun delete(path: FsPath, recursive: Boolean) {
        withContext(Dispatchers.IO) {
            val p = quote(absolute(path))
            val script = if (recursive) {
                "if [ ! -e $p ] && [ ! -L $p ]; then echo \"No such file or directory\" >&2; exit 44; fi\nrm -rf $p"
            } else {
                "if [ -d $p ] && [ ! -L $p ]; then rmdir $p; else rm $p; fi"
            }
            run(path, script)
        }
    }

    override suspend fun rename(from: FsPath, to: FsPath, replace: Boolean) {
        withContext(Dispatchers.IO) {
            val f = quote(absolute(from))
            val toAbs = absolute(to)
            val t = quote(toAbs)
            val dir = quote(parentOf(toAbs))
            val script = "mkdir -p $dir || exit 1\n" +
                if (replace) "mv -f $f $t"
                else "if [ -e $t ] || [ -L $t ]; then echo \"File exists: $toAbs\" >&2; exit 49; fi\nmv -f $f $t"
            run(from, script)
        }
    }

    override suspend fun setMtime(path: FsPath, mtimeMillis: Long) {
        withContext(Dispatchers.IO) {
            run(path, "touch -d @${mtimeMillis / 1000} ${quote(absolute(path))}")
        }
    }
}

/** Maps a failed root script (or stream) to the matching [FsException]. */
private fun rootError(path: FsPath, exit: Int, errText: String): FsException {
    val msg = errText.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "root command failed (exit $exit)"
    val lower = msg.lowercase()
    return when {
        lower.contains("no such file") || lower.contains("not a directory") -> FsException.NotFound(path)
        lower.contains("permission denied") -> FsException.AccessDenied(path)
        else -> FsException.Other(path, IOException(msg))
    }
}

/** stdout of a root process as a stream; a failed exit surfaces as an [FsException] at EOF. */
private class RootInputStream(private val path: FsPath, private val process: Process) : InputStream() {
    private val input = BufferedInputStream(process.inputStream, 64 * 1024)
    private val err = ByteArrayOutputStream()
    private val errReader = Thread {
        try {
            process.errorStream.use { it.copyTo(err) }
        } catch (e: IOException) {
        }
    }.apply { isDaemon = true; start() }
    private var finished = false

    override fun read(): Int {
        val b = input.read()
        if (b < 0) finish()
        return b
    }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        val n = input.read(b, off, len)
        if (n < 0) finish()
        return n
    }

    override fun available(): Int = input.available()

    private fun finish() {
        if (finished) return
        finished = true
        try {
            errReader.join(1000)
        } catch (e: InterruptedException) {
        }
        val exit = try {
            process.waitFor()
        } catch (e: InterruptedException) {
            -1
        }
        if (exit != 0) throw rootError(path, exit, err.toByteArray().toString(Charsets.UTF_8))
    }

    override fun close() {
        try {
            input.close()
        } catch (e: IOException) {
        }
        if (!finished) {
            // Closed before EOF (only the first bytes were wanted): stop the reader.
            finished = true
            if (process.isAlive) {
                process.destroy()
                // Reap the child: returning before it is gone could race the next su command.
                try {
                    process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS)
                } catch (e: InterruptedException) {
                }
            }
        }
        try {
            process.errorStream.close()
        } catch (e: IOException) {
        }
    }
}

/** stdin of a root process as a stream; close() waits and fails if the script failed. */
private class RootOutputStream(private val path: FsPath, private val process: Process) : OutputStream() {
    private val sink = process.outputStream
    private val err = ByteArrayOutputStream()
    private val errReader = Thread {
        try {
            process.errorStream.use { it.copyTo(err) }
        } catch (e: IOException) {
        }
    }.apply { isDaemon = true; start() }
    private var closed = false

    override fun write(b: Int) {
        sink.write(b)
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        sink.write(b, off, len)
    }

    override fun flush() {
        sink.flush()
    }

    override fun close() {
        if (closed) return
        closed = true
        try {
            sink.close()
        } catch (e: IOException) {
        }
        try {
            errReader.join(2000)
        } catch (e: InterruptedException) {
        }
        val exit = try {
            process.waitFor()
        } catch (e: InterruptedException) {
            -1
        }
        if (exit != 0) throw rootError(path, exit, err.toByteArray().toString(Charsets.UTF_8))
    }
}
