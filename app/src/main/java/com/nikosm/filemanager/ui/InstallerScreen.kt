@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.nikosm.filemanager.apps.InstallConfirm
import com.nikosm.filemanager.apps.SignatureMatch
import com.nikosm.filemanager.apps.isSignatureMismatchMessage
import com.nikosm.filemanager.apps.signatureMatch
import com.nikosm.filemanager.apps.uninstallApp
import com.nikosm.filemanager.apps.ApkFileInfo
import com.nikosm.filemanager.apps.InstallBus
import com.nikosm.filemanager.apps.InstallEvent
import com.nikosm.filemanager.apps.InstalledPackageInfo
import com.nikosm.filemanager.apps.installedPackageInfo
import com.nikosm.filemanager.apps.canInstallPackages
import com.nikosm.filemanager.apps.installPrepared
import com.nikosm.filemanager.apps.openInstallPermissionSettings
import com.nikosm.filemanager.apps.prepareInstall
import com.nikosm.filemanager.data.AppStore
import com.nikosm.filemanager.data.FsFactory
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Our own installer screen for an .apk or an .apks (base + splits) file. It prepares the files,
 * asks for the "install unknown apps" permission if needed, then hands them to a PackageInstaller
 * session. Android still shows its own final confirmation dialog — without root or being the
 * installer of record that dialog cannot be skipped — and the result comes back here.
 */
@Composable
fun InstallerScreen(storageId: String, path: FsPath, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var info by remember { mutableStateOf<ApkFileInfo?>(null) }
    var granted by remember { mutableStateOf(FsFactory.hasSharedAccess()) }
    val fs = remember(storageId, granted) { FsFactory.resolve(context, AppStore(context), storageId) }
    var prepareError by remember { mutableStateOf<String?>(null) }
    var preparing by remember { mutableStateOf(true) }
    var installing by remember { mutableStateOf(false) }
    var installed by remember { mutableStateOf<InstalledPackageInfo?>(null) }
    var signature by remember { mutableStateOf(SignatureMatch.UNKNOWN) }
    var allowed by remember { mutableStateOf(canInstallPackages(context)) }
    // Start from null: the bus may still hold the previous install's result, which must not flash
    // on the first frame of a new install screen.
    var event by remember { mutableStateOf<InstallEvent?>(null) }
    LaunchedEffect(Unit) { InstallBus.events.collect { event = it } }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) {
                allowed = canInstallPackages(context)
                granted = FsFactory.hasSharedAccess()
                // Coming back from the app's system page (where the user may have uninstalled it):
                // refresh the installed line and the signature comparison.
                val pkg = info?.packageName
                if (!pkg.isNullOrEmpty()) {
                    scope.launch {
                        installed = withContext(Dispatchers.IO) { installedPackageInfo(context, pkg) }
                        val digest = info?.signerDigest
                        signature = withContext(Dispatchers.IO) {
                            if (digest != null) signatureMatch(context, pkg, digest) else SignatureMatch.UNKNOWN
                        }
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(fs, path) {
        InstallBus.post(null)
        preparing = true
        prepareError = null
        InstallConfirm.pending = null
        InstallConfirm.needsContinue = false
        try {
            if (fs == null) throw IllegalStateException("Storage not available")
            val prepared = withContext(Dispatchers.IO) { prepareInstall(context, path.name) { fs.openRead(path) } }
            info = prepared
            installed = withContext(Dispatchers.IO) { installedPackageInfo(context, prepared.packageName) }
            signature = withContext(Dispatchers.IO) { signatureMatch(context, prepared.packageName, prepared.signerDigest) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            prepareError = e.message ?: Tr.t("could not read the file")
        } finally {
            preparing = false
        }
    }

    LaunchedEffect(event) {
        if (event is InstallEvent.Finished) {
            installing = false
            // A successful install changes the installed version/update date: refresh the line.
            val pkg = info?.packageName
            if (pkg != null) {
                installed = withContext(Dispatchers.IO) { installedPackageInfo(context, pkg) }
                val digest = info?.signerDigest
                signature = withContext(Dispatchers.IO) { if (digest != null) signatureMatch(context, pkg, digest) else SignatureMatch.UNKNOWN }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Tr.t("Install"), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().padding(20.dp)) {
            val current = info
            val ev = event
            when {
                preparing -> Row(verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(12.dp))
                    Text("Reading ${path.name}…")
                }
                prepareError != null -> Column {
                    Text("Cannot read this file: $prepareError")
                    if (fs == null && storageId == LOCAL_STORAGE_ID && !granted) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            Tr.t("Reading files from shared storage needs All files access."),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = { FsFactory.openAllFilesSettings(context) }) { Text(Tr.t("Grant all files access")) }
                    }
                }
                current != null -> {
                    Text(
                        current.label,
                        style = MaterialTheme.typography.headlineSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        listOfNotNull(
                            current.packageName.takeIf { it.isNotEmpty() },
                            current.versionName.takeIf { it.isNotEmpty() },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        if (current.apkCount == 1) "1 APK · ${formatBytes(current.totalBytes)}"
                        else "base + ${current.apkCount - 1} split(s) · ${formatBytes(current.totalBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (current.packageName.isNotEmpty()) {
                        val inst = installed
                        val info = when {
                            inst == null -> Tr.t("Not installed on this phone")
                            else -> buildString {
                                append(Tr.t("Installed version") + " " + inst.versionName.ifEmpty { "?" })
                                if (inst.firstInstallTime > 0) {
                                    append(" · " + Tr.t("installed on") + " " + formatDate(inst.firstInstallTime))
                                }
                                if (inst.lastUpdateTime > inst.firstInstallTime + 60_000) {
                                    append(" · " + Tr.t("updated on") + " " + formatDate(inst.lastUpdateTime))
                                }
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        Text(
                            info,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (signature == SignatureMatch.DIFFERENT && inst != null) {
                            Spacer(Modifier.height(10.dp))
                            Text(
                                Tr.t("Signed with a different key — it can't be installed over the installed app. Uninstall it first (its data will be lost)."),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Spacer(Modifier.height(6.dp))
                            OutlinedButton(onClick = { uninstallApp(context, current.packageName) }) {
                                Text(Tr.t("Uninstall the installed app"))
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    when (ev) {
                        is InstallEvent.Confirm -> {
                            Text(Tr.t("Confirm the installation in the Android dialog…"))
                            val pending = InstallConfirm.pending
                            if (pending != null && InstallConfirm.needsContinue) {
                                Spacer(Modifier.height(8.dp))
                                Button(onClick = {
                                    InstallConfirm.needsContinue = false
                                    runCatching { context.startActivity(pending) }
                                }) { Text(Tr.t("Continue")) }
                            }
                        }
                        is InstallEvent.Finished -> if (ev.uninstall) {
                            Text(
                                if (ev.ok) Tr.t("Uninstalled ✓") else Tr.t("Uninstall failed") + (if (ev.message.isNotEmpty()) ": ${ev.message}" else ""),
                                color = if (ev.ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.titleMedium,
                            )
                        } else if (ev.ok) {
                            Text(
                                Tr.t("Installed ✓"),
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Spacer(Modifier.height(8.dp))
                            Button(onClick = onBack) { Text(Tr.t("Done")) }
                        } else {
                            Text(
                                if (isSignatureMismatchMessage(ev.message)) {
                                    Tr.t("Signed with a different key — it can't be installed over the installed app. Uninstall it first (its data will be lost).")
                                } else {
                                    Tr.t("Installation failed") + (if (ev.message.isNotEmpty()) ": ${ev.message}" else "")
                                },
                                color = MaterialTheme.colorScheme.error,
                            )
                            if (isSignatureMismatchMessage(ev.message) && current.packageName.isNotEmpty()) {
                                Spacer(Modifier.height(6.dp))
                                OutlinedButton(onClick = { uninstallApp(context, current.packageName) }) {
                                    Text(Tr.t("Uninstall the installed app"))
                                }
                            }
                        }
                        null -> {}
                    }
                    if (!allowed) {
                        Spacer(Modifier.height(8.dp))
                        Text(Tr.t("Android needs your permission before File Manager can install apps."))
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = { openInstallPermissionSettings(context) }) { Text(Tr.t("Allow installs")) }
                    }
                    if (ev !is InstallEvent.Finished || !ev.ok || ev.uninstall) {
                        Spacer(Modifier.height(12.dp))
                        Button(
                            enabled = allowed && !installing,
                            onClick = {
                                installing = true
                                InstallBus.post(null)
                                scope.launch {
                                    try {
                                        installPrepared(context, current)
                                    } catch (e: Exception) {
                                        installing = false
                                        InstallBus.post(
                                            InstallEvent.Finished(false, e.message ?: Tr.t("could not start the install")),
                                        )
                                    }
                                }
                            },
                        ) { Text(if (installing) Tr.t("Installing…") else Tr.t("Install")) }
                        if (installing) {
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
}
