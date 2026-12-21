package com.nikosm.filemanager.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.i18n.Tr

/** Loading: one centred spinner, used wherever a screen waits for its data. */
@Composable
fun LoadingState(modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.primary) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = color)
    }
}

/**
 * Nothing to show — an empty folder, no matches, an empty trash. Same icon, title, optional hint
 * on every screen; [modifier] defaults to filling the screen and centring the block.
 */
@Composable
fun EmptyState(
    title: String,
    modifier: Modifier = Modifier.fillMaxSize(),
    hint: String? = null,
    icon: ImageVector? = null,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) {
    Column(
        modifier.padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (icon != null) {
            Icon(icon, null, tint = color, modifier = Modifier.size(40.dp))
            Spacer(Modifier.height(8.dp))
        }
        Text(title, style = MaterialTheme.typography.bodyLarge, color = color, textAlign = TextAlign.Center)
        if (hint != null) {
            Spacer(Modifier.height(4.dp))
            Text(hint, style = MaterialTheme.typography.bodySmall, color = color, textAlign = TextAlign.Center)
        }
    }
}

/**
 * Something could not be read: warning icon, optional title (what failed), message (why), and a
 * Retry button — or [actions] for a screen that offers different buttons.
 */
@Composable
fun ErrorState(
    title: String? = null,
    message: String? = null,
    modifier: Modifier = Modifier.fillMaxSize(),
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    onRetry: (() -> Unit)? = null,
    actions: (@Composable ColumnScope.() -> Unit)? = null,
) {
    Column(
        modifier.padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Filled.ErrorOutline, null, tint = color, modifier = Modifier.size(40.dp))
        Spacer(Modifier.height(8.dp))
        if (!title.isNullOrEmpty()) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = titleColor, textAlign = TextAlign.Center)
            Spacer(Modifier.height(4.dp))
        }
        if (!message.isNullOrEmpty()) {
            Text(message, style = MaterialTheme.typography.bodySmall, color = color, textAlign = TextAlign.Center)
        }
        if (actions != null) {
            Spacer(Modifier.height(12.dp))
            actions()
        } else if (onRetry != null) {
            Spacer(Modifier.height(12.dp))
            Button(onClick = onRetry) { Text(Tr.t("Retry")) }
        }
    }
}

/** The top-bar navigation icon: Back normally, ✕ (Close) while selecting. */
@Composable
fun SelectionNavIcon(selecting: Boolean, onBack: () -> Unit, onCloseSelection: () -> Unit) {
    IconButton(onClick = { if (selecting) onCloseSelection() else onBack() }) {
        Icon(
            if (selecting) Icons.Filled.Close else Icons.AutoMirrored.Filled.ArrowBack,
            if (selecting) Tr.t("Close") else Tr.t("Back"),
        )
    }
}

/** Title of the selection-mode top bar: "3 selected". */
@Composable
fun SelectionTitle(count: Int) {
    Text("$count " + Tr.t("selected"))
}

/**
 * The selection-mode actions, in the same order on every screen: Share · Copy · Cut · Delete,
 * then the shared ⋮ menu for anything a screen adds (compress, add to vault, open with …).
 */
@Composable
fun SelectionActions(
    onShare: () -> Unit,
    onCopy: () -> Unit,
    onCut: () -> Unit,
    onDelete: () -> Unit,
    canModify: Boolean = true,
    more: (@Composable ColumnScope.(close: () -> Unit) -> Unit)? = null,
) {
    IconButton(onClick = onShare) { Icon(Icons.Filled.Share, Tr.t("Share")) }
    IconButton(onClick = onCopy) { Icon(Icons.Filled.ContentCopy, Tr.t("Copy")) }
    if (canModify) {
        IconButton(onClick = onCut) { Icon(Icons.Filled.ContentCut, Tr.t("Cut")) }
        IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, Tr.t("Delete")) }
    }
    if (more != null) MoreMenu(content = more)
}
