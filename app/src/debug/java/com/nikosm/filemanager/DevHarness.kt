package com.nikosm.filemanager

import android.content.Intent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import com.nikosm.filemanager.ui.SmbTestScreen
import com.nikosm.filemanager.ui.StreamTestScreen
import com.nikosm.filemanager.ui.SyncTestScreen

/**
 * Development harnesses — debug builds only, opened from the shell (`am start … -e host …` for
 * SmbTestScreen, `-e sync` for SyncTestScreen, `-e stream` for StreamTestScreen). Returns true
 * when it rendered one. Release builds have a stub that always returns false, so none of this
 * code exists in the release APK.
 */
@Composable
fun DevHarness(extras: Intent?): Boolean = when {
    extras == null -> false
    extras.getStringExtra("stream") != null -> {
        MaterialTheme {
            StreamTestScreen(
                initialHost = extras.getStringExtra("host") ?: "",
                initialShare = extras.getStringExtra("share") ?: "",
                initialUser = extras.getStringExtra("user") ?: "",
                initialPath = extras.getStringExtra("path") ?: "filemanager-test/video.mp4",
            )
        }
        true
    }
    extras.getStringExtra("sync") != null -> {
        MaterialTheme {
            SyncTestScreen(
                initialHost = extras.getStringExtra("host") ?: "",
                initialShare = extras.getStringExtra("share") ?: "",
                initialUser = extras.getStringExtra("user") ?: "",
                initialLocal = extras.getStringExtra("local") ?: "sync-local",
                initialRemote = extras.getStringExtra("remote") ?: "filemanager-test",
            )
        }
        true
    }
    extras.getStringExtra("host") != null -> {
        MaterialTheme {
            SmbTestScreen(
                initialHost = extras.getStringExtra("host") ?: "",
                initialShare = extras.getStringExtra("share") ?: "",
                initialUser = extras.getStringExtra("user") ?: "",
                initialDir = extras.getStringExtra("dir") ?: "filemanager-smoketest",
            )
        }
        true
    }
    else -> false
}
