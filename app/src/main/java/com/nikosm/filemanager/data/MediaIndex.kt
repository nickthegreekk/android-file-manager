package com.nikosm.filemanager.data
import com.nikosm.filemanager.i18n.Tr

import android.content.Context
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import com.nikosm.filemanager.fs.FsPath

enum class MediaKind(val label: String) {
    VIDEO(Tr.t("Videos")),
    IMAGE(Tr.t("Photos")),
    AUDIO(Tr.t("Music")),
}

data class MediaItem(
    val name: String,
    val size: Long,
    val dateMillis: Long,
    val bucket: String?,
    val durationMillis: Long?,
    val storageId: String,
    val path: FsPath,
)

/**
 * Device-wide media via MediaStore (what "all the videos/photos/music on the device" means to a
 * user — it already covers every folder, including Downloads and other apps' files).
 * Each item is mapped back to a storage id + FsPath so the existing viewer/player routes can open it.
 * Requires All-files access to see other apps' media (granted for the file-manager role).
 */
object MediaIndex {

    private fun locate(context: Context, data: String?): Pair<String, FsPath>? {
        if (data.isNullOrEmpty()) return null
        val primary = Environment.getExternalStorageDirectory().absolutePath
        if (data.startsWith("$primary/")) {
            return FsFactory.STORAGE_LOCAL to FsPath.of(data.removePrefix("$primary/"))
        }
        val manager = context.getSystemService(Context.STORAGE_SERVICE) as? StorageManager
        for (volume in manager?.storageVolumes.orEmpty()) {
            val dir = volume.directory?.absolutePath ?: continue
            val uuid = volume.uuid ?: continue
            if (data.startsWith("$dir/")) return "volume:$uuid" to FsPath.of(data.removePrefix("$dir/"))
        }
        return null
    }

    private fun uriFor(kind: MediaKind) = when (kind) {
        MediaKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        MediaKind.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        MediaKind.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
    }

    private fun selectionFor(kind: MediaKind): String? = when (kind) {
        MediaKind.AUDIO -> "${MediaStore.Audio.Media.IS_MUSIC} != 0"
        else -> null
    }

    /** Number of items and their total bytes, per kind — what the home tiles show. */
    fun counts(context: Context): Map<MediaKind, Pair<Int, Long>> =
        MediaKind.entries.associateWith { kind ->
            var count = 0
            var bytes = 0L
            context.contentResolver.query(
                uriFor(kind),
                arrayOf(MediaStore.MediaColumns.SIZE),
                selectionFor(kind),
                null,
                null,
            )?.use { c ->
                while (c.moveToNext()) {
                    count++
                    bytes += c.getLong(0)
                }
            }
            count to bytes
        }

    /**
     * Date the picture or video was taken. MediaStore reports DATE_TAKEN from the file's own
     * metadata; copied files keep the copy time in DATE_MODIFIED, so that is only the last resort.
     * When DATE_TAKEN is missing the file itself is read: EXIF for pictures, the video metadata
     * date for videos, and finally a date encoded in the file name (screenshots, messengers,
     * camera exports). Null when nothing reliable exists.
     */
    private fun captureDate(kind: MediaKind, data: String?, name: String): Long? {
        if (kind == MediaKind.IMAGE && data != null) exifDate(data)?.let { return it }
        if (kind == MediaKind.VIDEO && data != null) videoDate(data)?.let { return it }
        return MediaDates.fromName(name)
    }

    private fun exifDate(file: String): Long? = try {
        val exif = ExifInterface(file)
        val raw = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)?.trim()?.takeIf { it.isNotEmpty() }
            ?: exif.getAttribute(ExifInterface.TAG_DATETIME)?.trim()?.takeIf { it.isNotEmpty() }
        raw?.let { MediaDates.fromExif(it) }
    } catch (e: Exception) {
        null
    }

    private fun videoDate(file: String): Long? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(file)
            mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DATE)?.let { MediaDates.fromVideoTag(it) }
        } catch (e: Exception) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    fun list(context: Context, kind: MediaKind): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        val columns = mutableListOf(
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATA,
            MediaStore.MediaColumns.BUCKET_DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_TAKEN,
        )
        if (kind != MediaKind.IMAGE) columns += MediaStore.MediaColumns.DURATION
        val sort = "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
        context.contentResolver.query(uriFor(kind), columns.toTypedArray(), selectionFor(kind), null, sort)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val data = c.getString(3)
                val located = locate(context, data) ?: continue
                val modifiedMillis = c.getLong(2) * 1000L
                val taken = c.getLong(5)
                val dated = when {
                    taken > 0L -> taken
                    kind != MediaKind.AUDIO -> captureDate(kind, data, name) ?: modifiedMillis
                    else -> modifiedMillis
                }
                out += MediaItem(
                    name = name,
                    size = c.getLong(1),
                    dateMillis = dated,
                    bucket = c.getString(4),
                    durationMillis = if (kind != MediaKind.IMAGE) c.getLong(6) else null,
                    storageId = located.first,
                    path = located.second,
                )
            }
        }
        return out
    }
}
