package com.nikosm.filemanager.data

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.nikosm.filemanager.sync.SyncMode

/**
 * Storages and sync pairs in SQLite; passwords in [EncryptedSharedPreferences] (Android Keystore-backed master
 * key), keyed by storage id. Passwords are never stored next to the config and never logged.
 */
class AppStore(context: Context) {

    private val app = context.applicationContext
    val appContext: Context get() = app
    private val helper = Helper(app)
    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        app,
        "secrets",
        MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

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

    fun String(storageId: String): String = prefs.getString("pw_$storageId", "") ?: ""

    fun deleteStorage(id: String) {
        helper.writableDatabase.delete("storage", "id = ?", arrayOf(id))
        prefs.edit().remove("pw_$id").apply()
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
        }
        helper.writableDatabase.insertWithOnConflict("sync_pair", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deletePair(id: String) {
        helper.writableDatabase.delete("sync_pair", "id = ?", arrayOf(id))
    }

    private class Helper(context: Context) : SQLiteOpenHelper(context, "app.db", null, 2) {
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
                    auto_sync INTEGER NOT NULL DEFAULT 0, interval_minutes INTEGER NOT NULL DEFAULT 720
                )
                """.trimIndent(),
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
            if (oldVersion < 2) {
                db.execSQL("ALTER TABLE sync_pair ADD COLUMN auto_sync INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE sync_pair ADD COLUMN interval_minutes INTEGER NOT NULL DEFAULT 720")
            }
        }
    }
}
