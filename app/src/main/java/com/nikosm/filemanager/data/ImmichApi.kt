package com.nikosm.filemanager.data

import com.nikosm.filemanager.fs.isTimeout
import com.nikosm.filemanager.i18n.Tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.time.OffsetDateTime
import java.util.Locale

/** An Immich call failed; [message] can be shown to the user as is. */
class ImmichException(message: String) : Exception(message)

/** The signed-in Immich account (the password and access token live in the AppStore secrets). */
data class ImmichAccount(val server: String, val email: String, val userName: String)

data class ImmichBucket(val name: String, val timeBucket: String, val count: Int)

data class ImmichAsset(
    val id: String,
    val isVideo: Boolean,
    val name: String,
    val createdAt: Long,
    /** Original file size, or 0 when the listing did not say (fetched lazily with [ImmichApi.originalSize]). */
    val size: Long,
)

/**
 * Read-only client for an Immich server, signed in with email + password.
 *
 * The server address, email, password and the current access token are kept in the AppStore's
 * EncryptedSharedPreferences, so the session survives restarts and travels with the encrypted
 * backup. When a call answers 401 the access token has expired: the client signs in again with
 * the saved email and password and repeats the call once. Nothing here is tied to one address —
 * the server is whatever the user typed (LAN IP, Tailscale name, https domain …).
 */
object ImmichApi {
    /** Storage id the Immich library appears under; FsFactory resolves it to [ImmichFs]. */
    const val STORAGE_ID = "immich"

    private const val K_SERVER = "immich_server"
    private const val K_EMAIL = "immich_email"
    private const val K_PASSWORD = "immich_password"
    private const val K_TOKEN = "immich_access_token"
    private const val K_NAME = "immich_name"
    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 20_000

    /** "192.168.2.45:2283" → "http://192.168.2.45:2283"; trims spaces and trailing slashes. */
    fun normalizeServer(input: String): String {
        var s = input.trim().trimEnd('/')
        if (s.isEmpty()) return s
        if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
        return s
    }

    /** The signed-in account, or null when nobody is signed in. */
    fun account(store: AppStore): ImmichAccount? {
        val server = store.secret(K_SERVER)?.takeIf { it.isNotEmpty() } ?: return null
        val email = store.secret(K_EMAIL)?.takeIf { it.isNotEmpty() } ?: return null
        if (store.secret(K_TOKEN).isNullOrEmpty()) return null
        return ImmichAccount(server, email, store.secret(K_NAME).orEmpty())
    }

    fun signOut(store: AppStore) {
        for (k in listOf(K_SERVER, K_EMAIL, K_PASSWORD, K_TOKEN, K_NAME)) store.removeSecret(k)
        ImmichFs.clearCache()
    }

    /** Signs in with email + password, saves the session and returns the account. */
    suspend fun login(store: AppStore, serverInput: String, email: String, password: String): ImmichAccount =
        withContext(Dispatchers.IO) {
            val server = normalizeServer(serverInput)
            if (server.isEmpty()) throw ImmichException(Tr.t("Server address"))
            val mail = email.trim()
            if (mail.isEmpty()) throw ImmichException(Tr.t("Email"))
            if (password.isEmpty()) throw ImmichException(Tr.t("Password"))
            val body = JSONObject().put("email", mail).put("password", password).toString()
            val conn = open("POST", "$server/api/auth/login", null, body, emptyMap())
            try {
                val code = try {
                    conn.responseCode
                } catch (e: Exception) {
                    throw ImmichException(netMessage(e))
                }
                if (code !in 200..299) throw ImmichException(errorMessage(conn))
                val obj = JSONObject(readText(conn))
                val token = obj.optString("accessToken").orEmpty()
                if (token.isEmpty()) throw ImmichException("Unexpected reply from the server")
                val name = obj.optString("name").orEmpty()
                store.putSecret(K_SERVER, server)
                store.putSecret(K_EMAIL, mail)
                store.putSecret(K_PASSWORD, password)
                store.putSecret(K_TOKEN, token)
                store.putSecret(K_NAME, name)
                ImmichFs.clearCache()
                ImmichAccount(server, mail, name)
            } finally {
                conn.disconnect()
            }
        }

    /** Timeline buckets, one per month, newest first (as the server returns them). */
    suspend fun buckets(store: AppStore): List<ImmichBucket> = withContext(Dispatchers.IO) {
        val arr = asArray(readBody(authorized(store, "GET", "/api/timeline/buckets?size=MONTH")), "buckets")
        val out = ArrayList<ImmichBucket>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val tb = o.optString("timeBucket")
            if (tb.isEmpty()) continue
            out += ImmichBucket(bucketName(tb), tb, o.optInt("count"))
        }
        out
    }

    /** The assets of one timeline bucket. */
    suspend fun bucketAssets(store: AppStore, timeBucket: String): List<ImmichAsset> = withContext(Dispatchers.IO) {
        val enc = URLEncoder.encode(timeBucket, "UTF-8")
        val text = readBody(authorized(store, "GET", "/api/timeline/bucket?size=MONTH&timeBucket=$enc"))
        parseBucket(text)
    }

    /** A small thumbnail (Immich's "thumbnail" size) as raw image bytes. */
    suspend fun thumbnail(store: AppStore, assetId: String): ByteArray = withContext(Dispatchers.IO) {
        val conn = authorized(store, "GET", "/api/assets/$assetId/thumbnail?size=thumbnail")
        try {
            val code = try {
                conn.responseCode
            } catch (e: Exception) {
                throw ImmichException(netMessage(e))
            }
            if (code !in 200..299) throw ImmichException(errorMessage(conn))
            conn.inputStream.use { it.readBytes() }
        } catch (e: ImmichException) {
            throw e
        } catch (e: Exception) {
            throw ImmichException(netMessage(e))
        } finally {
            conn.disconnect()
        }
    }

    /** Byte length of the original, from a one-byte range request (Content-Range: bytes 0-0/total). */
    suspend fun originalSize(store: AppStore, assetId: String): Long = withContext(Dispatchers.IO) {
        val conn = authorized(store, "GET", "/api/assets/$assetId/original", headers = mapOf("Range" to "bytes=0-0"))
        try {
            val code = try {
                conn.responseCode
            } catch (e: Exception) {
                throw ImmichException(netMessage(e))
            }
            if (code !in 200..299) throw ImmichException(errorMessage(conn))
            val cr = conn.getHeaderField("Content-Range") ?: conn.getHeaderField("content-range")
            cr?.substringAfterLast('/')?.trim()?.toLongOrNull()
                ?: conn.contentLengthLong.takeIf { it > 0 }
                ?: 0L
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Streams an asset's original starting at [offset] (a Range request). The returned stream must
     * be read on an IO thread and closed; closing disconnects the HTTP connection.
     */
    suspend fun openOriginal(store: AppStore, assetId: String, offset: Long): InputStream = withContext(Dispatchers.IO) {
        val headers = if (offset > 0) mapOf("Range" to "bytes=$offset-") else emptyMap()
        val conn = authorized(store, "GET", "/api/assets/$assetId/original", headers = headers)
        val code = try {
            conn.responseCode
        } catch (e: Exception) {
            conn.disconnect()
            throw ImmichException(netMessage(e))
        }
        if (code !in 200..299) {
            val msg = errorMessage(conn)
            conn.disconnect()
            throw ImmichException(msg)
        }
        val raw = try {
            conn.inputStream
        } catch (e: Exception) {
            conn.disconnect()
            throw ImmichException(netMessage(e))
        }
        // A proxy or server may answer 200 to a Range request: skip to the offset ourselves.
        if (offset > 0 && code == 200) {
            var left = offset
            while (left > 0) {
                val n = raw.skip(left)
                if (n <= 0) break
                left -= n
            }
        }
        object : FilterInputStream(raw) {
            override fun close() {
                runCatching { super.close() }
                runCatching { conn.disconnect() }
            }
        }
    }

    // ---------- HTTP plumbing ----------

    /** Opens a connection, signs in again once if the answer is 401 (expired token). */
    private fun authorized(
        store: AppStore,
        method: String,
        path: String,
        body: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): HttpURLConnection {
        val server = store.secret(K_SERVER) ?: throw ImmichException("Not signed in")
        val firstToken = store.secret(K_TOKEN)
        var conn = open(method, server + path, firstToken, body, headers)
        val code = try {
            conn.responseCode
        } catch (e: Exception) {
            conn.disconnect()
            throw ImmichException(netMessage(e))
        }
        if (code == 401) {
            runCatching { conn.errorStream?.close() }
            conn.disconnect()
            val token = freshToken(store, firstToken)
            conn = open(method, server + path, token, body, headers)
        }
        return conn
    }

    private val authLock = Any()

    /**
     * Signs in again after a 401. Thumbnails load in parallel, so several requests can hit 401 at
     * once: under [authLock] only the first one logs in; the others see that the stored token has
     * already changed and reuse it instead of each starting their own login.
     */
    private fun freshToken(store: AppStore, failedToken: String?): String = synchronized(authLock) {
        val current = store.secret(K_TOKEN)
        if (!current.isNullOrEmpty() && current != failedToken) return current
        relogin(store)
    }

    private fun relogin(store: AppStore): String {
        val server = store.secret(K_SERVER) ?: throw ImmichException("Not signed in")
        val email = store.secret(K_EMAIL).orEmpty()
        val password = store.secret(K_PASSWORD).orEmpty()
        val body = JSONObject().put("email", email).put("password", password).toString()
        val conn = open("POST", "$server/api/auth/login", null, body, emptyMap())
        try {
            val code = try {
                conn.responseCode
            } catch (e: Exception) {
                throw ImmichException(netMessage(e))
            }
            if (code !in 200..299) throw ImmichException(errorMessage(conn))
            val token = runCatching { JSONObject(readText(conn)).optString("accessToken") }.getOrDefault("")
            if (token.isEmpty()) throw ImmichException("Unexpected reply from the server")
            store.putSecret(K_TOKEN, token)
            return token
        } finally {
            conn.disconnect()
        }
    }

    private fun open(
        method: String,
        url: String,
        token: String?,
        body: String?,
        headers: Map<String, String>,
    ): HttpURLConnection {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "AndroidFileManager")
            if (!token.isNullOrEmpty()) setRequestProperty("Authorization", "Bearer $token")
            for ((k, v) in headers) setRequestProperty(k, v)
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }
        if (body != null) {
            try {
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            } catch (e: Exception) {
                conn.disconnect()
                throw ImmichException(netMessage(e))
            }
        }
        return conn
    }

    private fun readText(conn: HttpURLConnection): String =
        conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }

    private fun readBody(conn: HttpURLConnection): String {
        try {
            val code = try {
                conn.responseCode
            } catch (e: Exception) {
                throw ImmichException(netMessage(e))
            }
            if (code !in 200..299) throw ImmichException(errorMessage(conn))
            return try {
                readText(conn)
            } catch (e: Exception) {
                throw ImmichException(netMessage(e))
            }
        } finally {
            conn.disconnect()
        }
    }

    private fun errorMessage(conn: HttpURLConnection): String {
        val body = runCatching { conn.errorStream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } }.getOrNull().orEmpty()
        val msg = runCatching { JSONObject(body).optString("message") }.getOrNull().orEmpty()
        return when {
            msg.isNotEmpty() -> msg
            conn.responseCode == 401 -> "Authentication failed"
            else -> "HTTP ${conn.responseCode}"
        }
    }

    private fun netMessage(e: Exception): String = when {
        e.isTimeout() -> Tr.t("Connection timed out")
        e is UnknownHostException -> Tr.t("Cannot find the server")
        e is ConnectException -> Tr.t("Cannot connect to the server")
        else -> e.message ?: e::class.simpleName ?: "Network error"
    }

    private fun asArray(text: String, vararg keys: String): JSONArray {
        val t = text.trim()
        if (t.startsWith("[")) return JSONArray(t)
        val o = JSONObject(t)
        for (k in keys) o.optJSONArray(k)?.let { return it }
        return JSONArray()
    }

    private fun bucketName(tb: String): String =
        if (tb.length >= 7 && tb[4] == '-') tb.substring(0, 7) else tb

    /**
     * Parses a bucket response. Current Immich answers with the columnar TimeBucketAssetResponseDto
     * (parallel arrays id[], isImage[], fileCreatedAt[] — no file names), older versions with an
     * array of AssetResponseDto or {assets: [...]}.
     */
    private fun parseBucket(text: String): List<ImmichAsset> {
        val t = text.trim()
        if (t.startsWith("[")) return parseAssetArray(JSONArray(t))
        val o = JSONObject(t)
        val ids = o.optJSONArray("id")
        if (ids != null) {
            val images = o.optJSONArray("isImage")
            val created = o.optJSONArray("fileCreatedAt")
            val originalNames = o.optJSONArray("originalFileName")
            val out = ArrayList<ImmichAsset>(ids.length())
            for (i in 0 until ids.length()) {
                val id = ids.optString(i, "") ?: ""
                if (id.isEmpty()) continue
                val isImage = images?.optBoolean(i, true) ?: true
                val ms = parseIso(created?.optString(i, "") ?: "") ?: 0L
                val stamp = if (ms > 0L) stampName(ms) else String.format(Locale.US, "unknown_%04d", i)
                // The columnar reply carries the real file name too; only fall back to a made-up
                // one when it is missing (the old code ignored even .heic/.mov/.png and the like).
                val rawName = originalNames?.optString(i, "")
                val name = if (!rawName.isNullOrEmpty()) safeName(rawName)
                    else if (isImage) "IMG_$stamp.jpg" else "VID_$stamp.mp4"
                out += ImmichAsset(id, !isImage, name, ms, 0L)
            }
            return out
        }
        val arr = o.optJSONArray("assets") ?: o.optJSONArray("items") ?: return emptyList()
        return parseAssetArray(arr)
    }

    private fun parseAssetArray(arr: JSONArray): List<ImmichAsset> {
        val out = ArrayList<ImmichAsset>(arr.length())
        for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { parseAsset(it)?.let { a -> out += a } }
        return out
    }

    private fun stampName(ms: Long): String =
        java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(java.util.Date(ms))

    private fun parseAsset(o: JSONObject): ImmichAsset? {
        val id = o.optString("id")
        if (id.isEmpty()) return null
        val rawName = o.optString("originalFileName").ifEmpty { id }
        val created = parseIso(o.optString("fileCreatedAt"))
            ?: parseIso(o.optString("fileModifiedAt"))
            ?: 0L
        val size = o.optLong("fileSizeInByte", 0L).takeIf { it > 0 }
            ?: o.optJSONObject("exifInfo")?.optLong("fileSizeInByte", 0L)?.takeIf { it > 0 }
            ?: 0L
        return ImmichAsset(id, o.optString("type").equals("VIDEO", ignoreCase = true), safeName(rawName), created, size)
    }

    private fun parseIso(s: String): Long? {
        val t = s.trim()
        if (t.isEmpty()) return null
        t.toLongOrNull()?.let { return if (it > 100_000_000_000L) it else it * 1000L }
        return try {
            OffsetDateTime.parse(t).toInstant().toEpochMilli()
        } catch (e: Exception) {
            try {
                // Immich's bucket arrays carry UTC timestamps without a zone (…T10:34:12.832).
                java.time.LocalDateTime.parse(t).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
            } catch (e2: Exception) {
                null
            }
        }
    }

    private fun safeName(raw: String): String {
        val cleaned = raw.replace('/', '_').replace('\\', '_').replace("\u0000", "").trim()
        return if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") "asset" else cleaned
    }
}
