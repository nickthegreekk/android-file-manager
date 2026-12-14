package com.nikosm.filemanager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import com.nikosm.filemanager.ui.BrowserScreen
import com.nikosm.filemanager.ui.SmbTestScreen
import com.nikosm.filemanager.ui.StreamTestScreen
import com.nikosm.filemanager.ui.SyncTestScreen

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Harnesses are opened from the shell, prefilled, so only the password is typed on device:
        //   -e sync true -e host ... -e share ... -e user ... -e local sync-local -e remote filemanager-test
        //   -e host ... (without -e sync) opens the single-file SMB smoke test
        val extras = intent
        val sync = extras?.getStringExtra("sync") != null
        val host = extras?.getStringExtra("host")
        val stream = extras?.getStringExtra("stream") != null
        setContent {
            MaterialTheme {
                when {
                    stream -> StreamTestScreen(
                        initialHost = host ?: "",
                        initialShare = extras?.getStringExtra("share") ?: "",
                        initialUser = extras?.getStringExtra("user") ?: "",
                        initialPath = extras?.getStringExtra("path") ?: "filemanager-test/video.mp4",
                    )
                    sync -> SyncTestScreen(
                        initialHost = host ?: "",
                        initialShare = extras?.getStringExtra("share") ?: "",
                        initialUser = extras?.getStringExtra("user") ?: "",
                        initialLocal = extras?.getStringExtra("local") ?: "sync-local",
                        initialRemote = extras?.getStringExtra("remote") ?: "filemanager-test",
                    )
                    host != null -> SmbTestScreen(
                        initialHost = host,
                        initialShare = extras?.getStringExtra("share") ?: "",
                        initialUser = extras?.getStringExtra("user") ?: "",
                        initialDir = extras?.getStringExtra("dir") ?: "filemanager-smoketest",
                    )
                    else -> BrowserScreen()
                }
            }
        }
    }
}
