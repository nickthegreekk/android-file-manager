package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.data.Prefs
import com.nikosm.filemanager.fs.FsPath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An "Open with" request: the file and the apps that can open it (collected off the main thread). */
data class OpenWithRequest(val path: FsPath, val apps: List<OpenWithApp>)

/**
 * The in-app "Open with" chooser: the installed apps that can open [fileName], an optional
 * "Text editor" row for files without a built-in viewer, and a "Remember for .ext" switch — with
 * it on, the picked app becomes the default for this extension (see Prefs.openWithDefault).
 */
@Composable
fun OpenWithDialog(
    fileName: String,
    apps: List<OpenWithApp>,
    showOpenAsText: Boolean,
    onApp: (OpenWithApp, remember: Boolean) -> Unit,
    onOpenAsText: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ext = extensionOf(fileName)
    var rememberIt by remember(fileName) { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(Tr.t("Open with")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    fileName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                if (showOpenAsText) {
                    Row(
                        Modifier.fillMaxWidth().clickable(onClick = onOpenAsText).padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Filled.Description, null, modifier = Modifier.size(26.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(Tr.t("Text editor"))
                    }
                }
                apps.forEach { app ->
                    key(app.component.flattenToString()) { OpenWithAppRow(app) { onApp(app, rememberIt) } }
                }
                if (apps.isEmpty() && !showOpenAsText) {
                    Text(
                        Tr.t("No app on this phone can open this file."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 8.dp),
                    )
                }
                if (ext.isNotEmpty() && apps.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            Tr.t("Remember for") + " .$ext",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Switch(checked = rememberIt, onCheckedChange = { rememberIt = it })
                    }
                    Text(
                        Tr.t("Next time this extension opens with the app you pick. Choose “Open with…” in the menu to change it."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(Tr.t("Cancel")) } },
    )
}

@Composable
private fun OpenWithAppRow(app: OpenWithApp, onClick: () -> Unit) {
    val context = LocalContext.current
    var icon by remember(app.component) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(app.component) {
        icon = withContext(Dispatchers.IO) { openWithIcon(context, app) }
    }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val bmp = icon
        if (bmp != null) {
            Image(bmp, contentDescription = null, modifier = Modifier.size(28.dp))
        } else {
            Box(Modifier.size(28.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * The "Open with…" fallback for a file the built-in viewer or player cannot show: opens the
 * in-app app chooser ([OpenWithDialog]) for [path] and hands the file to the picked app, saving it
 * for the extension when the "Remember for .ext" switch is on. [dark] is for the black viewer
 * screens; [textButton] places it in a notice row.
 */
@Composable
fun OpenWithFallbackButton(
    storageId: String,
    path: FsPath,
    modifier: Modifier = Modifier,
    label: String = Tr.t("Open with…"),
    dark: Boolean = false,
    textButton: Boolean = false,
    onFailed: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dialog by remember { mutableStateOf<OpenWithRequest?>(null) }
    val onClick: () -> Unit = {
        scope.launch {
            val apps = withContext(Dispatchers.IO) { openWithApps(context, path.name) }
            dialog = OpenWithRequest(path, apps)
        }
    }
    if (textButton) {
        TextButton(onClick = onClick, modifier = modifier) { Text(label) }
    } else {
        OutlinedButton(
            onClick = onClick,
            modifier = modifier,
            colors = ButtonDefaults.outlinedButtonColors(
                contentColor = if (dark) Color.White else MaterialTheme.colorScheme.primary,
            ),
        ) { Text(label) }
    }
    dialog?.let { req ->
        OpenWithDialog(
            fileName = req.path.name,
            apps = req.apps,
            showOpenAsText = false,
            onApp = { app, remember ->
                dialog = null
                val ext = extensionOf(req.path.name)
                if (remember) {
                    Prefs.setOpenWithDefault(context, ext, app.component.flattenToString(), app.label)
                } else if (Prefs.openWithDefault(context, ext) != null) {
                    // The switch was turned off: forget the remembered app for this extension.
                    Prefs.setOpenWithDefault(context, ext, null)
                }
                scope.launch {
                    launchOpenWithApp(context, storageId, req.path, app).onFailure { e ->
                        onFailed("Open with failed: ${e.message ?: e::class.simpleName}")
                    }
                }
            },
            onOpenAsText = {},
            onDismiss = { dialog = null },
        )
    }
}
