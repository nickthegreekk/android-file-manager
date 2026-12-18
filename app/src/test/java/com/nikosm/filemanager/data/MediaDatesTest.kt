package com.nikosm.filemanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

class MediaDatesTest {
    private fun local(y: Int, mo: Int, d: Int, h: Int = 0, mi: Int = 0, s: Int = 0): Long =
        LocalDateTime.of(y, mo, d, h, mi, s).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

    @Test fun exifDateIsLocalTime() {
        assertEquals(local(2024, 1, 20, 12, 33, 8), MediaDates.fromExif("2024:01:20 12:33:08"))
        assertNull(MediaDates.fromExif("garbage"))
        assertNull(MediaDates.fromExif("2024:13:40 12:33:08"))
    }

    @Test fun videoTagIsUtc() {
        val expected = LocalDateTime.of(2024, 1, 20, 12, 33, 8).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals(expected, MediaDates.fromVideoTag("20240120T123308.000Z"))
        assertEquals(expected, MediaDates.fromVideoTag("2024-01-20T12:33:08.000Z"))
        assertNull(MediaDates.fromVideoTag("0"))
        assertNull(MediaDates.fromVideoTag("19700101T000000.000Z"))
        assertNull(MediaDates.fromExif("1970:01:01 00:00:00"))
    }

    @Test fun cameraAndScreenshotNames() {
        assertEquals(local(2024, 1, 20, 12, 33, 8), MediaDates.fromName("IMG_20240120_123308.jpg"))
        assertEquals(local(2026, 1, 15), MediaDates.fromName("IMG-20260115-WA0000.jpg"))
        assertEquals(local(2025, 12, 19, 17, 19, 26), MediaDates.fromName("Screenshot_20251219-171926.png"))
        assertEquals(local(2025, 1, 6, 16, 59, 33), MediaDates.fromName("20250106_165933.jpg"))
        assertEquals(local(2024, 9, 4), MediaDates.fromName("2024-09-04-145502939.mp4"))
        assertEquals(local(2024, 8, 16), MediaDates.fromName("PXL_20240816_104053330.jpg"))
    }

    @Test fun namesWithoutADateAreIgnored() {
        assertNull(MediaDates.fromName("VELKIRA – Official Music Video_1080p.mp4"))
        assertNull(MediaDates.fromName("Εργάνη.jpg"))
        assertNull(MediaDates.fromName("9764d489-add8-4033-b052-fde0b79fbaa6.jpg"))
        assertNull(MediaDates.fromName("20241399_120000.jpg"))
        assertNull(MediaDates.fromName("19700101_000000.jpg"))
    }
}
