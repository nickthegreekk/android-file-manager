package com.nikosm.filemanager.backup

import android.content.Context
import android.net.Uri
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.Bookmark
import com.nikosm.filemanager.data.PairConfig
import com.nikosm.filemanager.data.Prefs
import com.nikosm.filemanager.data.Storage
import com.nikosm.filemanager.data.StorageKind
import com.nikosm.filemanager.data.SyncScheduler
import com.nikosm.filemanager.fs.FsPath
import com.nikosm.filemanager.sync.ConflictPolicy
import com.nikosm.filemanager.sync.SyncMode
import com.nikosm.filemanager.vault.AesGcm
import com.nikosm.filemanager.vault.Kdf
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.SecureRandom

/**
 * Encrypted settings/credentials backup.
 *
 * File layout: "FMBKUP01" | version (1) | PBKDF2 iterations (4, big-endian) | salt (16) | nonce (12) | AES-256-GCM ciphertext.
 * The header bytes are authenticated as AAD. The plaintext is a JSON document with prefs, storages + passwords,
 * SFTP keys, sync pairs, bookmarks and SSH host-key pins. Restore merges by id; nothing existing is deleted.
 */
object BackupManager {
    const val EXT = "fmbk"
    private const val VERSION = 1
    private val MAGIC = "FMBKUP01".encodeToByteArray()
    private val AAD_PREFIX = "filemanager-backup:".encodeToByteArray()
    private val rnd = SecureRandom()

    class BadBackup : Exception()

    data class Summary(
        val storages: Int,
        val pairs: Int,
        val bookmarks: Int,
        val secrets: Int,
        val pins: Int,
    )

    /**
     * The encrypted backup file for [plain]: "FMBKUP01" | version (1) | PBKDF2 iterations (4) |
     * salt (16) | nonce (12) | AES-256-GCM ciphertext. The AAD is [AAD_PREFIX] + the header before
     * the nonce (magic, version, iterations, salt); the nonce itself is authenticated by GCM.
     */
    internal fun encryptBytes(plain: ByteArray, password: String, iterations: Int = Kdf.DEFAULT_ITERATIONS): ByteArray {
        val salt = Kdf.newSalt()
        val nonce = ByteArray(AesGcm.NONCE_BYTES).also { rnd.nextBytes(it) }
        val header = ByteArrayOutputStream().apply {
            write(MAGIC)
            write(VERSION)
            write(byteArrayOf((iterations ushr 24).toByte(), (iterations ushr 16).toByte(), (iterations ushr 8).toByte(), iterations.toByte()))
            write(salt)
        }.toByteArray()
        val key = Kdf.deriveKey(password, salt, iterations)
        val ct = AesGcm.seal(key, nonce, plain, AAD_PREFIX + header)
        return header + nonce + ct
    }

    /**
     * Decrypts backup bytes to the JSON plaintext, or throws [BadBackup]. The AAD must be
     * [AAD_PREFIX] + the header BEFORE the nonce (the 29 bytes export signed) — including the
     * nonce there made every restore fail with a tag mismatch ("wrong password or not a backup
     * file") even with the right password.
     */
    internal fun decryptBytes(bytes: ByteArray, password: String): ByteArray {
        val min = MAGIC.size + 1 + 4 + Kdf.SALT_BYTES + AesGcm.NONCE_BYTES + AesGcm.TAG_BYTES
        if (bytes.size < min) throw BadBackup()
        for (i in MAGIC.indices) if (bytes[i] != MAGIC[i]) throw BadBackup()
        var p = MAGIC.size
        val ver = bytes[p].toInt() and 0xff
        p++
        if (ver != VERSION) throw BadBackup()
        val iters = ((bytes[p].toInt() and 0xff) shl 24) or ((bytes[p + 1].toInt() and 0xff) shl 16) or
            ((bytes[p + 2].toInt() and 0xff) shl 8) or (bytes[p + 3].toInt() and 0xff)
        p += 4
        if (iters < 100_000) throw BadBackup()
        val headerEnd = p + Kdf.SALT_BYTES
        if (bytes.size < headerEnd + AesGcm.NONCE_BYTES + AesGcm.TAG_BYTES) throw BadBackup()
        val salt = bytes.copyOfRange(p, headerEnd)
        val header = bytes.copyOfRange(0, headerEnd)
        val nonce = bytes.copyOfRange(headerEnd, headerEnd + AesGcm.NONCE_BYTES)
        val ct = bytes.copyOfRange(headerEnd + AesGcm.NONCE_BYTES, bytes.size)
        val key = Kdf.deriveKey(password, salt, iters)
        return try {
            AesGcm.open(key, nonce, ct, AAD_PREFIX + header)
        } catch (e: Exception) {
            throw BadBackup()
        }
    }

    fun export(context: Context, uri: Uri, password: String) {
        val plain = buildJson(context).toString().encodeToByteArray()
        val bytes = encryptBytes(plain, password)
        // "wt" truncates: overwriting a longer backup file would otherwise leave trailing bytes.
        context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) }
            ?: throw IllegalStateException("cannot open output")
    }

    fun restore(context: Context, uri: Uri, password: String): Summary {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw BadBackup()
        return restoreBytes(context, bytes, password)
    }

    fun restoreBytes(context: Context, bytes: ByteArray, password: String): Summary {
        val plain = decryptBytes(bytes, password)
        val root = try {
            JSONObject(String(plain, Charsets.UTF_8))
        } catch (e: Exception) {
            throw BadBackup()
        }
        return apply(context, root)
    }

    private fun buildJson(context: Context): JSONObject {
        val store = AppStore(context)
        val root = JSONObject()

        val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE).all
        val pj = JSONObject()
        for ((k, v) in prefs) {
            when (v) {
                is Boolean, is String, is Int, is Long -> pj.put(k, v)
                is Float -> pj.put(k, v.toString())
            }
        }
        root.put("prefs", pj)

        val st = org.json.JSONArray()
        for (s in store.storages()) {
            st.put(JSONObject().apply {
                put("id", s.id)
                put("name", s.name)
                put("kind", s.kind.name)
                put("host", s.host)
                put("port", s.port)
                put("share", s.share)
                put("username", s.username)
                put("pw", store.storagePassword(s.id))
            })
        }
        root.put("storages", st)

        val sec = JSONObject()
        for ((k, v) in store.secretsSnapshot()) sec.put(k, v)
        root.put("secrets", sec)

        val pairs = org.json.JSONArray()
        for (p in store.pairs()) {
            pairs.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("storageId", p.storageId)
                put("remotePath", p.remotePath)
                put("localFolder", p.localFolder)
                put("mode", p.mode.name)
                put("propagateDeletes", p.propagateDeletes)
                put("autoSync", p.autoSync)
                put("intervalMinutes", p.intervalMinutes)
                put("conflictPolicy", p.conflictPolicy.name)
            })
        }
        root.put("pairs", pairs)

        val bm = org.json.JSONArray()
        for (b in store.bookmarks()) {
            bm.put(JSONObject().apply {
                put("id", b.id)
                put("name", b.name)
                put("storageId", b.storageId)
                put("path", b.path.toString())
            })
        }
        root.put("bookmarks", bm)

        val pins = JSONObject()
        for ((k, v) in context.getSharedPreferences("ssh_host_keys", Context.MODE_PRIVATE).all) {
            if (v is String) pins.put(k, v)
        }
        root.put("hostPins", pins)

        return root
    }

    /** True when a restored preference value can be stored as the same kind as the current one. */
    private fun samePrefType(current: Any?, restored: Any?): Boolean = when (current) {
        is Boolean -> restored is Boolean
        is Int -> restored is Int || restored is Long
        is Long -> restored is Int || restored is Long
        is Float -> restored is Number
        is String -> restored is String
        else -> false
    }

    private fun apply(context: Context, root: JSONObject): Summary {
        val store = AppStore(context)

        root.optJSONObject("prefs")?.let { o ->
            val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
            val current = sp.all
            val ed = sp.edit()
            for (k in o.keys()) {
                val v = o.get(k)
                val cur = current[k]
                // Only restore a value whose type matches the setting already on this phone: a
                // mistyped/tampered backup must not make a later getBoolean/getInt throw.
                if (cur != null && !samePrefType(cur, v)) continue
                // Store the value as the type the setting already has (JSON numbers may come back
                // as Int, Long or Double; getLong()/getFloat() would throw on the wrong type).
                when (v) {
                    is Boolean -> ed.putBoolean(k, v)
                    is String -> ed.putString(k, v)
                    is Int -> when (cur) {
                        is Long -> ed.putLong(k, v.toLong())
                        is Float -> ed.putFloat(k, v.toFloat())
                        else -> ed.putInt(k, v)
                    }
                    is Long -> when (cur) {
                        is Int -> ed.putInt(k, v.toInt())
                        is Float -> ed.putFloat(k, v.toFloat())
                        else -> ed.putLong(k, v)
                    }
                    is Double -> when (cur) {
                        is Int -> ed.putInt(k, v.toInt())
                        is Long -> ed.putLong(k, v.toLong())
                        else -> ed.putFloat(k, v.toFloat())
                    }
                }
            }
            ed.apply()
            Prefs.init(context)
        }

        root.optJSONObject("secrets")?.let { o ->
            for (k in o.keys()) store.putSecret(k, o.getString(k))
        }

        var ns = 0
        root.optJSONArray("storages")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val s = Storage(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    kind = StorageKind.valueOf(o.getString("kind")),
                    host = o.getString("host"),
                    port = o.getInt("port"),
                    share = o.optString("share", ""),
                    username = o.getString("username"),
                )
                store.saveStorage(s, o.optString("pw", ""))
                ns++
            }
        }

        var np = 0
        val restoredPairs = ArrayList<PairConfig>()
        root.optJSONArray("pairs")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val pair = PairConfig(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    storageId = o.getString("storageId"),
                    remotePath = o.optString("remotePath", "/"),
                    localFolder = o.optString("localFolder", ""),
                    mode = runCatching { SyncMode.valueOf(o.optString("mode", "TWO_WAY")) }.getOrDefault(SyncMode.TWO_WAY),
                    propagateDeletes = o.optBoolean("propagateDeletes", false),
                    autoSync = o.optBoolean("autoSync", false),
                    intervalMinutes = o.optInt("intervalMinutes", 720),
                    conflictPolicy = runCatching { ConflictPolicy.valueOf(o.optString("conflictPolicy", "KEEP_BOTH")) }.getOrDefault(ConflictPolicy.KEEP_BOTH),
                )
                store.savePair(pair)
                restoredPairs += pair
                np++
            }
        }
        val storeIds = store.storages().map { it.id }.toSet()
        for (p in restoredPairs) {
            if (p.autoSync && p.storageId in storeIds) SyncScheduler.schedule(context, p) else SyncScheduler.cancel(context, p.id)
        }

        var nb = 0
        root.optJSONArray("bookmarks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                store.saveBookmark(
                    Bookmark(
                        id = o.getString("id"),
                        name = o.getString("name"),
                        storageId = o.getString("storageId"),
                        path = FsPath.of(o.optString("path", "/")),
                    )
                )
                nb++
            }
        }

        var npins = 0
        root.optJSONObject("hostPins")?.let { o ->
            val ed = context.getSharedPreferences("ssh_host_keys", Context.MODE_PRIVATE).edit()
            for (k in o.keys()) {
                ed.putString(k, o.getString(k))
                npins++
            }
            ed.apply()
        }

        val nsec = root.optJSONObject("secrets")?.length() ?: 0
        return Summary(ns, np, nb, nsec, npins)
    }
}
