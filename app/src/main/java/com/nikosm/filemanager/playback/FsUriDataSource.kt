package com.nikosm.filemanager.playback

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.io.InputStream

/**
 * Resolves an [fsMediaUri] to `(storageId, FsPath)` and streams from the matching [Fs] — the
 * MediaSessionService's player builds sources from MediaItems, so the DataSource has to resolve the
 * URI itself (unlike FsDataSource, which is handed an Fs and a path).
 */
@OptIn(UnstableApi::class)
class FsUriDataSourceFactory(context: Context) : DataSource.Factory {
    private val appContext = context.applicationContext
    override fun createDataSource(): DataSource = FsUriDataSource(appContext)
}

@OptIn(UnstableApi::class)
private class FsUriDataSource(private val context: Context) : BaseDataSource(/* isNetwork = */ true) {

    private var input: InputStream? = null
    private var remaining: Long = 0L
    private var uri: Uri? = null
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        val (storageId, path) = parseFsMediaUri(dataSpec.uri)
            ?: throw IOException("Not a files URI: ${dataSpec.uri}")
        val fs = FsFactory.resolve(context, AppStore(context), storageId)
            ?: throw IOException("Storage not available: $storageId")
        val stat = try {
            runBlocking { fs.stat(path) }
        } catch (e: Exception) {
            throw IOException("cannot stat $path", e)
        }
        val position = dataSpec.position
        if (position > stat.size) throw DataSourceException(DataSourceException.POSITION_OUT_OF_RANGE)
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
        } finally {
            input = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }
}
