package com.nikosm.filemanager.apps

import org.junit.Assert.assertEquals
import org.junit.Test

class BackupStatusTest {
    private fun app(label: String, version: String, pkg: String = "com.example.app") = InstalledApp(
        packageName = pkg,
        label = label,
        versionName = version,
        isSystem = false,
        apkPaths = listOf("/data/app/base.apk"),
        apkBytes = 1L,
        totalBytes = null,
        icon = null,
    )

    @Test fun noBackupFilesMeansNone() {
        assertEquals(BackupStatus.NONE, backupStatusFor(app("Demo", "1.0"), emptyList()))
        assertEquals(BackupStatus.NONE, backupStatusFor(app("Demo", "1.0"), listOf("Other 1.0 (com.other).apk")))
    }

    @Test fun matchingVersionIsBackedUp() {
        assertEquals(BackupStatus.BACKED_UP, backupStatusFor(app("Demo", "1.0"), listOf("Demo 1.0 (com.example.app).apk")))
        assertEquals(BackupStatus.BACKED_UP, backupStatusFor(app("Demo", "1.0"), listOf("Demo 1.0 (com.example.app).apks")))
    }

    @Test fun olderBackupOnlyIsOutdated() {
        assertEquals(BackupStatus.OUTDATED, backupStatusFor(app("Demo", "2.0"), listOf("Demo 1.0 (com.example.app).apk")))
    }

    @Test fun anyCurrentBackupWinsOverOlderOnes() {
        val files = listOf("Demo 1.0 (com.example.app).apk", "Demo 2.0 (com.example.app).apks")
        assertEquals(BackupStatus.BACKED_UP, backupStatusFor(app("Demo", "2.0"), files))
    }

    @Test fun labelIsSanitisedInTheBackupName() {
        assertEquals(BackupStatus.BACKED_UP, backupStatusFor(app("A/B: C", "1.0"), listOf("A_B_ C 1.0 (com.example.app).apk")))
    }

    @Test fun emptyVersionMatchesUnversionedBackup() {
        assertEquals(BackupStatus.BACKED_UP, backupStatusFor(app("Demo", ""), listOf("Demo (com.example.app).apk")))
    }

    @Test fun extensionCaseDoesNotBreakBackedUpStatus() {
        assertEquals(BackupStatus.BACKED_UP, backupStatusFor(app("Demo", "1.0"), listOf("Demo 1.0 (com.example.app).APK+")))
        assertEquals(BackupStatus.BACKED_UP, backupStatusFor(app("Demo", "1.0"), listOf("Demo 1.0 (com.example.app).APKS")))
    }
}
