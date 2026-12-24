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
val AUDIO_EXTENSIONS = setOf("mp3", "flac", "aac", "m4a", "ogg", "oga", "wav", "opus", "mka")
val TEXT_EXTENSIONS = setOf(
    "txt", "md", "log", "json", "xml", "csv", "kt", "kts", "java", "py", "js", "jsx", "tsx",
    "html", "htm", "css", "yml", "yaml", "ini", "conf", "cfg", "sh", "bash", "bat", "cmd", "ps1",
    "psm1", "vbs", "reg", "properties", "toml", "gradle", "c", "h", "cc", "cpp", "cxx", "hpp",
    "cs", "rs", "go", "php", "rb", "pl", "lua", "r", "sql", "srt", "ass", "ssa", "vtt", "tex",
    "env", "mk", "cmake", "dart", "swift", "scala", "groovy", "proto", "diff", "patch", "rst",
    "vue", "desktop",
)
// ".ts" is deliberately not in the text set: it is both MPEG-TS video and TypeScript source. The
// video/media sets keep it (icons, thumbnails, players); the browser sniffs a .ts file on tap —
// text → text editor, otherwise the video player.
/**
 * Office documents. Most of them are ZIP containers (OOXML, ODF), so they must be handed to an
 * installed office app instead of being sniffed as archives by the content detector.
 */
val OFFICE_EXTENSIONS = setOf(
    "doc", "docx", "docm", "dot", "dotx",
    "xls", "xlsx", "xlsm", "xlt", "xltx",
    "ppt", "pptx", "pptm", "pot", "potx", "pps", "ppsx",
    "odt", "ods", "odp", "odg", "odf", "odm",
    "rtf",
)
fun isOfficeDoc(name: String): Boolean = extensionOf(name) in OFFICE_EXTENSIONS
fun isImage(name: String): Boolean = extensionOf(name) in IMAGE_EXTENSIONS
fun isText(name: String): Boolean = extensionOf(name) in TEXT_EXTENSIONS
fun isVideo(name: String): Boolean = extensionOf(name) in VIDEO_EXTENSIONS
fun isPdf(name: String): Boolean = extensionOf(name) == "pdf"
/**
 * Extensions of a split bundle (base + split apks in one zip): .apks is the standard one, .apk+
 * is the one some backup tools and older hands write. Both are handled the same way.
 */
val APK_BUNDLE_EXTENSIONS = setOf("apks", "apk+")
fun isApkBundle(name: String): Boolean = extensionOf(name) in APK_BUNDLE_EXTENSIONS
fun isApkPackage(name: String): Boolean = extensionOf(name) == "apk" || isApkBundle(name)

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

fun fileIcon(name: String, isDirectory: Boolean): ImageVector {
    if (isDirectory) return Icons.Filled.Folder
    val ext = extensionOf(name)
    return when {
        ext in VIDEO_EXTENSIONS -> Icons.Filled.Movie
        ext in AUDIO_EXTENSIONS -> Icons.Filled.MusicNote
        ext in IMAGE_EXTENSIONS || ext == "svg" -> Icons.Filled.Image
        ext == "pdf" -> Icons.Filled.PictureAsPdf
        ext in TEXT_EXTENSIONS || ext in OFFICE_EXTENSIONS -> Icons.Filled.Description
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
