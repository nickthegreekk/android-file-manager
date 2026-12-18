package com.nikosm.filemanager.data

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Capture dates for the Photos / Videos lists.
 *
 * When a picture or video is copied to a phone its modified/added date becomes the copy time, so
 * the list must not rely on that alone. MediaStore's DATE_TAKEN comes first; when it is missing
 * these helpers read the date out of the file itself (EXIF, video metadata) or the file name.
 */
object MediaDates {
    private val EXIF = Regex("""^(\d{4})[:-](\d{2})[:-](\d{2})[ T](\d{2}):(\d{2}):(\d{2})""")
    private val VIDEO_BASIC = Regex("""^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})(?:\.\d+)?Z?$""")
    private val VIDEO_ISO = Regex("""^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2}):(\d{2})""")
    private val NAME_DATE = Regex(
        """(?<![0-9])(20\d{2})[-_.]?(\d{2})[-_.]?(\d{2})(?:[-_. T]?(\d{2})(\d{2})(\d{2})(?![0-9]))?(?![0-9])"""
    )

    /** EXIF "yyyy:MM:dd HH:mm:ss" (camera local time) to millis, or null when unreadable/invalid. */
    fun fromExif(raw: String): Long? {
        val m = EXIF.find(raw.trim()) ?: return null
        val g = m.groupValues
        return local(g[1], g[2], g[3], g[4], g[5], g[6])
    }

    /** Video metadata date: "yyyyMMdd'T'HHmmss.SSS'Z'" (UTC) or a plain ISO-8601 date-time. */
    fun fromVideoTag(raw: String): Long? {
        val t = raw.trim()
        val m = VIDEO_BASIC.matchEntire(t) ?: VIDEO_ISO.find(t) ?: return null
        val g = m.groupValues
        return utc(g[1], g[2], g[3], g[4], g[5], g[6])
    }

    /**
     * A capture date written into the file name — IMG_20240120_123308, Screenshot_20251219-171926,
     * 20250106_165933.jpg, 2024-09-04-145502939.mp4, IMG-20260115-WA0000.jpg — in local time, or
     * null when the name carries no plausible date. The time part is optional; a date alone is
     * taken as midnight.
     */
    fun fromName(name: String): Long? {
        for (m in NAME_DATE.findAll(name)) {
            val g = m.groupValues
            if (g[4].isNotEmpty()) {
                local(g[1], g[2], g[3], g[4], g[5], g[6])?.let { return it }
            }
            local(g[1], g[2], g[3], "0", "0", "0")?.let { return it }
        }
        return null
    }

    // Dates before 1980 are not real capture dates: video metadata reports 1970-01-01 for a
    // zeroed creation time, and EXIF can hold 0000:00:00 / 1970:01:01 placeholders.
    private fun local(y: String, mo: String, d: String, h: String, mi: String, s: String): Long? = try {
        if (y.toInt() < 1980) null
        else LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt())
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    } catch (e: Exception) {
        null
    }

    private fun utc(y: String, mo: String, d: String, h: String, mi: String, s: String): Long? = try {
        if (y.toInt() < 1980) null
        else LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt(), s.toInt())
            .toInstant(ZoneOffset.UTC).toEpochMilli()
    } catch (e: Exception) {
        null
    }
}
