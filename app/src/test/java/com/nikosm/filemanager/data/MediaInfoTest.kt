package com.nikosm.filemanager.data

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaInfoTest {
    @Test fun durationFormats() {
        assertEquals("0:05", MediaInfo.durationLabel(5_000))
        assertEquals("1:05", MediaInfo.durationLabel(65_000))
        assertEquals("1:00:00", MediaInfo.durationLabel(3_600_000))
        assertEquals("2:03:04", MediaInfo.durationLabel(7_384_000))
    }

    @Test fun bitrates() {
        assertEquals("500 bit/s", MediaInfo.bitrateLabel(500))
        assertEquals("128 kbit/s", MediaInfo.bitrateLabel(128_000))
        assertEquals("1.50 Mbit/s", MediaInfo.bitrateLabel(1_500_000))
        assertEquals("12.3 Mbit/s", MediaInfo.bitrateLabel(12_345_678))
    }

    @Test fun sampleRatesAndFrameRates() {
        assertEquals("48 kHz", MediaInfo.sampleRateLabel(48_000))
        assertEquals("44.1 kHz", MediaInfo.sampleRateLabel(44_100))
        assertEquals("30 fps", MediaInfo.frameRateLabel(30f))
        assertEquals("29.97 fps", MediaInfo.frameRateLabel(29.97f))
    }
}
