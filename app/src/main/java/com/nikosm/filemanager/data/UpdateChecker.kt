package com.nikosm.filemanager.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** What the GitHub release check found. [latest] is the release tag, e.g. "v1.0.19". */
sealed interface UpdateCheck {
    data class UpToDate(val current: String, val latest: String) : UpdateCheck
    data class Available(
        val current: String,
        val latest: String,
        val pageUrl: String,
        val apkUrl: String?,
    ) : UpdateCheck
    data class Failed(val message: String) : UpdateCheck
}

/**
 * Checks the project's GitHub releases for a newer version. Read-only: it only asks the public
 * releases API and compares version numbers; downloading or installing stays with the browser.
 */
object UpdateChecker {
    const val REPO_URL = "https://github.com/nickthegreekk/android-file-manager"
    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/nickthegreekk/android-file-manager/releases/latest"

    fun currentVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

    suspend fun check(context: Context): UpdateCheck = withContext(Dispatchers.IO) {
        try {
            val body = fetch(LATEST_RELEASE_API)
            val obj = JSONObject(body)
            val tag = obj.optString("tag_name").orEmpty().trim()
            if (tag.isEmpty()) {
                UpdateCheck.Failed("unexpected reply from GitHub")
            } else {
                val current = currentVersion(context)
                if (compareVersions(tag, current) > 0) {
                    val page = obj.optString("html_url")?.takeIf { it.isNotEmpty() } ?: "$REPO_URL/releases"
                    val assets = obj.optJSONArray("assets")
                    var apk: String? = null
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val a = assets.optJSONObject(i) ?: continue
                            val name = a.optString("name") ?: continue
                            if (name.endsWith(".apk")) {
                                apk = a.optString("browser_download_url")
                                break
                            }
                        }
                    }
                    UpdateCheck.Available(current, tag, page, apk)
                } else {
                    UpdateCheck.UpToDate(current, tag)
                }
            }
        } catch (e: Exception) {
            UpdateCheck.Failed(e.message ?: e::class.simpleName ?: "network error")
        }
    }

    private fun fetch(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "AndroidFileManager")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) error("GitHub returned HTTP $code")
            return text
        } finally {
            conn.disconnect()
        }
    }
}

/** Numeric dotted-version comparison ("1.10.0" > "1.9.9"); a leading v is ignored, junk parts count as 0. */
internal fun compareVersions(a: String, b: String): Int {
    fun parts(s: String): List<Int> =
        s.trim().trimStart('v', 'V').substringBefore('-').split('.')
            .map { p -> p.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
    val pa = parts(a)
    val pb = parts(b)
    for (i in 0 until maxOf(pa.size, pb.size)) {
        val x = pa.getOrElse(i) { 0 }
        val y = pb.getOrElse(i) { 0 }
        if (x != y) return x.compareTo(y)
    }
    return 0
}
