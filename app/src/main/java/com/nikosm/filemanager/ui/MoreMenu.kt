package com.nikosm.filemanager.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.nikosm.filemanager.i18n.Tr

/**
 * The app's one overflow menu: a ⋮ button at the far right of the top bar. Everything that is an
 * option or a secondary action (sort, album filter, hidden files, system apps, print, share,
 * empty trash …) lives in here, the same way on every screen. [content] gets a close lambda.
 */
@Composable
fun MoreMenu(content: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Filled.MoreVert, Tr.t("More")) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            content { open = false }
        }
    }
}

/** Small heading inside a [MoreMenu] (Sort, Album …). */
@Composable
fun MenuHeading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 4.dp),
    )
}

/** A [MoreMenu] entry with the ✓ mark on the current choice. */
@Composable
fun CheckMenuItem(text: String, checked: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text + if (checked) "  ✓" else "") },
        leadingIcon = if (icon != null) {
            { Icon(icon, null) }
        } else null,
        onClick = onClick,
    )
}

/** A [MoreMenu] entry that is on or off, marked with a check at the right when it is on. */
@Composable
fun ToggleMenuItem(text: String, checked: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text) },
        leadingIcon = if (icon != null) {
            { Icon(icon, null) }
        } else null,
        trailingIcon = { if (checked) Icon(Icons.Filled.Check, Tr.t("On")) },
        onClick = onClick,
    )
}

/** A [MoreMenu] entry for a one-off action (Print, Share, Empty trash …). */
@Composable
fun ActionMenuItem(text: String, icon: ImageVector? = null, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text) },
        leadingIcon = if (icon != null) {
            { Icon(icon, null) }
        } else null,
        onClick = onClick,
    )
}
