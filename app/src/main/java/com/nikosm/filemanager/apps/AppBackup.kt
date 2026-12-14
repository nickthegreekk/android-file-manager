package com.nikosm.filemanager.apps

import android.app.AppOpsManager
import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.os.Environment
import android.os.Process
import android.os.storage.StorageManager
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** An installed app as shown in the Apps screen. */
data class InstalledApp(
    val packageName: String,
    val label: String,
    val versionName: String,
    val isSystem: Boolean,
    /** base apk first, then every split apk. */
    val apkPaths: List<String>,
    val apkBytes: Long,
    /** null unless usage access is granted (needed for other apps' data size). */
    val totalBytes: Long?,
    val icon: Bitmap?,
)

/** Usage access lets StorageStatsManager report app data sizes for other packages. */
fun hasUsageAccess(context: Context): Boolean {
    val appOps = context.getSystemService(AppOpsManager::class.java) ?: return false
    val mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
    return mode == AppOpsManager.MODE_ALLOWED
}

@Suppress("DEPRECATION")
suspend fun loadInstalledApps(context: Context, includeSystem: Boolean): List<InstalledApp> =
    withContext(Dispatchers.IO) {
        val pm = context.packageManager
        val stats = context.getSystemService(StorageStatsManager::class.java)
        val usageOk = hasUsageAccess(context)
        val out = ArrayList<InstalledApp>()
        for (ai in pm.getInstalledApplications(0)) {
            val system = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            if (system && !includeSystem) continue
            val paths = ArrayList<String>()
            ai.sourceDir?.let { paths += it }
            ai.splitSourceDirs?.let { paths += it }
            var apkBytes = 0L
            for (p in paths) apkBytes += File(p).length()
            val total: Long? = if (usageOk && stats != null) {
                try {
                    val s = stats.queryStatsForUid(StorageManager.UUID_DEFAULT, ai.uid)
                    s.appBytes + s.dataBytes + s.cacheBytes + s.externalCacheBytes
                } catch (e: Exception) {
                    null
                }
            } else null
            val icon = try {
                ai.loadIcon(pm).toBitmap(96, 96)
            } catch (e: Exception) {
                null
            }
            val version = try {
                pm.getPackageInfo(ai.packageName, 0).versionName ?: ""
            } catch (e: Exception) {
                ""
            }
            out += InstalledApp(
                packageName = ai.packageName,
                label = ai.loadLabel(pm).toString(),
                versionName = version,
                isSystem = system,
                apkPaths = paths,
                apkBytes = apkBytes,
                totalBytes = total,
                icon = icon,
            )
        }
        out
    }

/** Where backups go: /sdcard/Download/AppBackups */
fun backupDir(): File = File(Environment.getExternalStorageDirectory(), "Download/AppBackups")

private fun safeName(s: String): String =
    s.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().ifEmpty { "app" }

private fun backupFileName(app: InstalledApp, ext: String): String {
    val v = if (app.versionName.isBlank()) "" else " ${app.versionName}"
    return "${safeName(app.label)}$v (${app.packageName}).$ext"
}

/** Plain APK backup: the base .apk only. */
suspend fun backupApk(app: InstalledApp, dir: File): File = withContext(Dispatchers.IO) {
    dir.mkdirs()
    val out = File(dir, backupFileName(app, "apk"))
    File(app.apkPaths.first()).copyTo(out, overwrite = true)
    out
}

/** APK+ backup: a .apks zip holding base.apk and every split apk. */
suspend fun backupApkPlus(app: InstalledApp, dir: File): File = withContext(Dispatchers.IO) {
    dir.mkdirs()
    val out = File(dir, backupFileName(app, "apks"))
    ZipOutputStream(out.outputStream().buffered()).use { zip ->
        app.apkPaths.forEachIndexed { i, path ->
            val f = File(path)
            zip.putNextEntry(ZipEntry(if (i == 0) "base.apk" else f.name))
            f.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }
    out
}
