@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.backup.BackupManager
import com.nikosm.filemanager.i18n.Tr
import com.nikosm.filemanager.vault.Kdf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun BackupScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String??>(null) }
    var msgOk by remember { mutableStateOf(false) }

    var pw by remember { mutableStateOf("") }
    var pw2 by remember { mutableStateOf("") }
    var rpw by remember { mutableStateOf("") }

    fun report(ok: Boolean, text: String?) {
        msgOk = ok
        msg = text
    }

    val createLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                val err = withContext(Dispatchers.IO) {
                    runCatching { BackupManager.export(context, uri, pw) }.exceptionOrNull()
                }
                busy = false
                if (err == null) report(true, Tr.t("Backup saved"))
                else report(false, err.message ?: Tr.t("Backup failed"))
            }
        }
    }
    val openLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            busy = true
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching { BackupManager.restore(context, uri, rpw) }
                }
                busy = false
                res.onSuccess { s ->
                    report(
                        true,
                        Tr.t("Restored") + ": " + s.storages + " " + Tr.t("servers") + ", " + s.pairs + " " + Tr.t("sync pairs") +
                            ", " + s.bookmarks + " " + Tr.t("bookmarks") + ", " + s.secrets + " " + Tr.t("secrets") +
                            ", " + s.pins + " " + Tr.t("SSH host keys"),
                    )
                }.onFailure { e ->
                    report(
                        false,
                        if (e is BackupManager.BadBackup) Tr.t("Wrong password or not a backup file")
                        else (e.message ?: Tr.t("Restore failed")),
                    )
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Tr.t("Backup & restore")) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                Tr.t("An encrypted file with your settings, servers and their saved passwords, SFTP keys, sync pairs, bookmarks and SSH host key pins. The vault and Trash are not included."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text(Tr.t("Save a backup"), style = MaterialTheme.typography.labelLarge)
            val problem = Kdf.validatePassword(pw)
            OutlinedTextField(
                value = pw, onValueChange = { pw = it; msg = null },
                label = { Text(Tr.t("Backup password")) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = pw2, onValueChange = { pw2 = it; msg = null },
                label = { Text(Tr.t("Repeat password")) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            if (pw.isNotEmpty() && problem != null) {
                Text(
                    Tr.t(if (problem == Kdf.PasswordProblem.TOO_SHORT) "Too short" else "Needs a capital letter"),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (pw2.isNotEmpty() && pw != pw2) {
                Text(Tr.t("Passwords do not match"), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Button(
                onClick = {
                    val ts = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                    msg = null
                    createLauncher.launch("filemanager-backup-" + ts + "." + BackupManager.EXT)
                },
                enabled = !busy && pw.isNotEmpty() && problem == null && pw == pw2,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(Tr.t("Save backup")) }

            HorizontalDivider(Modifier.padding(vertical = 6.dp))

            Text(Tr.t("Restore from a backup"), style = MaterialTheme.typography.labelLarge)
            Text(
                Tr.t("Items with the same id are replaced by the ones in the file; everything else stays."),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            OutlinedTextField(
                value = rpw, onValueChange = { rpw = it; msg = null },
                label = { Text(Tr.t("Backup password")) }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = {
                    msg = null
                    openLauncher.launch(arrayOf("*/*"))
                },
                enabled = !busy && rpw.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(Tr.t("Choose backup file")) }

            if (busy) Text(Tr.t("Working…"), style = MaterialTheme.typography.bodySmall)
            if (msg != null) {
                Text(
                    msg.orEmpty(),
                    color = if (msgOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}
