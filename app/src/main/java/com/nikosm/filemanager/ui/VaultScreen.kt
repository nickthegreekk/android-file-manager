@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Alignment
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.i18n.Tr
import com.nikosm.filemanager.vault.Kdf
import com.nikosm.filemanager.vault.VaultBiometric
import com.nikosm.filemanager.vault.VaultLockedOutException
import com.nikosm.filemanager.vault.VaultManager
import com.nikosm.filemanager.vault.WrongPasswordException
import com.nikosm.filemanager.vault.findFragmentActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Vault entry point: create the vault, optionally enable fingerprint, or unlock. */
@Composable
fun VaultScreen(onBack: () -> Unit, onOpen: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findFragmentActivity() }
    val scope = rememberCoroutineScope()
    var stage by remember {
        mutableStateOf(
            when {
                VaultManager.isUnlocked() -> "open"
                VaultManager.exists(context) -> "unlock"
                else -> "create"
            },
        )
    }

    LaunchedEffect(stage) { if (stage == "open") onOpen() }

    // System Back from the vault screens goes to the main (Home) screen, never straight out of the app.
    BackHandler { onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        when (stage) {
                            "create" -> Tr.t("Create vault")
                            "fingerprint" -> Tr.t("Fingerprint unlock")
                            else -> Tr.t("Unlock vault")
                        },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(top = 20.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (stage) {
                    "create" -> CreateSection(onCreated = { stage = "fingerprint" })
                    "fingerprint" -> FingerprintSection(activity = activity, onDone = { stage = "open" })
                    else -> UnlockSection(activity = activity, onUnlocked = { stage = "open" })
                }
                if (stage != "open") {
                    OutlinedButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) {
                        Text(Tr.t("Cancel"))
                    }
                }
            }
            if (stage == "unlock") {
                Text(
                    Tr.t("There is no password recovery."),
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                )
            }
        }
    }
}

@Composable
private fun CreateSection(onCreated: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var p1 by remember { mutableStateOf("") }
    var p2 by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    Text(Tr.t("The vault is an encrypted folder on this phone. Files and folders you move into it are encrypted and their real names are hidden."))
    Text(Tr.t("There is no password recovery. If you forget the password, the vault cannot be opened — not by you and not by anyone else."))
    Text(Tr.t("At least 6 characters, with one capital letter. Symbols are allowed."))
    OutlinedTextField(
        value = p1, onValueChange = { p1 = it },
        label = { Text(Tr.t("Password")) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = p2, onValueChange = { p2 = it },
        label = { Text(Tr.t("Repeat password")) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth(),
    )
    val problem = Kdf.validatePassword(p1)
    if (p1.isNotEmpty() && problem != null) {
        Text(
            Tr.t(if (problem == Kdf.PasswordProblem.TOO_SHORT) "Too short" else "Needs a capital letter"),
            color = MaterialTheme.colorScheme.error,
        )
    }
if (p1.isNotEmpty() && p1 != p1.trim()) Text(Tr.t("Password has a space at the start or end"), color = MaterialTheme.colorScheme.error)
    if (p2.isNotEmpty() && p1 != p2) Text(Tr.t("Passwords do not match"), color = MaterialTheme.colorScheme.error)
    if (error != null) Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
    Button(
        onClick = {
            busy = true
            error = null
            scope.launch {
                try {
                    withContext(Dispatchers.Default) { VaultManager.create(context, p1) }
                    onCreated()
                } catch (e: Exception) {
                    error = e.message ?: "failed"
                }
                busy = false
            }
        },
        enabled = !busy && problem == null && p1 == p2,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(Tr.t("Create vault")) }
}

@Composable
private fun FingerprintSection(activity: androidx.fragment.app.FragmentActivity?, onDone: () -> Unit) {
    val context = LocalContext.current
    var msg by remember { mutableStateOf<String?>(null) }
    Text(Tr.t("Unlock the vault with your fingerprint? The password keeps working as the fallback."))
    Text(Tr.t("If fingerprints are added or changed on the phone, fingerprint unlock is reset — unlock with the password and enable it again."))
    if (activity != null && VaultBiometric.isAvailable(context)) {
        Button(
            onClick = {
                VaultBiometric.enroll(activity, onDone = onDone, onErr = { msg = it })
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(Tr.t("Enable fingerprint unlock")) }
    } else {
        Text(Tr.t("No fingerprint is set up on this phone."))
    }
    if (msg != null) Text(msg.orEmpty(), color = MaterialTheme.colorScheme.error)
    OutlinedButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text(Tr.t("Not now")) }
}

@Composable
fun UnlockSection(activity: androidx.fragment.app.FragmentActivity?, onUnlocked: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var meta by remember { mutableStateOf(VaultManager.readMeta(context)) }
    var pw by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }

    OutlinedTextField(
        value = pw, onValueChange = { pw = it; msg = null },
        label = { Text(Tr.t("Password")) }, singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        modifier = Modifier.fillMaxWidth(),
    )
    if (msg != null) Text(msg.orEmpty(), color = MaterialTheme.colorScheme.error)
    if (pw.isNotEmpty() && pw != pw.trim()) Text(Tr.t("Password has a space at the start or end"), color = MaterialTheme.colorScheme.error)
    Button(
        onClick = {
            busy = true
            msg = null
            scope.launch {
                val res: String? = withContext(Dispatchers.Default) {
                    try {
                        VaultManager.unlockPassword(context, pw)
                        null
                    } catch (e: WrongPasswordException) {
                        "wrong"
                    } catch (e: VaultLockedOutException) {
                        "locked"
                    } catch (e: Exception) {
                        e.message ?: "error"
                    }
                }
                busy = false
                when (res) {
                    null -> {
                        val m = VaultManager.readMeta(context)
                        if (m != null && m.biometricWanted && !m.hasBiometric() && activity != null) {
                            // Fingerprint unlock was reset earlier (Keystore key invalidated by a
                            // sensor lockout or new fingerprints): the vault is unlocked now, so one
                            // fingerprint touch re-wraps the vault key and turns it back on.
                            VaultBiometric.enroll(activity, onDone = onUnlocked, onErr = { onUnlocked() })
                        } else {
                            onUnlocked()
                        }
                    }
                    "wrong" -> msg = Tr.t("Wrong password")
                    "locked" -> msg = Tr.t("Too many wrong attempts — try again in a few minutes")
                    else -> msg = res
                }
            }
        },
        enabled = !busy && pw.isNotEmpty(),
        modifier = Modifier.fillMaxWidth(),
    ) { Text(Tr.t("Unlock")) }
    // Shown whenever fingerprint is enrolled — even while the sensor is locked out for too many
    // failed reads (canAuthenticate is not SUCCESS then); the prompt itself tells the user to wait.
    if (meta?.hasBiometric() == true && activity != null) {
        OutlinedButton(
            onClick = {
                VaultBiometric.unlock(
                    activity,
                    onDone = onUnlocked,
                    onErr = {
                        msg = it
                        meta = VaultManager.readMeta(context)
                    },
                )
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(Tr.t("Unlock with fingerprint")) }
    }
}
