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
}
