package com.nikosm.filemanager.playback
import com.nikosm.filemanager.i18n.Tr

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Subtitle languages the player prefers automatically, in order. */
val PREFERRED_SUBTITLE_LANGUAGES: Array<String> = arrayOf("en", "el", "es", "pt", "pt-BR")

/** "en"/"eng" -> "English", etc. Falls back to the raw code. */
fun subtitleLanguageName(code: String?): String? = when (code?.lowercase()) {
    "en", "eng" -> Tr.t("English")
    "el", "ell", "gre" -> Tr.t("Greek")
    "es", "spa", "esp" -> Tr.t("Spanish")
    "pt", "por" -> Tr.t("Portuguese")
    "pt-br", "pt_br" -> Tr.t("Portuguese (BR)")
    else -> code
}

/**
 * External subtitles next to the video: `Show.srt`, `Show.en.srt`, `Show.greek.srt`, `Show.pt-BR.srt`,
 * `.vtt` too. The suffix (after the video's base name) names the language. Loaded through the same
 * `sbfs://` data source as the video, so subtitles work on SMB/SFTP folders as well.
 */
suspend fun externalSubtitles(
    context: Context,
    storageId: String,
    video: FsPath,
): List<MediaItem.SubtitleConfiguration> = withContext(Dispatchers.IO) {
    val fs = FsFactory.resolve(context, AppStore(context), storageId) ?: return@withContext emptyList()
    val parent = video.parent ?: return@withContext emptyList()
    val base = video.name.substringBeforeLast('.', video.name).lowercase()
    val siblings = try {
        fs.list(parent)
    } catch (e: Exception) {
        return@withContext emptyList()
    }
    val out = ArrayList<MediaItem.SubtitleConfiguration>()
    for (s in siblings) {
        if (s.isDirectory) continue
        val name = s.path.name
        val lower = name.lowercase()
        val ext = when {
            lower.endsWith(".srt") -> ".srt"
            lower.endsWith(".vtt") -> ".vtt"
            else -> continue
        }
        val stem = lower.removeSuffix(ext)
        if (!stem.startsWith(base)) continue
        val rest = stem.substring(base.length)
        if (rest.isNotEmpty() && rest[0] != '.' && rest[0] != '_' && rest[0] != '-') continue
        val tag = rest.trimStart('.', '_', '-')
        val lang = when (tag) {
            "en", "eng", "english" -> "en"
            "el", "ell", "gre", "greek" -> "el"
            "es", "spa", "esp", "spanish" -> "es"
            "pt-br", "pt_br", "ptbr", "br", "bp" -> "pt-BR"
            "pt", "por", "portuguese" -> "pt"
            else -> null
        }
        val label = when {
            lang != null -> subtitleLanguageName(lang) ?: lang
            tag.isEmpty() -> name.removeSuffix(ext) + " (" + ext.drop(1).uppercase() + ")"
            else -> tag.uppercase()
        }
        val builder = MediaItem.SubtitleConfiguration.Builder(fsMediaUri(storageId, s.path))
            .setMimeType(if (ext == ".vtt") MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP)
            .setLabel(label)
        if (lang != null) builder.setLanguage(lang)
        if (lang == null) builder.setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
        out += builder.build()
    }
    out
}
