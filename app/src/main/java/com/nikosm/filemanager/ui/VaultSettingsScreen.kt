@file:OptIn(ExperimentalMaterial3Api::class)

package com.nikosm.filemanager.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.biometric.BiometricManager
import androidx.fragment.app.FragmentActivity
import com.nikosm.filemanager.i18n.Tr
import com.nikosm.filemanager.vault.VaultBiometric
import com.nikosm.filemanager.vault.VaultManager
import com.nikosm.filemanager.vault.findFragmentActivity

@Composable
fun VaultSettingsScreen(onBack: () -> Unit, onOpenVault: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) { context.findFragmentActivity() }
    val unlocked by VaultManager.unlocked.collectAsState()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Tr.t("Vault settings")) },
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
            VaultSettingsContent(Modifier.padding(padding), activity, onBack)
        }
    }
}

@Composable
private fun VaultSettingsContent(mod: Modifier, activity: FragmentActivity?, onLocked: () -> Unit) {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    val meta = remember(tick) { VaultManager.readMeta(context) }

    Column(mod.fillMaxSize().verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 32.dp)) {
        var bioMsg by remember { mutableStateOf<String?>(null) }
        val bioStatus = VaultBiometric.status(context)
        val bioAvailable = bioStatus == BiometricManager.BIOMETRIC_SUCCESS
        val bioOn = meta?.hasBiometric() == true
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(Tr.t("Fingerprint unlock"), style = MaterialTheme.typography.bodyMedium)
                Text(
                    Tr.t("Adding or changing fingerprints on the phone resets this — unlock with the password and enable it again."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!bioAvailable) Text(
                    Tr.t(
                        if (bioStatus == BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED) "No fingerprint is set up on this phone."
                        else "Fingerprint sensor is temporarily unavailable — try again later.",
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (meta?.biometricWanted == true && !bioOn) Text(
                    Tr.t("Fingerprint unlock was reset — it will be enabled again after the next password unlock."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
                if (bioMsg != null) Text(bioMsg.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            Spacer(Modifier.width(12.dp))
            Switch(
                checked = bioOn,
                enabled = bioAvailable,
                onCheckedChange = { want ->
                    bioMsg = null
                    val m = VaultManager.readMeta(context)
                    if (m == null) {
                        bioMsg = "no vault"
                    } else if (want) {
                        if (activity == null) {
                            bioMsg = "unavailable"
                        } else {
                            VaultBiometric.enroll(activity, onDone = { tick++; bioMsg = null }, onErr = { bioMsg = it })
                        }
                    } else {
                        VaultManager.writeMeta(context, m.withoutBiometric())
                        VaultBiometric.reset()
                        tick++
                    }
                },
            )
        }

        HorizontalDivider(Modifier.padding(vertical = 12.dp))

        Button(
            onClick = {
                VaultManager.lock()
                onLocked()
            },
            modifier = Modifier.padding(horizontal = 20.dp).fillMaxWidth(),
        ) { Text(Tr.t("Lock vault now")) }
    }
}
