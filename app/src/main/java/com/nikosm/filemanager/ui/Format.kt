package com.nikosm.filemanager.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.ui.graphics.vector.ImageVector
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val MEDIA_EXTENSIONS = setOf(
    "mp4", "mkv", "webm", "mov", "m4v", "3gp", "avi", "ts", "mpg", "mpeg",
    "mp3", "flac", "aac", "m4a", "ogg", "oga", "wav", "opus", "mka",
)

fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase()

fun isMedia(name: String): Boolean = extensionOf(name) in MEDIA_EXTENSIONS

val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "m4v", "3gp", "avi", "ts", "mpg", "mpeg", "m2ts")
val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif")
val TEXT_EXTENSIONS = setOf(
    "txt", "md", "log", "json", "xml", "csv", "kt", "java", "py", "js", "ts", "html", "css",
    "yml", "yaml", "ini", "conf", "sh", "properties", "toml", "gradle",
)
fun isImage(name: String): Boolean = extensionOf(name) in IMAGE_EXTENSIONS
fun isText(name: String): Boolean = extensionOf(name) in TEXT_EXTENSIONS
fun isVideo(name: String): Boolean = extensionOf(name) in VIDEO_EXTENSIONS
fun isPdf(name: String): Boolean = extensionOf(name) == "pdf"
fun isApkPackage(name: String): Boolean = extensionOf(name) in setOf("apk", "apks")

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes / 1024.0
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) {
        value /= 1024
        unit++
    }
    return "%.1f %s".format(Locale.US, value, units[unit])
}

/** Transfer rate for a bytes-per-second count: "12.3 MB/s"; empty when unknown. */
fun formatSpeed(bytesPerSec: Long): String =
    if (bytesPerSec > 0) "${formatBytes(bytesPerSec)}/s" else ""


fun formatDate(millis: Long): String {
    if (millis <= 0) return ""
    return SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(millis))
}

fun fileIcon(name: String, isDirectory: Boolean): ImageVector = when {
    isDirectory -> Icons.Filled.Folder
    else -> when (extensionOf(name)) {
        "mp4", "mkv", "webm", "mov", "m4v", "3gp", "avi", "ts", "mpg", "mpeg" -> Icons.Filled.Movie
        "mp3", "flac", "aac", "m4a", "ogg", "oga", "wav", "opus", "mka" -> Icons.Filled.MusicNote
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg" -> Icons.Filled.Image
        "pdf" -> Icons.Filled.PictureAsPdf
        "txt", "md", "log", "json", "xml", "csv", "kt", "java", "py", "js", "html", "css", "yml", "yaml", "ini", "conf", "sh" -> Icons.Filled.Description
        else -> Icons.Filled.InsertDriveFile
    }
}

/**
 * A single path segment the user typed (rename, new folder, local pair folder): not empty, not
 * "." or "..", and no path separator — FsPath.resolve splits on both '/' and '\', so a name
 * containing either would point at another folder instead of an entry in the current one.
 */
fun isValidEntryName(name: String): Boolean {
    val n = name.trim()
    return n.isNotEmpty() && n != "." && n != ".." && '/' !in n && '\\' !in n
}
