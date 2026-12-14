package com.nikosm.filemanager.playback

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.io.InputStream

/**
 * Feeds media3 straight from an [Fs] — SMB or SFTP — with no HTTP bridge, no localhost port and no
 * local copy. That is what makes "watch a film from the NAS on the phone" work in a normal,
 * unrooted app: the player asks for bytes at an offset, [Fs.openRead] gives them, the decoders
 * never know the file is not on disk.
 *
 * Seeking is free: media3 closes the source and calls [open] again with a new `position`, which is
 * exactly the offset parameter [Fs.openRead] already has.
 *
 * media3 calls [open]/[read]/[close] on its own loader thread, never on the main thread, so the
 * `runBlocking` around the suspend [Fs] calls is safe here and only here. `isNetwork = true` lets
 * media3 size its read-ahead buffer for a socket instead of a disk.
 */
@OptIn(UnstableApi::class)
class FsDataSource(
    private val fs: Fs,
    private val path: FsPath,
) : BaseDataSource(/* isNetwork = */ true) {

    private var input: InputStream? = null
    private var remaining: Long = 0L
    private var uri: Uri? = null
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val stat = try {
            runBlocking { fs.stat(path) }
        } catch (e: Exception) {
            throw IOException("cannot stat $path", e)
        }
        val position = dataSpec.position
        if (position > stat.size) {
            throw DataSourceException(DataSourceException.POSITION_OUT_OF_RANGE)
        }
        val available = stat.size - position
        val length = if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(dataSpec.length, available) else available
        input = try {
            runBlocking { fs.openRead(path, position) }
        } catch (e: Exception) {
            throw IOException("cannot open $path at $position", e)
        }
        remaining = length
        uri = dataSpec.uri
        opened = true
        transferStarted(dataSpec)
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val want = minOf(length.toLong(), remaining).toInt()
        val n = input?.read(buffer, offset, want) ?: return C.RESULT_END_OF_INPUT
        if (n == C.RESULT_END_OF_INPUT) return C.RESULT_END_OF_INPUT
        if (n > 0) {
            remaining -= n
            bytesTransferred(n)
        }
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        try {
            input?.close()
        } catch (_: IOException) {
            // closing is best-effort; the read path already reported anything that mattered
        } finally {
            input = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }
}

/** Gives media3 a fresh [FsDataSource] for each open — the player reopens on every seek. */
@OptIn(UnstableApi::class)
class FsDataSourceFactory(
    private val fs: Fs,
    private val path: FsPath,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = FsDataSource(fs, path)
}
