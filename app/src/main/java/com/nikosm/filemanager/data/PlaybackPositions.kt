package com.nikosm.filemanager.data

import android.content.Context
import com.nikosm.filemanager.fs.FsPath
import java.util.Locale

/**
 * Remembered playback position per media file (keyed by storageId + FsPath), so reopening a video
 * or track continues where it stopped and the lists can show a "Resume mm:ss" marker.
 * Positions under 15 s or within 30 s of the end are not remembered (not worth resuming).
 */
object PlaybackPositions {

    private const val FILE = "playback_positions"
    const val MIN_SAVE_MS = 15_000L
    private const val END_MARGIN_MS = 30_000L

    private fun key(storageId: String, path: FsPath): String = storageId + "|" + path.toString()

    fun get(context: Context, storageId: String, path: FsPath): Long =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getLong(key(storageId, path), 0L)

    fun save(context: Context, storageId: String, path: FsPath, positionMs: Long, durationMs: Long) {
        val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val k = key(storageId, path)
        if (positionMs < MIN_SAVE_MS || (durationMs > 0 && positionMs > durationMs - END_MARGIN_MS)) {
            prefs.edit().remove(k).apply()
        } else {
            prefs.edit().putLong(k, positionMs).apply()
        }
    }

    fun clear(context: Context, storageId: String, path: FsPath) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit().remove(key(storageId, path)).apply()
    }

    /** "Resume 12:34" when there is a position worth resuming, else null. */
    fun label(context: Context, storageId: String, path: FsPath): String? {
        val pos = get(context, storageId, path)
        if (pos < MIN_SAVE_MS) return null
        val totalSeconds = pos / 1000
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        val time = if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s) else String.format(Locale.US, "%d:%02d", m, s)
        return "Resume $time"
    }
}
