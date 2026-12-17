package com.nikosm.filemanager.data
import com.nikosm.filemanager.i18n.Tr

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
 *
 * The last good answer is cached in SharedPreferences "update_check", so Home can refresh it
 * silently once a day and the About dialog can show the answer at once.
 */
object UpdateChecker {
    const val REPO_URL = "https://github.com/nickthegreekk/android-file-manager"
    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/nickthegreekk/android-file-manager/releases/latest"
    private const val PREFS = "update_check"
    private const val DAY_MS = 24L * 60 * 60 * 1000

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun currentVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty()

    /** The last successful check, rebuilt for the version installed now; null when none yet. */
    fun cached(context: Context): UpdateCheck? {
        val p = prefs(context)
        val tag = p.getString("tag", null) ?: return null
        val page = p.getString("page", null) ?: "$REPO_URL/releases"
        val apk = p.getString("apk", null)
        if (p.getString("app_version", "") != currentVersion(context)) return null
        return resultFor(currentVersion(context), tag, page, apk)
    }

    /** True when no check ran yet or the last one is at least a day old. */
    fun isDue(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        val p = prefs(context)
        // An answer saved by another installed version is stale: after every app update the
        // first check runs immediately instead of waiting out the day.
        if (p.getString("app_version", "") != currentVersion(context)) return true
        val last = p.getLong("checked_at", 0L)
        return last == 0L || now - last >= DAY_MS || now < last
    }

    /**
     * Runs [check] only when [isDue], and stores a successful answer. Returns the fresh result,
     * the cached one when not due, or the failure.
     */
    suspend fun checkIfDue(context: Context): UpdateCheck {
        if (!isDue(context)) return cached(context) ?: check(context)
        return check(context)
    }

    suspend fun check(context: Context): UpdateCheck = withContext(Dispatchers.IO) {
        val result = try {
            val body = fetch(LATEST_RELEASE_API)
            val obj = JSONObject(body)
            val tag = obj.optString("tag_name").orEmpty().trim()
            if (tag.isEmpty()) {
                UpdateCheck.Failed(Tr.t("unexpected reply from GitHub"))
            } else {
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
                resultFor(currentVersion(context), tag, page, apk)
            }
        } catch (e: Exception) {
            UpdateCheck.Failed(e.message ?: e::class.simpleName ?: Tr.t("network error"))
        }
        if (result !is UpdateCheck.Failed) save(context, result)
        result
    }

    private fun resultFor(current: String, tag: String, page: String, apk: String?): UpdateCheck =
        if (compareVersions(tag, current) > 0) UpdateCheck.Available(current, tag, page, apk)
        else UpdateCheck.UpToDate(current, tag)

    private fun save(context: Context, result: UpdateCheck) {
        val tag = when (result) {
            is UpdateCheck.UpToDate -> result.latest
            is UpdateCheck.Available -> result.latest
            else -> return
        }
        val page = (result as? UpdateCheck.Available)?.pageUrl ?: "$REPO_URL/releases"
        val apk = (result as? UpdateCheck.Available)?.apkUrl
        prefs(context).edit()
            .putString("tag", tag)
            .putString("page", page)
            .putString("apk", apk)
            .putString("app_version", currentVersion(context))
            .putLong("checked_at", System.currentTimeMillis())
            .apply()
    }

    private fun fetch(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty(Tr.t("Accept"), "application/vnd.github+json")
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
