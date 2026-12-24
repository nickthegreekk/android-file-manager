package com.nikosm.filemanager.apps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupNameTest {
    @Test fun readsLabelVersionAndPackage() {
        val n = parseBackupName("AEC3 Example 1.0 (cn.enaium.webrtc.aec3.example).apk")!!
        assertEquals("AEC3 Example", n.label)
        assertEquals("1.0", n.version)
        assertEquals("cn.enaium.webrtc.aec3.example", n.packageName)
    }

    @Test fun worksForApksAndMultiWordLabels() {
        val n = parseBackupName("My App 2 Pro 3.12.1 (com.example.my_app).apks")!!
        assertEquals("My App 2 Pro", n.label)
        assertEquals("3.12.1", n.version)
        assertEquals("com.example.my_app", n.packageName)
    }

    @Test fun noVersionWhenThereIsNoVersionWord() {
        val n = parseBackupName("Demo (com.example.app).apk")!!
        assertEquals("Demo", n.label)
        assertEquals("", n.version)
        assertEquals("com.example.app", n.packageName)
    }

    @Test fun apkPlusIsABackupNameToo() {
        val n = parseBackupName("Demo App 2.1 (com.example.demo).apk+")!!
        assertEquals("Demo App", n.label)
        assertEquals("2.1", n.version)
        assertEquals("com.example.demo", n.packageName)
    }

    @Test fun otherFilesAreRejected() {
        assertNull(parseBackupName("notes.txt"))
        assertNull(parseBackupName("something.apk"))
        assertNull(parseBackupName("Demo 1.0 ().apk"))
        assertNull(parseBackupName("Demo 1.0 (com x).apk"))
    }
}
