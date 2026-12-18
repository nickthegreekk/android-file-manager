package com.nikosm.filemanager.data

import org.junit.Assert.assertEquals
import org.junit.Test

class StorageAnalyzerTest {
    @Test fun extensionsMapToCategories() {
        assertEquals(StorageCategory.VIDEOS, StorageAnalyzer.categoryOf("movie.mp4"))
        assertEquals(StorageCategory.VIDEOS, StorageAnalyzer.categoryOf("CLIP.MKV"))
        assertEquals(StorageCategory.PHOTOS, StorageAnalyzer.categoryOf("IMG_0001.jpg"))
        assertEquals(StorageCategory.PHOTOS, StorageAnalyzer.categoryOf("shot.HEIC"))
        assertEquals(StorageCategory.MUSIC, StorageAnalyzer.categoryOf("song.flac"))
        assertEquals(StorageCategory.DOCUMENTS, StorageAnalyzer.categoryOf("report.pdf"))
        assertEquals(StorageCategory.DOCUMENTS, StorageAnalyzer.categoryOf("notes.txt"))
        assertEquals(StorageCategory.ARCHIVES, StorageAnalyzer.categoryOf("backup.tar.gz"))
        assertEquals(StorageCategory.APKS, StorageAnalyzer.categoryOf("app-release.apk"))
    }

    @Test fun unknownOrMissingExtensionIsOther() {
        assertEquals(StorageCategory.OTHER, StorageAnalyzer.categoryOf("data.bin"))
        assertEquals(StorageCategory.OTHER, StorageAnalyzer.categoryOf("README"))
        assertEquals(StorageCategory.OTHER, StorageAnalyzer.categoryOf("trailing."))
    }
}
