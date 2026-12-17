package com.nikosm.filemanager.ui
import com.nikosm.filemanager.i18n.Tr

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.nikosm.filemanager.MainActivity
import com.nikosm.filemanager.R
import com.nikosm.filemanager.data.Bookmark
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
    val shortcut = ShortcutInfoCompat.Builder(context, Tr.t("file:") + storageId + ":" + path.toString())
        .setShortLabel(path.name.take(30))
        .setLongLabel(path.name)
        .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
        .setIntent(intent)
        .build()
    ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
    return true
}

/**
 * Replaces the app's dynamic shortcuts (long-press the launcher icon) with the first few
 * bookmarks. Called from Home whenever the bookmark list changes; max is the launcher's limit
 * minus one slot kept for the app's own entries.
 */
fun updateBookmarkShortcuts(context: Context, bookmarks: List<Bookmark>) {
    runCatching {
        val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)
        val limit = minOf(max - 1, 4).coerceAtLeast(0)
        val shortcuts = bookmarks.take(limit).map { b ->
            val intent = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                putExtra("shortcut_storage", b.storageId)
                putExtra("shortcut_path", b.path.toString())
                putExtra("shortcut_dir", true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            ShortcutInfoCompat.Builder(context, Tr.t("bookmark:") + b.id)
                .setShortLabel(b.name.take(25))
                .setLongLabel((Tr.t("Bookmark · ") + b.name).take(60))
                .setIcon(IconCompat.createWithResource(context, R.mipmap.ic_launcher))
                .setIntent(intent)
                .build()
        }
        ShortcutManagerCompat.setDynamicShortcuts(context, shortcuts)
    }
}
