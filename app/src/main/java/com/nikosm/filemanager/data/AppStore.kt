package com.nikosm.filemanager.data

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.sync.ConflictPolicy
import com.nikosm.filemanager.sync.SyncMode
import com.nikosm.filemanager.sync.UnresolvedConflict

/**
 * Storages and sync pairs in SQLite; passwords in [EncryptedSharedPreferences] (Android Keystore-backed master
 * key), keyed by storage id. Passwords are never stored next to the config and never logged.
 */
class AppStore(context: Context) {

    private val app = context.applicationContext
    val appContext: Context get() = app
    private val helper: Helper get() = sharedHelper(app)
    private val prefs: SharedPreferences get() = sharedPrefs(app)

    companion object {
        // One SQLite helper and one Keystore-backed prefs per process. AppStore(context) is built
        // in many places (thumbnails, copier, screens) and each new instance used to create another
        // unclosed SQLiteOpenHelper and re-run the Keystore setup.
        @Volatile
        private var sharedHelperInstance: Helper? = null

        @Volatile
        private var sharedPrefsInstance: SharedPreferences? = null

        private fun sharedHelper(app: Context): Helper =
            sharedHelperInstance ?: synchronized(this) {
                sharedHelperInstance ?: Helper(app).also { sharedHelperInstance = it }
            }

        private fun sharedPrefs(app: Context): SharedPreferences =
            sharedPrefsInstance ?: synchronized(this) {
                sharedPrefsInstance ?: EncryptedSharedPreferences.create(
                    app,
                    "secrets",
                    MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                ).also { sharedPrefsInstance = it }
            }
    }

    fun storages(): List<Storage> =
        helper.readableDatabase.query("storage", null, null, null, null, null, "name COLLATE NOCASE").use { c ->
            val out = ArrayList<Storage>()
            while (c.moveToNext()) {
                out += Storage(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    name = c.getString(c.getColumnIndexOrThrow("name")),
                    kind = StorageKind.valueOf(c.getString(c.getColumnIndexOrThrow("kind"))),
                    host = c.getString(c.getColumnIndexOrThrow("host")),
                    port = c.getInt(c.getColumnIndexOrThrow("port")),
                    share = c.getString(c.getColumnIndexOrThrow("share")),
                    username = c.getString(c.getColumnIndexOrThrow("username")),
                )
            }
            out
        }

    fun storage(id: String): Storage? = storages().firstOrNull { it.id == id }

    fun saveStorage(storage: Storage, String: String) {
        val values = ContentValues().apply {
            put("id", storage.id)
            put("name", storage.name)
            put("kind", storage.kind.name)
            put("host", storage.host)
            put("port", storage.port)
            put("share", storage.share)
            put("username", storage.username)
        }
        helper.writableDatabase.insertWithOnConflict("storage", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        prefs.edit().putString("pw_${storage.id}", String).apply()
    }

    fun storagePassword(storageId: String): String = prefs.getString("pw_$storageId", "") ?: ""

    /** The saved ed25519 private key (OpenSSH PEM) for an SFTP storage, or null for password auth. */
    fun sftpKey(storageId: String): String? = prefs.getString("key_$storageId", null)

    fun setSftpKey(storageId: String, pem: String?) {
        val ed = prefs.edit()
        if (pem == null) ed.remove("key_$storageId") else ed.putString("key_$storageId", pem)
        ed.apply()
    }

    /** All secret entries (storage passwords, SFTP keys) — used only by the encrypted backup. */
    fun secretsSnapshot(): Map<String, String> =
        prefs.all.mapNotNull { (k, v) -> (v as? String?)?.let { k to it } }.toMap()

    fun putSecret(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    /** One saved secret by key, or null when unset (used for the Immich session). */
    fun secret(key: String): String? = prefs.getString(key, null)

    fun removeSecret(key: String) {
        prefs.edit().remove(key).apply()
    }

    /** Inserts a bookmark keeping its id (restore path; [addBookmark] always mints a new id). */
    fun saveBookmark(bookmark: Bookmark) {
        val values = ContentValues().apply {
            put("id", bookmark.id)
            put("name", bookmark.name)
            put("storage_id", bookmark.storageId)
            put("path", bookmark.path.toString())
        }
        helper.writableDatabase.insertWithOnConflict("bookmark", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteStorage(id: String) {
        // Sync pairs belong to the storage: remove them and their scheduled WorkManager jobs too,
        // or the worker would keep waking up for a storage that no longer exists.
        for (pair in pairs().filter { it.storageId == id }) {
            SyncScheduler.cancel(app, pair.id)
            deletePair(pair.id)
        }
        helper.writableDatabase.delete("storage", "id = ?", arrayOf(id))
        helper.writableDatabase.delete("bookmark", "storage_id = ?", arrayOf(id))
        prefs.edit().remove("pw_$id").remove("key_$id").apply()
    }

    fun bookmarks(): List<Bookmark> =
        helper.readableDatabase.query("bookmark", null, null, null, null, null, "name COLLATE NOCASE").use { c ->
            val out = ArrayList<Bookmark>()
            while (c.moveToNext()) {
                out += Bookmark(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    name = c.getString(c.getColumnIndexOrThrow("name")),
                    storageId = c.getString(c.getColumnIndexOrThrow("storage_id")),
                    path = FsPath.of(c.getString(c.getColumnIndexOrThrow("path"))),
                )
            }
            out
        }

    /** Adds a bookmark for [path] on [storageId]; returns it so the caller can report it. */
    fun addBookmark(name: String, storageId: String, path: FsPath): Bookmark {
        val bookmark = Bookmark(java.util.UUID.randomUUID().toString(), name, storageId, path)
        val values = ContentValues().apply {
            put("id", bookmark.id)
            put("name", bookmark.name)
            put("storage_id", bookmark.storageId)
            put("path", bookmark.path.toString())
        }
        helper.writableDatabase.insertWithOnConflict("bookmark", null, values, SQLiteDatabase.CONFLICT_REPLACE)
        return bookmark
    }

    fun deleteBookmark(id: String) {
        helper.writableDatabase.delete("bookmark", "id = ?", arrayOf(id))
    }

    fun trashEntries(): List<TrashEntry> =
        helper.readableDatabase.query("trash", null, null, null, null, null, "deleted_at DESC").use { c ->
            val out = ArrayList<TrashEntry>()
            while (c.moveToNext()) {
                out += TrashEntry(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    name = c.getString(c.getColumnIndexOrThrow("name")),
                    storageId = c.getString(c.getColumnIndexOrThrow("storage_id")),
                    storageName = c.getString(c.getColumnIndexOrThrow("storage_name")),
                    originalPath = c.getString(c.getColumnIndexOrThrow("original_path")),
                    isDirectory = c.getInt(c.getColumnIndexOrThrow("is_dir")) != 0,
                    size = c.getLong(c.getColumnIndexOrThrow("size")),
                    deletedAt = c.getLong(c.getColumnIndexOrThrow("deleted_at")),
                )
            }
            out
        }

    fun addTrashEntry(entry: TrashEntry) {
        val values = ContentValues().apply {
            put("id", entry.id)
            put("name", entry.name)
            put("storage_id", entry.storageId)
            put("storage_name", entry.storageName)
            put("original_path", entry.originalPath)
            put("is_dir", if (entry.isDirectory) 1 else 0)
            put("size", entry.size)
            put("deleted_at", entry.deletedAt)
        }
        helper.writableDatabase.insertWithOnConflict("trash", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteTrashEntry(id: String) {
        helper.writableDatabase.delete("trash", "id = ?", arrayOf(id))
    }

    fun clearTrashEntries() {
        helper.writableDatabase.delete("trash", null, null)
    }

    fun pairs(): List<PairConfig> =
        helper.readableDatabase.query("sync_pair", null, null, null, null, null, "name COLLATE NOCASE").use { c ->
            val out = ArrayList<PairConfig>()
            while (c.moveToNext()) {
                out += PairConfig(
                    id = c.getString(c.getColumnIndexOrThrow("id")),
                    name = c.getString(c.getColumnIndexOrThrow("name")),
                    storageId = c.getString(c.getColumnIndexOrThrow("storage_id")),
                    remotePath = c.getString(c.getColumnIndexOrThrow("remote_path")),
                    localFolder = c.getString(c.getColumnIndexOrThrow("local_folder")),
                    mode = SyncMode.valueOf(c.getString(c.getColumnIndexOrThrow("mode"))),
                    propagateDeletes = c.getInt(c.getColumnIndexOrThrow("propagate_deletes")) != 0,
                    autoSync = c.getInt(c.getColumnIndexOrThrow("auto_sync")) != 0,
                    intervalMinutes = c.getInt(c.getColumnIndexOrThrow("interval_minutes")),
                    conflictPolicy = runCatching {
                        ConflictPolicy.valueOf(c.getString(c.getColumnIndexOrThrow("conflict_policy")))
                    }.getOrDefault(ConflictPolicy.KEEP_BOTH),
                )
            }
            out
        }

    fun pair(id: String): PairConfig? = pairs().firstOrNull { it.id == id }

    fun savePair(pair: PairConfig) {
        val values = ContentValues().apply {
            put("id", pair.id)
            put("name", pair.name)
            put("storage_id", pair.storageId)
            put("remote_path", pair.remotePath)
            put("local_folder", pair.localFolder)
            put("mode", pair.mode.name)
            put("propagate_deletes", if (pair.propagateDeletes) 1 else 0)
            put("auto_sync", if (pair.autoSync) 1 else 0)
            put("interval_minutes", pair.intervalMinutes)
            put("conflict_policy", pair.conflictPolicy.name)
        }
        helper.writableDatabase.insertWithOnConflict("sync_pair", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deletePair(id: String) {
        helper.writableDatabase.delete("sync_pair", "id = ?", arrayOf(id))
        deleteConflictsForPair(id)
    }

    /** Paths an ASK-policy run left alone, waiting for the user's KEEP_LOCAL / KEEP_REMOTE / KEEP_BOTH. */
    fun conflicts(pairId: String): List<PendingConflict> =
        helper.readableDatabase.query(
            "sync_conflict", null, "pair_id = ?", arrayOf(pairId), null, null, "path COLLATE NOCASE",
        ).use { c ->
            val out = ArrayList<PendingConflict>()
            while (c.moveToNext()) {
                out += PendingConflict(
                    path = c.getString(c.getColumnIndexOrThrow("path")),
                    detectedAt = c.getLong(c.getColumnIndexOrThrow("detected_at")),
                    localSize = c.getLong(c.getColumnIndexOrThrow("local_size")),
                    localMtimeMillis = c.getLong(c.getColumnIndexOrThrow("local_mtime")),
                    remoteSize = c.getLong(c.getColumnIndexOrThrow("remote_size")),
                    remoteMtimeMillis = c.getLong(c.getColumnIndexOrThrow("remote_mtime")),
                )
            }
            out
        }

    /** Replaces the pending-conflict list of a pair with what the last run left unresolved. */
    fun replaceConflicts(pairId: String, unresolved: Collection<UnresolvedConflict>) {
        val db = helper.writableDatabase
        val old = conflicts(pairId).associate { it.path to it.detectedAt }
        db.beginTransaction()
        try {
            db.delete("sync_conflict", "pair_id = ?", arrayOf(pairId))
            val now = System.currentTimeMillis()
            for (c in unresolved) {
                val key = c.path.toString()
                val values = ContentValues().apply {
                    put("pair_id", pairId)
                    put("path", key)
                    put("detected_at", old[key] ?: now)
                    put("local_size", c.localSize)
                    put("local_mtime", c.localMtimeMillis)
                    put("remote_size", c.remoteSize)
                    put("remote_mtime", c.remoteMtimeMillis)
                }
                db.insertWithOnConflict("sync_conflict", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteConflict(pairId: String, path: String) {
        helper.writableDatabase.delete("sync_conflict", "pair_id = ? AND path = ?", arrayOf(pairId, path))
    }

    fun deleteConflictsForPair(pairId: String) {
        helper.writableDatabase.delete("sync_conflict", "pair_id = ?", arrayOf(pairId))
    }

    private class Helper(context: Context) : SQLiteOpenHelper(context, "app.db", null, 6) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE storage (
                    id TEXT PRIMARY KEY, name TEXT NOT NULL, kind TEXT NOT NULL,
                    host TEXT NOT NULL, port INTEGER NOT NULL, share TEXT NOT NULL, username TEXT NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE sync_pair (
                    id TEXT PRIMARY KEY, name TEXT NOT NULL, storage_id TEXT NOT NULL,
                    remote_path TEXT NOT NULL, local_folder TEXT NOT NULL,
                    mode TEXT NOT NULL, propagate_deletes INTEGER NOT NULL,
                    auto_sync INTEGER NOT NULL DEFAULT 0, interval_minutes INTEGER NOT NULL DEFAULT 720,
                    conflict_policy TEXT NOT NULL DEFAULT 'KEEP_BOTH'
                )
                """.trimIndent(),
            )
            db.execSQL(
                """
                CREATE TABLE bookmark (
                    id TEXT PRIMARY KEY, name TEXT NOT NULL, storage_id TEXT NOT NULL, path TEXT NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(TRASH_TABLE)
            db.execSQL(CONFLICT_TABLE)
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE sync_pair ADD COLUMN auto_sync INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE sync_pair ADD COLUMN interval_minutes INTEGER NOT NULL DEFAULT 720")
            }
            if (oldVersion < 3) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS bookmark (" +
                        "id TEXT PRIMARY KEY, name TEXT NOT NULL, storage_id TEXT NOT NULL, path TEXT NOT NULL)",
                )
            }
            if (oldVersion < 4) {
                db.execSQL(TRASH_TABLE)
            }
            if (oldVersion < 5) {
                db.execSQL("ALTER TABLE sync_pair ADD COLUMN conflict_policy TEXT NOT NULL DEFAULT 'KEEP_BOTH'")
                db.execSQL(CONFLICT_TABLE)
            }
            if (oldVersion < 6) {
                db.execSQL("ALTER TABLE sync_conflict ADD COLUMN local_size INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE sync_conflict ADD COLUMN local_mtime INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE sync_conflict ADD COLUMN remote_size INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE sync_conflict ADD COLUMN remote_mtime INTEGER NOT NULL DEFAULT 0")
            }
        }

        companion object {
            const val TRASH_TABLE =
                "CREATE TABLE IF NOT EXISTS trash (" +
                    "id TEXT PRIMARY KEY, name TEXT NOT NULL, storage_id TEXT NOT NULL, " +
                    "storage_name TEXT NOT NULL, original_path TEXT NOT NULL, is_dir INTEGER NOT NULL, " +
                    "size INTEGER NOT NULL, deleted_at INTEGER NOT NULL)"

            const val CONFLICT_TABLE =
                "CREATE TABLE IF NOT EXISTS sync_conflict (" +
                    "pair_id TEXT NOT NULL, path TEXT NOT NULL, detected_at INTEGER NOT NULL, " +
                    "local_size INTEGER NOT NULL DEFAULT 0, local_mtime INTEGER NOT NULL DEFAULT 0, " +
                    "remote_size INTEGER NOT NULL DEFAULT 0, remote_mtime INTEGER NOT NULL DEFAULT 0, " +
                    "PRIMARY KEY (pair_id, path))"
        }
    }
}
