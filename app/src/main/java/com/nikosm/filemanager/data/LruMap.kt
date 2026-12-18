package com.nikosm.filemanager.data

/** A tiny access-order LRU map. Callers synchronize it when shared between threads. */
internal class LruMap<K, V>(private val max: Int) : LinkedHashMap<K, V>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?): Boolean = size > max
}
