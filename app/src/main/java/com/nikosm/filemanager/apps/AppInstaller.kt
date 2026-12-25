package com.nikosm.filemanager.apps

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.provider.Settings
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

const val INSTALL_RESULT_ACTION = "com.nikosm.filemanager.INSTALL_RESULT"
const val EXTRA_UNINSTALL = "uninstall"

/**
 * The system confirmation dialog of an install arrives as an Intent sent to this receiver. When
 * the app is in the background Android may block starting it from the receiver (background
 * activity launch restrictions), so the Intent is kept here and the installer screen offers a
 * "Continue" button that opens it from the foreground.
 */
object InstallConfirm {
    @Volatile var pending: Intent? = null
    /** True when the receiver could not bring the dialog up itself. */
    @Volatile var needsContinue: Boolean = false
}

sealed interface InstallEvent {
    /** The system needs the user to confirm; its dialog Intent was already launched. */
    data object Confirm : InstallEvent
    data class Finished(val ok: Boolean, val message: String, val uninstall: Boolean = false) : InstallEvent
}

/** The status broadcast lands in a receiver, not in the screen; this bridges them. */
object InstallBus {
    private val _events = MutableStateFlow<InstallEvent?>(null)
    val events: StateFlow<InstallEvent?> = _events
    fun post(e: InstallEvent?) { _events.value = e }
}

/**
 * Receives PackageInstaller session status broadcasts (see [installPrepared]).
 * STATUS_PENDING_USER_ACTION carries the system confirmation dialog to launch;
 * the final STATUS_SUCCESS / STATUS_FAILURE arrives in a later broadcast.
 */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            if (confirm != null) {
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                InstallConfirm.pending = confirm
                // A blocked launch does not always throw (Android may suppress it silently), so
                // the Continue button is offered for as long as the confirmation is pending.
                InstallConfirm.needsContinue = true
                runCatching { context.startActivity(confirm) }
            }
            InstallBus.post(InstallEvent.Confirm)
            return
        }
        val ok = status == PackageInstaller.STATUS_SUCCESS
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        val isUninstall = intent.getBooleanExtra(EXTRA_UNINSTALL, false)
        // A finished session (install or uninstall) never needs the old confirmation again.
        InstallConfirm.pending = null
        InstallConfirm.needsContinue = false
        InstallBus.post(InstallEvent.Finished(ok, message, uninstall = isUninstall))
    }
}

/** True when the user allowed "install unknown apps" for this app. */
fun canInstallPackages(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

fun openInstallPermissionSettings(context: Context) {
    val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
}

/** What an .apk or .apks file contains, prepared in the cache dir for installing. */
class ApkFileInfo(
    val label: String,
    val versionName: String,
    val packageName: String,
    val apkCount: Int,
    val totalBytes: Long,
    val apks: List<File>,
    /** SHA-256 of the APK's signing certificate (null when it cannot be read). */
    val signerDigest: String? = null,
)

/** The copy of the app that is installed on this phone (for comparing with an APK being installed). */
data class InstalledPackageInfo(
    val versionName: String,
    val firstInstallTime: Long,
    val lastUpdateTime: Long,
)

/** The installed app for [packageName], or null when it is not installed on this phone. */
fun installedPackageInfo(context: Context, packageName: String): InstalledPackageInfo? {
    if (packageName.isEmpty()) return null
    return try {
        @Suppress("DEPRECATION")
        val pi = context.packageManager.getPackageInfo(packageName, 0)
        InstalledPackageInfo(pi.versionName ?: "", pi.firstInstallTime, pi.lastUpdateTime)
    } catch (e: Exception) {
        // NameNotFoundException = not installed; anything else is treated the same way.
        null
    }
}

/** How the APK's signing certificate compares with the already-installed app's. */
enum class SignatureMatch { MATCH, DIFFERENT, UNKNOWN }

private fun digestOf(signatures: Array<Signature>?): String? = try {
    val sig = signatures?.firstOrNull() ?: return null
    MessageDigest.getInstance("SHA-256").digest(sig.toByteArray()).joinToString("") { "%02x".format(it) }
} catch (e: Exception) {
    null
}

/** SHA-256 of the installed app's signing certificate, or null when it is not installed. */
private fun installedSignerDigest(context: Context, packageName: String): String? = try {
    @Suppress("DEPRECATION")
    val pi = context.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    digestOf(pi.signingInfo?.apkContentsSigners)
} catch (e: Exception) {
    null
}

/**
 * Compares the APK's signing certificate digest ([apkDigest]) with the certificate of the app
 * already installed under [packageName]. DIFFERENT means the system installer will refuse the
 * update (INSTALL_FAILED_UPDATE_INCOMPATIBLE) — the app has to be uninstalled first.
 */
fun signatureMatch(context: Context, packageName: String, apkDigest: String?): SignatureMatch {
    if (packageName.isEmpty() || apkDigest == null) return SignatureMatch.UNKNOWN
    val installed = installedSignerDigest(context, packageName) ?: return SignatureMatch.UNKNOWN
    return if (installed == apkDigest) SignatureMatch.MATCH else SignatureMatch.DIFFERENT
}

/** True for the PackageInstaller failure texts caused by a signature mismatch. */
fun isSignatureMismatchMessage(message: String): Boolean {
    val m = message.lowercase()
    return m.contains("update_incompatible") || m.contains("signatures do not match") ||
        (m.contains("signature") && m.contains("mismatch"))
}

/**
 * Asks the system to uninstall [packageName] (its own confirmation dialog). The result arrives
 * through the same [InstallResultReceiver] broadcast as an install, so the screen refreshes.
 */
fun uninstallApp(context: Context, packageName: String) {
    try {
        val intent = Intent(context, InstallResultReceiver::class.java)
            .setAction(INSTALL_RESULT_ACTION)
            .putExtra(EXTRA_UNINSTALL, true)
        val pi = PendingIntent.getBroadcast(
            context, 1, intent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        context.packageManager.packageInstaller.uninstall(packageName, pi.intentSender)
    } catch (e: Exception) {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}

/**
 * Copies the source (.apk, or .apks/.apk+ zip with base + splits) into cacheDir/install and reads the
 * base APK's label/version/package. Blocks IO — call from a background dispatcher.
 *
 * The source is read exactly once into a local temp file: remote storages and Vault are never
 * downloaded or decrypted twice. A .apks/.apk+ archive that carries a root AndroidManifest.xml is a
 * plain APK in disguise (even a real APK renamed to .apk+) and is installed as the outer app — an
 * embedded assets/&lt;name&gt;.apk is never extracted instead of it.
 */
suspend fun prepareInstall(context: Context, name: String, open: suspend () -> InputStream): ApkFileInfo {
    val base = File(context.cacheDir, "install").apply { deleteRecursively(); mkdirs() }
    val apks = ArrayList<File>()
    val lower = name.lowercase()
    val temp = File(base, ".incoming-src.tmp").apply { delete() }

    // Read the source exactly once into a local temp file.
    open().use { input -> temp.outputStream().use { input.copyTo(it) } }

    // Split bundles come as .apks (standard) or .apk+ (some backup tools); both are the same zip.
    if (lower.endsWith(".apks") || lower.endsWith(".apk+")) {
        try {
            // A real bundle has no root AndroidManifest.xml. If the archive carries one, it is a
            // plain APK renamed to .apks/.apk+ (possibly with an embedded APK inside assets):
            // install the outer app instead of extracting the embedded APK.
            var hasRootManifest = false
            ZipInputStream(temp.inputStream().buffered()).use { zis ->
                var e = zis.nextEntry
                while (e != null) {
                    if (e.name == "AndroidManifest.xml") { hasRootManifest = true; break }
                    e = zis.nextEntry
                }
            }
            if (hasRootManifest) {
                // Plain APK in disguise: move the single local copy into place.
                apks += moveOrCopy(temp, File(base, safeApkName(name)))
            } else {
                // Real bundle: extract base.apk and every split apk entry.
                ZipInputStream(temp.inputStream().buffered()).use { zis ->
                    var e = zis.nextEntry
                    while (e != null) {
                        if (!e.isDirectory && e.name.lowercase().endsWith(".apk")) {
                            // Same basename in different subfolders must not overwrite each other.
                            val fileName = File(e.name).name
                            var f = File(base, fileName)
                            var n = 2
                            while (f.exists()) { f = File(base, "${n}_$fileName"); n++ }
                            f.outputStream().use { zis.copyTo(it) }
                            apks += f
                        }
                        e = zis.nextEntry
                    }
                }
            }
        } catch (e: java.util.zip.ZipException) {
            // Corrupt or not a zip archive: drop any partial extracts and fall back to plain APK.
            apks.forEach { runCatching { it.delete() } }
            apks.clear()
        } catch (e: java.io.EOFException) {
            // Truncated zip stream: drop any partial extracts and fall back to plain APK.
            apks.forEach { runCatching { it.delete() } }
            apks.clear()
        }
    }

    if (apks.isEmpty()) {
        // A plain APK — also when a .apks / .apk+ file is really just one APK with a zip name.
        apks += moveOrCopy(temp, File(base, safeApkName(name)))
    }
    runCatching { temp.delete() }
    val baseApk = apks.firstOrNull { it.name == "base.apk" } ?: apks.first()
    val pm = context.packageManager
    @Suppress("DEPRECATION")
    val signerDigest = try {
        digestOf(pm.getPackageArchiveInfo(baseApk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo?.apkContentsSigners)
    } catch (e: Exception) {
        null
    }
    @Suppress("DEPRECATION")
    val info = pm.getPackageArchiveInfo(baseApk.absolutePath, 0)
    val ai = info?.applicationInfo
    if (ai != null) {
        ai.sourceDir = baseApk.absolutePath
        ai.publicSourceDir = baseApk.absolutePath
    }
    return ApkFileInfo(
        label = ai?.loadLabel(pm)?.toString() ?: name,
        versionName = info?.versionName ?: "",
        packageName = info?.packageName ?: "",
        apkCount = apks.size,
        totalBytes = apks.sumOf { it.length() },
        apks = apks,
        signerDigest = signerDigest,
    )
}

/** Moves [src] onto [dst], copying (and deleting [src]) when a cross-device rename is not possible. */
private fun moveOrCopy(src: File, dst: File): File {
    if (src.absolutePath == dst.absolutePath) return dst
    if (!src.renameTo(dst)) {
        src.copyTo(dst, overwrite = true)
        src.delete()
    }
    return dst
}

/** The safe destination name for an APK copied out of the source (.apk+ → drop the trailing +). */
private fun safeApkName(name: String): String {
    val apkName = File(name).name.ifEmpty { "app.apk" }
    return when {
        apkName.lowercase().endsWith(".apk") -> apkName
        apkName.lowercase().endsWith(".apk+") -> apkName.dropLast(1)
        else -> "$apkName.apk"
    }
}

/**
 * Installs the prepared APKs as ONE PackageInstaller session: a session may hold a base package
 * and any number of split packages (PackageInstaller.Session docs). The system then shows its
 * own confirmation dialog; the result comes back to [InstallResultReceiver].
 */
suspend fun installPrepared(context: Context, info: ApkFileInfo) = withContext(Dispatchers.IO) {
    val installer = context.packageManager.packageInstaller
    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
    params.setSize(info.totalBytes)
    val sessionId = installer.createSession(params)
    val session = installer.openSession(sessionId)
    try {
        val used = HashSet<String>()
        info.apks.forEachIndexed { index, apk ->
            var entryName = if (index == 0 && apk.name == "base.apk") apk.name else apk.name
            if (!used.add(entryName)) entryName = "${index}_$entryName"
            session.openWrite(entryName, 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
        }
        // Explicit receiver: a manifest receiver does not get implicit broadcasts, and the
        // session status callback is a broadcast sent by the system through this PendingIntent.
        val intent = Intent(context, InstallResultReceiver::class.java).setAction(INSTALL_RESULT_ACTION)
        val pi = PendingIntent.getBroadcast(
            context, 0, intent,
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session.commit(pi.intentSender)
        // The session has its own copy of the APKs now; the staged cache files are not needed.
        runCatching { File(context.cacheDir, "install").deleteRecursively() }
    } catch (e: Exception) {
        session.abandon()
        throw e
    } finally {
        session.close()
    }
}
