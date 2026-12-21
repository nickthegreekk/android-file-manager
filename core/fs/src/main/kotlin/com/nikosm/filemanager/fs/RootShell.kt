package com.nikosm.filemanager.fs

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Outcome of one root shell script run. */
data class ShellResult(val exit: Int, val out: ByteArray, val err: String)

/** Runs shell scripts as root. */
interface RootShell {
    /** Runs [script] as root to completion, collecting its stdout and stderr. */
    suspend fun exec(script: String): ShellResult

    /**
     * Starts [script] as root without waiting. The caller owns the process and its streams and
     * must destroy it; used where the data itself flows over the pipes (streaming read / write).
     */
    fun start(script: String): Process
}

/** Root via `su -c` (Magisk or any other su) — the only way an unprivileged app gets root. */
object SuRootShell : RootShell {
    override fun start(script: String): Process = ProcessBuilder("su", "-c", script).start()

    override suspend fun exec(script: String): ShellResult = withContext(Dispatchers.IO) {
        val process = try {
            start(script)
        } catch (e: IOException) {
            return@withContext ShellResult(127, ByteArray(0), "su not available: ${e.message ?: e::class.simpleName}")
        }
        val err = ByteArrayOutputStream()
        val errReader = Thread {
            try {
                process.errorStream.use { it.copyTo(err) }
            } catch (e: IOException) {
                // the process closed the pipe first; nothing more to collect
            }
        }
        errReader.isDaemon = true
        errReader.start()
        val out = try {
            process.inputStream.use { it.readBytes() }
        } catch (e: IOException) {
            ByteArray(0)
        }
        val exit = try {
            process.waitFor()
        } catch (e: InterruptedException) {
            process.destroy()
            throw e
        }
        try {
            errReader.join(2000)
        } catch (e: InterruptedException) {
            throw e
        }
        ShellResult(exit, out, err.toByteArray().toString(Charsets.UTF_8).trim())
    }
}
