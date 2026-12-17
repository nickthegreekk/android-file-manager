package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.filled.ViewList
import androidx.compose.material.icons.filled.ViewModule
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.ImageVector
import com.nikosm.filemanager.data.ViewMode

/** Icon for a view mode: list = compact rows, detail = rows with size/date, 3/4 = icon grids. */
fun viewModeIcon(mode: ViewMode): ImageVector = when (mode) {
    ViewMode.LIST -> Icons.Filled.ViewList
    ViewMode.DETAIL -> Icons.Filled.ViewAgenda
    ViewMode.GRID3 -> Icons.Filled.GridView
    ViewMode.GRID4 -> Icons.Filled.ViewModule
}

/** Top-bar button that opens the four view modes (List / Detail list / Three icons / Four icons). */
@Composable
fun ViewModeButton(current: ViewMode, onPick: (ViewMode) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton({ open = true }) { Icon(viewModeIcon(current), Tr.t("View")) }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            ViewMode.entries.forEach { mode ->
                DropdownMenuItem(
                    text = { Text(mode.label + if (mode == current) "  ✓" else "") },
                    leadingIcon = { Icon(viewModeIcon(mode), null) },
                    onClick = {
                        open = false
                        onPick(mode)
                    },
                )
            }
        }
    }
}
