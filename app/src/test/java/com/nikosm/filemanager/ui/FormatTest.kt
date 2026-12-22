package com.nikosm.filemanager.ui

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
}
