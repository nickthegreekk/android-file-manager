package com.nikosm.filemanager.data

import android.content.Context
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.i18n.Tr

/** Bucket a shared-storage file belongs to on the Storage analysis screen. */
enum class StorageCategory(val labelEn: String) {
    VIDEOS("Videos"),
    PHOTOS("Photos"),
    MUSIC("Music"),
    DOCUMENTS("Documents"),
    ARCHIVES("Archives"),
    APKS("APK files"),
    OTHER("Other");

    val label: String get() = Tr.t(labelEn)
}

data class StorageFile(
    val name: String,
    val size: Long,
    val storageId: String,
    val path: FsPath,
    val category: StorageCategory,
) {
    /** The folder shown under the name, e.g. "/Movies". */
    val folder: String
        get() = path.parent?.takeIf { !it.isRoot }?.let { p ->
            val text = p.toString()
            if (text.startsWith("/")) text else "/$text"
        } ?: "/"
}

data class StorageCategoryUsage(val category: StorageCategory, val bytes: Long, val count: Int)

data class StorageAnalysis(
    val usedBytes: Long,
    val totalBytes: Long,
    val freeBytes: Long,
    val systemUsedBytes: Long,
    val systemTotalBytes: Long,
    val categories: List<StorageCategoryUsage>,
    val topByCategory: Map<StorageCategory, List<StorageFile>>,
    val largeBytes: Long,
    val largeCount: Int,
    val largeTop: List<StorageFile>,
)

/**
 * What fills the phone's shared storage, for the Storage analysis screen: bytes per category, the
 * biggest files of each, and the files of 10 MB or more. Reads MediaStore's file table, which
 * covers every file on shared storage (primary storage and SD cards).
 */
object StorageAnalyzer {
    const val LARGE_BYTES = 10L * 1024 * 1024
    const val PREVIEW_PER_CATEGORY = 3
    const val PREVIEW_LARGE = 4

    private val VIDEO = setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp", "avi", "ts", "mpg", "mpeg", "flv", "wmv", "mts", "m2ts")
    private val IMAGE = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg", "dng", "raw", "tif", "tiff")
    private val AUDIO = setOf("mp3", "flac", "aac", "m4a", "ogg", "oga", "wav", "opus", "mka", "wma", "amr", "mid", "midi")
    private val DOC = setOf(
        "pdf", "txt", "md", "log", "json", "xml", "csv", "doc", "docx", "xls", "xlsx", "ppt", "pptx",
        "odt", "ods", "odp", "rtf", "epub", "html", "htm", "kt", "kts", "java", "py", "js", "jsx",
        "tsx", "css", "yml", "yaml", "ini", "conf", "cfg", "sh", "bash", "bat", "cmd", "ps1",
        "vbs", "reg", "srt", "ass", "ssa", "vtt", "tex", "env", "mk", "cmake", "c", "h", "cpp",
        "hpp", "cs", "rs", "go", "php", "rb", "pl", "lua", "r", "sql", "toml", "properties", "gradle",
        "dart", "swift", "scala", "groovy", "proto", "diff", "patch", "rst", "vue", "desktop",
    )
    private val ARCHIVE = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso", "cab")
    private val APK = setOf("apk", "apks", "apk+", "xapk", "apkm")

    fun categoryOf(name: String): StorageCategory {
        val ext = name.substringAfterLast('.', "").lowercase()
        return when (ext) {
            in VIDEO -> StorageCategory.VIDEOS
            in IMAGE -> StorageCategory.PHOTOS
            in AUDIO -> StorageCategory.MUSIC
            in DOC -> StorageCategory.DOCUMENTS
            in ARCHIVE -> StorageCategory.ARCHIVES
            in APK -> StorageCategory.APKS
            else -> StorageCategory.OTHER
        }
    }

    private fun allFiles(context: Context): List<StorageFile> {
        val out = ArrayList<StorageFile>()
        val projection = arrayOf(
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATA,
        )
        context.contentResolver.query(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
            projection,
            null,
            null,
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                val size = c.getLong(1)
                if (size <= 0) continue
                val data = c.getString(2) ?: continue
                if (data.contains("/Android/data/") || data.contains("/Android/obb/")) continue
                val located = MediaIndex.locate(context, data) ?: continue
                out += StorageFile(name, size, located.first, located.second, categoryOf(name))
            }
        }
        return out
    }

    /** One pass over the file table: category totals, top files per category, large files. */
    fun analyze(
        context: Context,
        previewPerCategory: Int = PREVIEW_PER_CATEGORY,
        previewLarge: Int = PREVIEW_LARGE,
    ): StorageAnalysis {
        val stat = StatFs(Environment.getExternalStorageDirectory().path)
        val total = stat.totalBytes
        val free = stat.availableBytes
        // The read-only system partition (/system, or / on system-as-root devices), shown apart
        // from the shared-storage numbers: it is not part of the user data partition.
        val (systemUsed, systemTotal) = try {
            val sys = StatFs(Environment.getRootDirectory().path)
            val sysTotal = sys.totalBytes
            (sysTotal - sys.availableBytes).coerceAtLeast(0) to sysTotal
        } catch (e: Exception) {
            0L to 0L
        }
        val files = allFiles(context)
        val groups = files.groupBy { it.category }
        val usage = groups.map { (cat, list) -> StorageCategoryUsage(cat, list.sumOf { it.size }, list.size) }
            .sortedByDescending { it.bytes }
        val topByCategory = groups.mapValues { (_, list) -> list.sortedByDescending { it.size }.take(previewPerCategory) }
        val large = files.filter { it.size >= LARGE_BYTES }.sortedByDescending { it.size }
        return StorageAnalysis(
            usedBytes = (total - free).coerceAtLeast(0),
            totalBytes = total,
            freeBytes = free,
            systemUsedBytes = systemUsed,
            systemTotalBytes = systemTotal,
            categories = usage,
            topByCategory = topByCategory,
            largeBytes = large.sumOf { it.size },
            largeCount = large.size,
            largeTop = large.take(previewLarge),
        )
    }

    /** Every file of one category, biggest first. */
    fun categoryFiles(context: Context, category: StorageCategory): List<StorageFile> =
        allFiles(context).filter { it.category == category }.sortedByDescending { it.size }

    /** Every file of 10 MB or more, biggest first. */
    fun largeFiles(context: Context): List<StorageFile> =
        allFiles(context).filter { it.size >= LARGE_BYTES }.sortedByDescending { it.size }
}
