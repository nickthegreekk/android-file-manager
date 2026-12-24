package com.nikosm.filemanager.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FormatTest {
    @Test
    fun scriptsAndConfigsOpenAsText() {
        assertTrue(isText("install.bat"))
        assertTrue(isText("script.py"))
        assertTrue(isText("old.right.clck.REG"))
        assertTrue(isText("tool.PS1"))
        assertTrue(isText("config.toml"))
        assertTrue(isText("main.cpp"))
        assertFalse(isText("photo.jpg"))
        assertFalse(isText("data.xyz"))
    }

    @Test
    fun chunkTextSplitsOnLineBreaksAndKeepsTheText() {
        val text = (1..500).joinToString("\n") { "line number $it" }
        val chunks = chunkText(text)
        assertTrue(chunks.size > 1)
        assertEquals(text, chunks.joinToString(""))
        assertTrue(chunks.all { it.length <= 2000 })
        assertTrue(chunks.dropLast(1).all { it.endsWith("\n") })
    }

    @Test
    fun chunkTextHardSplitsALongLine() {
        val text = "x".repeat(4500)
        val chunks = chunkText(text)
        assertEquals(listOf(2000, 2000, 500), chunks.map { it.length })
        assertEquals(text, chunks.joinToString(""))
        assertEquals(emptyList<String>(), chunkText(""))
    }

    @Test
    fun officeDocumentsAreRecognisedAndNotArchives() {
        for (n in listOf("report.docx", "sheet.xlsx", "slides.pptx", "old.doc", "old.xls", "old.ppt",
                         "notes.odt", "calc.ods", "deck.odp", "draw.odg", "memo.rtf")) {
            assertTrue(n, isOfficeDoc(n))
            assertFalse(n, isArchive(n))
        }
        for (n in listOf("photo.jpg", "notes.txt", "data.zip", "video.mp4", "doc.pdf")) {
            assertFalse(n, isOfficeDoc(n))
        }
        // The office MIME types are spelled out in the app (no reliance on the device's MimeTypeMap).
        assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document", mimeTypeOf("report.docx"))
        assertEquals("application/vnd.oasis.opendocument.spreadsheet", mimeTypeOf("calc.ods"))
    }

    @Test
    fun transportStreamExtensionIsOnlyVideo() {
        // ".ts" is MPEG-TS video and TypeScript; it must not be in the text set as well.
        assertTrue(isVideo("clip.ts"))
        assertFalse(isText("clip.ts"))
        assertTrue(isText("app.tsx"))
    }

    @Test fun apkPlusCountsAsAnInstallableBundle() {
        assertTrue(isApkPackage("Demo.apk"))
        assertTrue(isApkPackage("Demo.apks"))
        assertTrue(isApkPackage("Demo 1.0 (com.x).apk+"))
        assertTrue(isApkPackage("DEMO.APK+"))
        assertTrue(isApkBundle("Demo.apk+"))
        assertTrue(isApkBundle("Demo.apks"))
        assertFalse(isApkBundle("Demo.apk"))
        assertFalse(isApkPackage("Demo.zip"))
    }
}
