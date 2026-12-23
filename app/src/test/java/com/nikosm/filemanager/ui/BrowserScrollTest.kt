package com.nikosm.filemanager.ui

import com.nikosm.filemanager.fs.FsPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrowserScrollTest {
    @Test
    fun remembersListAndGridPerStorageAndPath() {
        val a = FsPath.of("Download/s1")
        val ka = BrowserScroll.key("local", a)
        val kb = BrowserScroll.key("local", FsPath.of("Download"))
        assertNotEquals(ka, kb)
        assertNotEquals(ka, BrowserScroll.key("smb:1", a))
        assertNull(BrowserScroll.list(ka))
        BrowserScroll.saveList(ka, 31, 40)
        assertEquals(BrowserScroll.Pos(31, 40), BrowserScroll.list(ka))
        assertNull(BrowserScroll.grid(ka))
        BrowserScroll.saveGrid(ka, 4, 5)
        assertEquals(BrowserScroll.Pos(4, 5), BrowserScroll.grid(ka))
        // Back at the top: the entry is dropped rather than kept as 0/0.
        BrowserScroll.saveList(ka, 0, 0)
        assertNull(BrowserScroll.list(ka))
        BrowserScroll.forget("local", a)
        assertNull(BrowserScroll.grid(ka))
    }
}
