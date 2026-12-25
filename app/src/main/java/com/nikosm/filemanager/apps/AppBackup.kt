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
import java.io.IOException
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
    /** PackageInfo.firstInstallTime — the Installed tab can sort by it. */
    val installedAt: Long = 0L,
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
            var version = ""
            var installedAt = 0L
            try {
                val pi = pm.getPackageInfo(ai.packageName, 0)
                version = pi.versionName ?: ""
                installedAt = pi.firstInstallTime
            } catch (e: Exception) {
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
                installedAt = installedAt,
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

/** The three pieces [backupFileName] put into a backup file's name. */
data class BackupName(val label: String, val version: String, val packageName: String)

/**
 * Reads "<label> <version> (<package>).apk/.apks/.apk+" back. The version is the last space-separated
 * word before " (<package>)" when that word holds a digit, otherwise the backup has none.
 * Returns null for anything not shaped like a backup name (made elsewhere, or not an APK).
 */
fun parseBackupName(fileName: String): BackupName? {
    val lower = fileName.lowercase()
    if (!lower.endsWith(".apk") && !lower.endsWith(".apks") && !lower.endsWith(".apk+")) return null
    val dot = fileName.lastIndexOf('.')
    if (dot <= 0) return null
    val stem = fileName.substring(0, dot)
    if (!stem.endsWith(")")) return null
    val open = stem.lastIndexOf(" (")
    if (open <= 0) return null
    val pkg = stem.substring(open + 2, stem.length - 1).trim()
    if (pkg.isEmpty() || pkg.any { it.isWhitespace() }) return null
    val head = stem.substring(0, open)
    if (head.isBlank()) return null
    val sp = head.lastIndexOf(' ')
    if (sp > 0) {
        val tail = head.substring(sp + 1)
        if (tail.any { it.isDigit() }) return BackupName(head.substring(0, sp), tail, pkg)
    }
    return BackupName(head, "", pkg)
}

/** Backup state of one installed app, shown as a colour mark in the Apps list. */
enum class BackupStatus { NONE, BACKED_UP, OUTDATED }

/**
 * Backup mark from the names of the files in Download/AppBackups:
 * NONE when no backup file carries [InstalledApp.packageName]; BACKED_UP when a backup was
 * made for the installed versionName; OUTDATED when backups exist only for another (older)
 * version — i.e. a newer version has been installed since.
 */
fun backupStatusFor(app: InstalledApp, backupNames: Collection<String>): BackupStatus {
    val tag = " (${app.packageName})"
    val mine = backupNames.filter {
        it.endsWith(tag + ".apk", ignoreCase = true) || it.endsWith(tag + ".apks", ignoreCase = true) ||
            it.endsWith(tag + ".apk+", ignoreCase = true)
    }
    if (mine.isEmpty()) return BackupStatus.NONE
    val current = setOf(backupFileName(app, "apk"), backupFileName(app, "apks"), backupFileName(app, "apk+"))
        .map { it.lowercase() }
    return if (mine.any { it.lowercase() in current }) BackupStatus.BACKED_UP else BackupStatus.OUTDATED
}

/** Plain APK backup: the base .apk only. */
suspend fun backupApk(app: InstalledApp, dir: File): File = withContext(Dispatchers.IO) {
    dir.mkdirs()
    val src = File(app.apkPaths.firstOrNull() ?: throw IOException("No APK path for ${app.packageName}"))
    if (!src.isFile) throw IOException("APK not found: ${src.name}")
    val out = File(dir, backupFileName(app, "apk"))
    val part = File(dir, out.name + ".part")
    try {
        // ".part" then rename: an interrupted backup never leaves a file that looks complete
        // (the status dot is computed from the final names).
        src.copyTo(part, overwrite = true)
        if (!part.renameTo(out)) {
            out.delete()
            if (!part.renameTo(out)) throw IOException("could not commit " + out.name)
        }
    } catch (e: Exception) {
        runCatching { part.delete() }
        throw e
    }
    out
}

/** APK+ backup: a .apks zip holding base.apk and every split apk. */
suspend fun backupApkPlus(app: InstalledApp, dir: File): File = withContext(Dispatchers.IO) {
    dir.mkdirs()
    if (app.apkPaths.isEmpty()) throw IOException("No APK paths for ${app.packageName}")
    val out = File(dir, backupFileName(app, "apks"))
    val part = File(dir, out.name + ".part")
    try {
        ZipOutputStream(part.outputStream().buffered()).use { zip ->
            app.apkPaths.forEachIndexed { i, path ->
                val f = File(path)
                if (!f.isFile) throw IOException("APK not found: ${f.name}")
                zip.putNextEntry(ZipEntry(if (i == 0) "base.apk" else f.name))
                f.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
        if (!part.renameTo(out)) {
            out.delete()
            if (!part.renameTo(out)) throw IOException("could not commit " + out.name)
        }
    } catch (e: Exception) {
        runCatching { part.delete() }
        throw e
    }
    out
}
