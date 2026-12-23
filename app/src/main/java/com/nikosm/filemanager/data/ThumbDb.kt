package com.nikosm.filemanager.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase

/**
 * SQLite store for cached thumbnails: one row per thumbnail (key → encoded blob) in
 * `databases/thumbs.db`, instead of loose image files in the app's files directory.
 *
 * Used by the browser / media / Immich thumbnail caches. Rows are keyed by a hash of storage,
 * path, size and mtime (or `immich:<assetId>`), and carry the last-used time so stale rows can be
 * dropped. The table is bounded by age and total size; auto_vacuum FULL hands freed pages back.
 */
object ThumbDb {
    private const val NAME = "thumbs.db"
    private const val VERSION = 1
    private val lock = Any()
    private var db: SQLiteDatabase? = null

    @Synchronized
    private fun open(context: Context): SQLiteDatabase {
        db?.let { if (it.isOpen) return it }
        val app = context.applicationContext
        val file = app.getDatabasePath(NAME)
        file.parentFile?.let { if (!it.exists()) it.mkdirs() }
        val opened = SQLiteDatabase.openOrCreateDatabase(file, null)
        val version = opened.rawQuery("PRAGMA user_version", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
        if (version < VERSION) {
            if (version < 1) {
                opened.execSQL("PRAGMA auto_vacuum = FULL")
                opened.execSQL(
                    "CREATE TABLE IF NOT EXISTS thumbs (" +
                        "key TEXT PRIMARY KEY NOT NULL, " +
                        "data BLOB NOT NULL, " +
                        "bytes INTEGER NOT NULL, " +
                        "used INTEGER NOT NULL)",
                )
                opened.execSQL("CREATE INDEX IF NOT EXISTS idx_thumbs_used ON thumbs(used)")
            }
            opened.execSQL("PRAGMA user_version = $VERSION")
        }
        db = opened
        return opened
    }

    /** The stored blob for [key], or null; marks the row as used now. A broken read drops the row. */
    fun get(context: Context, key: String): ByteArray? {
        val d = runCatching { open(context) }.getOrNull() ?: return null
        return synchronized(lock) {
            runCatching {
                val c = d.rawQuery("SELECT data, used FROM thumbs WHERE key = ?", arrayOf(key))
                try {
                    if (!c.moveToFirst()) return@synchronized null
                    val blob = c.getBlob(0)
                    val now = System.currentTimeMillis()
                    if (now - c.getLong(1) > 60_000) {
                        d.execSQL("UPDATE thumbs SET used = ? WHERE key = ?", arrayOf<Any>(now, key))
                    }
                    blob
                } catch (e: Exception) {
                    runCatching { d.execSQL("DELETE FROM thumbs WHERE key = ?", arrayOf(key)) }
                    null
                } finally {
                    c.close()
                }
            }.getOrNull()
        }
    }

    /** Stores [data] under [key], replacing any previous row. */
    fun put(context: Context, key: String, data: ByteArray) {
        val d = runCatching { open(context) }.getOrNull() ?: return
        synchronized(lock) {
            runCatching {
                d.execSQL(
                    "INSERT OR REPLACE INTO thumbs (key, data, bytes, used) VALUES (?, ?, ?, ?)",
                    arrayOf(key, data, data.size.toLong(), System.currentTimeMillis()),
                )
            }
        }
    }

    /** Sum of the stored thumbnail blobs in bytes (0 when the database is empty or unreadable). */
    fun totalBytes(context: Context): Long {
        val d = runCatching { open(context) }.getOrNull() ?: return 0L
        synchronized(lock) {
            return runCatching {
                d.rawQuery("SELECT COALESCE(SUM(bytes), 0) FROM thumbs", null).use { c ->
                    if (c.moveToFirst()) c.getLong(0) else 0L
                }
            }.getOrDefault(0L)
        }
    }

    /** Drops every cached thumbnail (the rows are rebuilt on demand). */
    fun clear(context: Context) {
        val d = runCatching { open(context) }.getOrNull() ?: return
        synchronized(lock) {
            runCatching {
                d.execSQL("DELETE FROM thumbs")
            }
        }
    }


    fun delete(context: Context, key: String) {
        val d = runCatching { open(context) }.getOrNull() ?: return
        synchronized(lock) {
            runCatching { d.execSQL("DELETE FROM thumbs WHERE key = ?", arrayOf(key)) }
        }
    }

    /**
     * Drops rows unused for longer than [maxAgeMillis], then the least recently used ones until the
     * remaining rows hold at most [maxBytes] of blobs.
     */
    fun prune(context: Context, maxBytes: Long, maxAgeMillis: Long) {
        val d = runCatching { open(context) }.getOrNull() ?: return
        synchronized(lock) {
            runCatching {
                val now = System.currentTimeMillis()
                d.execSQL("DELETE FROM thumbs WHERE used < ?", arrayOf(now - maxAgeMillis))
                val total = d.rawQuery("SELECT COALESCE(SUM(bytes), 0) FROM thumbs", null).use { c ->
                    if (c.moveToFirst()) c.getLong(0) else 0L
                }
                if (total > maxBytes) {
                    val oldest = ArrayList<Pair<String, Long>>()
                    d.rawQuery("SELECT key, bytes FROM thumbs ORDER BY used ASC", null).use { c ->
                        while (c.moveToNext()) oldest += c.getString(0) to c.getLong(1)
                    }
                    var excess = total - maxBytes
                    for ((k, b) in oldest) {
                        if (excess <= 0) break
                        d.execSQL("DELETE FROM thumbs WHERE key = ?", arrayOf(k))
                        excess -= b
                    }
                }
            }
        }
    }
}
