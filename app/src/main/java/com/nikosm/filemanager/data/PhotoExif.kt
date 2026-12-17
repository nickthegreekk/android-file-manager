package com.nikosm.filemanager.data
import com.nikosm.filemanager.i18n.Tr

import android.graphics.BitmapFactory
import android.media.ExifInterface
import com.nikosm.filemanager.fs.Fs
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Reads what a photo says about itself: pixel dimensions (always, from the header) and the EXIF
 * tags people care about — date taken, camera, exposure, aperture, ISO, focal length, flash and
 * GPS position. Everything streams through [Fs], so it works for SMB/SFTP pictures too.
 */
object PhotoExif {
    suspend fun read(fs: Fs, path: FsPath): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        val rows = ArrayList<Pair<String, String>>()
        try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            fs.openRead(path).use { BitmapFactory.decodeStream(it, null, opts) }
            if (opts.outWidth > 0 && opts.outHeight > 0) rows += Tr.t("Dimensions") to "${opts.outWidth} × ${opts.outHeight}"
        } catch (e: Exception) {
            // not fatal: keep going for the EXIF part
        }
        val exif = try {
            fs.openRead(path).use { ExifInterface(it) }
        } catch (e: Exception) {
            null
        }
        if (exif == null) return@withContext rows

        fun attr(vararg tags: String): String? {
            for (t in tags) {
                val v = exif.getAttribute(t)?.trim()
                if (!v.isNullOrEmpty()) return v
            }
            return null
        }

        attr(ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME)?.let { raw ->
            rows += Tr.t("Date taken") to formatDate(raw)
        }
        val make = exif.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
        val model = exif.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
        val camera = when {
            make.isNotEmpty() && model.isNotEmpty() && !model.startsWith(make, ignoreCase = true) -> "$make $model"
            model.isNotEmpty() -> model
            else -> make
        }
        if (camera.isNotEmpty()) rows += Tr.t("Camera") to camera
        attr("LensModel")?.takeIf { it != model }?.let { rows += Tr.t("Lens") to it }
        attr(ExifInterface.TAG_EXPOSURE_TIME)?.let { v ->
            val seconds = v.split('/').let { p ->
                if (p.size == 2) p[1].toDoubleOrNull()?.let { d -> if (d != 0.0) (p[0].toDoubleOrNull() ?: 0.0) / d else null } else v.toDoubleOrNull()
            }
            rows += Tr.t("Exposure") to when {
                v.contains('/') -> "$v s"
                seconds != null && seconds in 0.0..1.0 && seconds > 0.0 -> "1/${(1.0 / seconds).roundToInt()} s"
                else -> "$v s"
            }
        }
        attr(ExifInterface.TAG_F_NUMBER)?.let { rows += Tr.t("Aperture") to "ƒ/$it" }
        attr("PhotographicSensitivity", ExifInterface.TAG_ISO_SPEED_RATINGS)?.let {
            rows += "ISO" to it
        }
        val focal = attr(ExifInterface.TAG_FOCAL_LENGTH)
        val focal35 = attr(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM)
        if (focal != null || focal35 != null) {
            val mm = focal?.let { raw -> rational(raw)?.let { "${trimNumber(it)} mm" } ?: "$raw mm" }
            val eq = focal35?.let { raw -> rational(raw)?.let { "${trimNumber(it)} mm" } ?: "$raw mm" }
            rows += Tr.t("Focal length") to listOfNotNull(mm, eq?.let { "($it equivalent)" }).joinToString(" ")
        }
        attr(ExifInterface.TAG_FLASH)?.let { v ->
            val code = v.toIntOrNull()
            rows += Tr.t("Flash") to when {
                code == null -> v
                code and 1 == 0 -> Tr.t("Did not fire")
                else -> Tr.t("Fired")
            }
        }
        val latLong = FloatArray(2)
        if (exif.getLatLong(latLong)) {
            rows += Tr.t("Location") to String.format(Locale.US, "%.5f, %.5f", latLong[0], latLong[1])
        }
        val alt = attr(ExifInterface.TAG_GPS_ALTITUDE)
        if (alt != null) {
            val meters = alt.split('/').let { p ->
                if (p.size == 2) p[1].toDoubleOrNull()?.let { d -> if (d != 0.0) (p[0].toDoubleOrNull() ?: 0.0) / d else null } else alt.toDoubleOrNull()
            }
            if (meters != null) rows += Tr.t("Altitude") to String.format(Locale.US, "%.1f m", meters)
        }
        return@withContext rows
    }

    /** "5430/1000" or "5.43" → 5.43; null when it is neither. */
    private fun rational(raw: String): Double? {
        val parts = raw.trim().split('/')
        return if (parts.size == 2) {
            val n = parts[0].toDoubleOrNull()
            val d = parts[1].toDoubleOrNull()
            if (n != null && d != null && d != 0.0) n / d else null
        } else raw.trim().toDoubleOrNull()
    }

    private fun trimNumber(d: Double): String =
        if (d == d.toLong().toDouble()) d.toLong().toString() else String.format(Locale.US, "%.2f", d).trimEnd('0').trimEnd('.')

    private fun formatDate(raw: String): String {
        val m = Regex("""^(\d{4}):(\d{2}):(\d{2})[ T](\d{2}):(\d{2})(?::(\d{2}))?""").find(raw.trim()) ?: return raw
        val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        val (y, mo, d, hh, mm, ss) = m.destructured
        val month = months.getOrNull(mo.toIntOrNull()?.minus(1) ?: -1) ?: return raw
        val sec = if (ss.isNotEmpty()) ":$ss" else ""
        return "$d $month $y, $hh:$mm$sec"
    }
}
