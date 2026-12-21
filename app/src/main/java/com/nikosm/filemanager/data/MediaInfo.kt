package com.nikosm.filemanager.data
import com.nikosm.filemanager.i18n.Tr

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Tracks
import com.nikosm.filemanager.ui.formatBytes
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * What the player knows about the media being played — the tracks it picked (codec, resolution,
 * frame rate, bitrates, sample rate, channels) plus its duration — as label/value rows like the
 * Picture info dialog. The player's tracks are snapshotted on the main thread when Info is tapped;
 * the file size is read through the Fs on IO.
 */
object MediaInfo {
    data class Selection(val video: Format?, val audio: Format?, val durationMs: Long)

    /** The selected video and audio track formats; call on the player's (main) thread. */
    fun selection(tracks: Tracks?, durationMs: Long): Selection {
        fun pick(type: Int): Format? {
            if (tracks == null) return null
            for (group in tracks.groups) {
                if (group.type != type) continue
                for (i in 0 until group.length) {
                    if (group.isTrackSelected(i)) return group.getTrackFormat(i)
                }
            }
            return null
        }
        return Selection(pick(C.TRACK_TYPE_VIDEO), pick(C.TRACK_TYPE_AUDIO), durationMs)
    }

    fun rows(selection: Selection, size: Long): List<Pair<String, String>> {
        val rows = ArrayList<Pair<String, String>>()
        val video = selection.video
        val audio = selection.audio
        val duration = selection.durationMs
        if (size > 0) rows += Tr.t("Size") to formatBytes(size)
        if (duration > 0) rows += Tr.t("Duration") to durationLabel(duration)
        if (video != null) {
            if (video.width > 0 && video.height > 0) {
                rows += Tr.t("Resolution") to "${video.width} × ${video.height}"
            }
            codecLabel(video)?.let { rows += Tr.t("Video codec") to it }
            if (video.frameRate > 0f) rows += Tr.t("Frame rate") to frameRateLabel(video.frameRate)
            if (video.bitrate > 0) rows += Tr.t("Video bitrate") to bitrateLabel(video.bitrate.toLong())
        }
        if (audio != null) {
            codecLabel(audio)?.let { rows += Tr.t("Audio codec") to it }
            if (audio.channelCount > 0) {
                val channels = when (audio.channelCount) {
                    1 -> Tr.t("Mono")
                    2 -> Tr.t("Stereo")
                    else -> "${audio.channelCount} " + Tr.t("channels")
                }
                rows += Tr.t("Channels") to channels
            }
            if (audio.sampleRate > 0) rows += Tr.t("Sample rate") to sampleRateLabel(audio.sampleRate)
            if (audio.bitrate > 0) rows += Tr.t("Audio bitrate") to bitrateLabel(audio.bitrate.toLong())
        }
        (video?.containerMimeType ?: audio?.containerMimeType)?.takeIf { it.isNotBlank() }?.let {
            rows += Tr.t("Container") to containerLabel(it)
        }
        // Average overall bitrate from the file itself: works even when the container does not
        // carry a track bitrate (common for MKV).
        if (duration > 0 && size > 0) rows += Tr.t("Total bitrate") to bitrateLabel(size * 8000 / duration)
        return rows
    }

    fun durationLabel(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%d:%02d", m, s)
    }

    fun bitrateLabel(bps: Long): String = when {
        bps >= 10_000_000 -> String.format(Locale.US, "%.1f Mbit/s", bps / 1_000_000.0)
        bps >= 1_000_000 -> String.format(Locale.US, "%.2f Mbit/s", bps / 1_000_000.0)
        bps >= 1_000 -> String.format(Locale.US, "%.0f kbit/s", bps / 1_000.0)
        else -> "$bps bit/s"
    }

    fun sampleRateLabel(hz: Int): String =
        if (hz % 1000 == 0) "${hz / 1000} kHz" else String.format(Locale.US, "%.1f kHz", hz / 1000.0)

    fun frameRateLabel(fps: Float): String {
        val rounded = fps.roundToInt()
        return if (abs(fps - rounded) < 0.01f) "$rounded fps"
        else String.format(Locale.US, "%.3f", fps).trimEnd('0').trimEnd('.') + " fps"
    }

    private fun containerLabel(mime: String): String = when (mime.lowercase(Locale.US)) {
        "video/mp4", "audio/mp4" -> "MP4"
        "video/x-matroska" -> "Matroska (MKV)"
        "video/webm", "audio/webm" -> "WebM"
        "video/quicktime" -> "QuickTime (MOV)"
        "video/3gpp" -> "3GP"
        "audio/mpeg" -> "MP3"
        "audio/flac" -> "FLAC"
        "audio/ogg" -> "Ogg"
        "audio/wav", "audio/x-wav" -> "WAV"
        else -> mime
    }

    private fun codecLabel(f: Format): String? {
        val name = when (f.sampleMimeType) {
            "video/avc" -> "H.264 (AVC)"
            "video/dolby-vision" -> "Dolby Vision"
            "video/hevc" -> "H.265 (HEVC)"
            "video/av01" -> "AV1"
            "video/x-vnd.on2.vp9" -> "VP9"
            "video/x-vnd.on2.vp8" -> "VP8"
            "video/mp4v-es" -> "MPEG-4 Visual"
            "video/3gpp" -> "H.263"
            "video/mpeg2" -> "MPEG-2"
            "audio/mp4a-latm" -> "AAC"
            "audio/ac3" -> "AC-3"
            "audio/eac3" -> "E-AC-3"
            "audio/eac3-joc" -> "E-AC-3 (JOC)"
            "audio/opus" -> "Opus"
            "audio/vorbis" -> "Vorbis"
            "audio/flac" -> "FLAC"
            "audio/mpeg" -> "MP3"
            "audio/raw" -> "PCM"
            "audio/alac" -> "ALAC"
            "audio/vnd.dts" -> "DTS"
            "audio/vnd.dts.hd" -> "DTS-HD"
            "audio/true-hd" -> "Dolby TrueHD"
            "audio/amr" -> "AMR"
            "audio/amr-wb" -> "AMR-WB"
            else -> null
        }
        val codecs = f.codecs?.takeIf { it.isNotBlank() }
        return when {
            name != null && codecs != null && codecs != name -> "$name · $codecs"
            name != null -> name
            codecs != null -> codecs
            else -> f.sampleMimeType?.substringAfter('/')
        }
    }
}
