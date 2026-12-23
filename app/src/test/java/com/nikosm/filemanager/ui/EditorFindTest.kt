package com.nikosm.filemanager.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class EditorFindTest {
    @Test
    fun findsCaseInsensitiveNonOverlappingMatches() {
        val t = "One two ONE one\none"
        assertEquals(listOf(0, 8, 12, 16), findMatches(t, "one"))
        assertEquals(listOf(0, 8, 12, 16), findMatches(t, "ONE"))
        assertEquals(listOf(0), findMatches("aaa", "aa"))
        assertEquals(emptyList<Int>(), findMatches(t, ""))
        assertEquals(emptyList<Int>(), findMatches(t, "zzz"))
        assertEquals(emptyList<Int>(), findMatches("", "a"))
    }
}
