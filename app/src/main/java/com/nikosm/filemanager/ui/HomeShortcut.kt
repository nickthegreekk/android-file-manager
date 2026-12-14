package com.nikosm.filemanager.ui

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.nikosm.filemanager.MainActivity
import com.nikosm.filemanager.R
import com.nikosm.filemanager.fs.FsPath

/**
 * Pins a launcher shortcut for a file: tapping it launches the app straight into that file's
 * viewer/player. Returns false if the launcher does not support pinned shortcuts.
 */
fun pinFileShortcut(context: Context, storageId: String, path: FsPath): Boolean {
    if (!ShortcutManagerCompat.isRequestPinShortcutSupported(context)) return false
    val intent = Intent(context, MainActivity::class.java).apply {
        action = Intent.ACTION_VIEW
        putExtra("shortcut_storage", storageId)
        putExtra("shortcut_path", path.toString())
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
    val shortcut = ShortcutInfoCompat.Builder(context, "file:" + storageId + ":" + path.toString())
        .setShortLabel(path.name.take(30))
        .setLongLabel(path.name)
        .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
        .setIntent(intent)
        .build()
    ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
    return true
}
