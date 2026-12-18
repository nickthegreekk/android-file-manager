package com.nikosm.filemanager.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.sync.SyncIndex
import com.nikosm.filemanager.sync.SyncIndexEntry
import com.nikosm.filemanager.sync.SyncSide

/**
 * What each path looked like after its last successful transfer, per pair and **per side** — one
 * table, in SQLite.
 *
 * Per side because the two filesystems do not agree on mtime: on the phone FUSE reported `.377`
 * for a file Samba reported as `…000`, and a shared value made the engine re-upload a 200 MB file
 * on every run. The engine compares each side against its own row.
 *
 * Deliberately *not* Room: one table, and Room would add KSP and a code-generation step for no
 * query this cannot express in SQL.
 *
 * The index is **rebuildable**: if it is lost the engine re-compares everything and re-transfers
 * what differs. Expensive, never destructive. Schema changes still migrate in place where possible
 * (v1 → v2 keeps the rows by copying the single mtime to both sides).
 */
class SqliteSyncIndex(
    context: Context,
    private val pairId: String,
) : SQLiteOpenHelper(context, DB_NAME, null, VERSION), SyncIndex {

    private fun createSchema(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE (
                $COL_PAIR TEXT NOT NULL,
                $COL_PATH TEXT NOT NULL,
                $COL_LOCAL_SIZE INTEGER NOT NULL,
                $COL_LOCAL_MTIME INTEGER NOT NULL,
                $COL_LOCAL_ID TEXT,
                $COL_REMOTE_SIZE INTEGER NOT NULL,
                $COL_REMOTE_MTIME INTEGER NOT NULL,
                $COL_REMOTE_ID TEXT,
                PRIMARY KEY ($COL_PAIR, $COL_PATH)
            )
            """.trimIndent(),
        )
    }

    override fun onCreate(db: SQLiteDatabase) = createSchema(db)

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            // v1 had one size/mtime/file_id per path. Copy it to both sides: the pre-v2 engine only
            // got rows right when both sides matched, so this is the best record there is.
            db.execSQL("ALTER TABLE $TABLE RENAME TO ${TABLE}_v1")
            createSchema(db)
            db.execSQL(
                """
                INSERT INTO $TABLE (
                    $COL_PAIR, $COL_PATH,
                    $COL_LOCAL_SIZE, $COL_LOCAL_MTIME, $COL_LOCAL_ID,
                    $COL_REMOTE_SIZE, $COL_REMOTE_MTIME, $COL_REMOTE_ID
                )
                SELECT $COL_PAIR, $COL_PATH,
                       size, mtime, file_id,
                       size, mtime, file_id
                FROM ${TABLE}_v1
                """.trimIndent(),
            )
            db.execSQL("DROP TABLE ${TABLE}_v1")
        }
        // A future v3 adds its own `if (oldVersion < 3) { ... }` step here, in order.
    }

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // The index is rebuildable: a database written by a newer build is simply recreated and
        // the next sync re-compares everything instead of crashing on missing columns.
        db.execSQL("DROP TABLE IF EXISTS $TABLE")
        createSchema(db)
    }

    override fun entries(): Collection<SyncIndexEntry> {
        val out = ArrayList<SyncIndexEntry>()
        readableDatabase
            .query(
                TABLE,
                arrayOf(
                    COL_PATH,
                    COL_LOCAL_SIZE, COL_LOCAL_MTIME, COL_LOCAL_ID,
                    COL_REMOTE_SIZE, COL_REMOTE_MTIME, COL_REMOTE_ID,
                ),
                "$COL_PAIR = ?",
                arrayOf(pairId),
                null,
                null,
                null,
            )
            .use { cursor ->
                while (cursor.moveToNext()) {
                    out += SyncIndexEntry(
                        path = FsPath.of(cursor.getString(0)),
                        local = SyncSide(
                            size = cursor.getLong(1),
                            mtimeMillis = cursor.getLong(2),
                            fileId = if (cursor.isNull(3)) null else cursor.getString(3),
                        ),
                        remote = SyncSide(
                            size = cursor.getLong(4),
                            mtimeMillis = cursor.getLong(5),
                            fileId = if (cursor.isNull(6)) null else cursor.getString(6),
                        ),
                    )
                }
            }
        return out
    }

    override fun upsert(entry: SyncIndexEntry) {
        val values = ContentValues().apply {
            put(COL_PAIR, pairId)
            put(COL_PATH, entry.path.toString())
            put(COL_LOCAL_SIZE, entry.local.size)
            put(COL_LOCAL_MTIME, entry.local.mtimeMillis)
            put(COL_LOCAL_ID, entry.local.fileId)
            put(COL_REMOTE_SIZE, entry.remote.size)
            put(COL_REMOTE_MTIME, entry.remote.mtimeMillis)
            put(COL_REMOTE_ID, entry.remote.fileId)
        }
        writableDatabase.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun remove(path: FsPath) {
        writableDatabase.delete(TABLE, "$COL_PAIR = ? AND $COL_PATH = ?", arrayOf(pairId, path.toString()))
    }

    override fun removeAll(paths: Collection<FsPath>) {
        if (paths.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (path in paths) {
                db.delete(TABLE, "$COL_PAIR = ? AND $COL_PATH = ?", arrayOf(pairId, path.toString()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    companion object {
        private const val DB_NAME = "sync-index.db"
        private const val VERSION = 2
        private const val TABLE = "index_entry"
        private const val COL_PAIR = "pair_id"
        private const val COL_PATH = "path"
        private const val COL_LOCAL_SIZE = "local_size"
        private const val COL_LOCAL_MTIME = "local_mtime"
        private const val COL_LOCAL_ID = "local_file_id"
        private const val COL_REMOTE_SIZE = "remote_size"
        private const val COL_REMOTE_MTIME = "remote_mtime"
        private const val COL_REMOTE_ID = "remote_file_id"
    }
}
