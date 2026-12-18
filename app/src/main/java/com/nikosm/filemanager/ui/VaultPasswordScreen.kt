@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.i18n.Tr
import com.nikosm.filemanager.vault.Kdf
import com.nikosm.filemanager.vault.VaultManager
import com.nikosm.filemanager.vault.findFragmentActivity
import com.nikosm.filemanager.vault.WrongPasswordException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun VaultPasswordScreen(onBack: () -> Unit, onOpenVault: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findFragmentActivity() }
    val unlocked by VaultManager.unlocked.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Tr.t("Change vault password")) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, Tr.t("Back")) }
                },
            )
        },
    ) { padding ->
        if (!unlocked) {
            Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(Tr.t("Unlock the vault to change its settings."))
                UnlockSection(activity = activity, onUnlocked = {})
            }
        } else {
            VaultPasswordContent(Modifier.padding(padding))
        }
    }
}

@Composable
private fun VaultPasswordContent(mod: Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var oldPw by remember { mutableStateOf("") }
    var newPw by remember { mutableStateOf("") }
    var newPw2 by remember { mutableStateOf("") }
    var pwMsg by remember { mutableStateOf<String?>(null) }
    var pwOk by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    Column(
        mod.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            value = oldPw, onValueChange = { oldPw = it; pwMsg = null },
            label = { Text(Tr.t("Current password")) }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = newPw, onValueChange = { newPw = it; pwMsg = null },
            label = { Text(Tr.t("New password")) }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = newPw2, onValueChange = { newPw2 = it; pwMsg = null },
            label = { Text(Tr.t("Repeat new password")) }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(),
        )
        val problem = Kdf.validatePassword(newPw)
        if (newPw.isNotEmpty() && problem != null) {
            Text(
                Tr.t(if (problem == Kdf.PasswordProblem.TOO_SHORT) "Too short" else "Needs a capital letter"),
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (newPw.isNotEmpty() && newPw != newPw.trim()) Text(Tr.t("Password has a space at the start or end"), color = MaterialTheme.colorScheme.error)
        if (newPw2.isNotEmpty() && newPw != newPw2) Text(Tr.t("Passwords do not match"), color = MaterialTheme.colorScheme.error)
        if (pwMsg != null) {
            Text(pwMsg.orEmpty(), color = if (pwOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error)
        }
        Button(
            onClick = {
                busy = true
                pwMsg = null
                scope.launch {
                    val res: String? = withContext(Dispatchers.Default) {
                        try {
                            VaultManager.changePassword(context, oldPw, newPw)
                            null
                        } catch (e: WrongPasswordException) {
                            "wrong"
                        } catch (e: Exception) {
                            e.message ?: "error"
                        }
                    }
                    busy = false
                    if (res == null) {
                        pwMsg = Tr.t("Password changed")
                        pwOk = true
                        oldPw = ""
                        newPw = ""
                        newPw2 = ""
                    } else {
                        pwOk = false
                        pwMsg = if (res == "wrong") Tr.t("Wrong password") else res
                    }
                }
            },
            enabled = !busy && oldPw.isNotEmpty() && problem == null && newPw.isNotEmpty() && newPw == newPw2,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(Tr.t("Change password")) }
    }
}
