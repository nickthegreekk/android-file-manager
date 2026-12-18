package com.nikosm.filemanager.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LruMapTest {
    @Test fun evictsTheLeastRecentlyUsedEntry() {
        val map = LruMap<String, Int>(2)
        map["a"] = 1
        map["b"] = 2
        assertEquals(1, map["a"])      // a is now the most recent
        map["c"] = 3                   // b is the least recent → evicted
        assertFalse(map.containsKey("b"))
        assertTrue(map.containsKey("a"))
        assertEquals(2, map.size)
    }
}
