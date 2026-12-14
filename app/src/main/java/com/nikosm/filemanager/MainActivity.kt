package com.nikosm.filemanager

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import com.nikosm.filemanager.ui.FileManagerApp
import com.nikosm.filemanager.data.Prefs
import com.nikosm.filemanager.ui.clearOpenWithCache
import com.nikosm.filemanager.ui.SmbTestScreen
import com.nikosm.filemanager.ui.StreamTestScreen
import com.nikosm.filemanager.ui.SyncTestScreen

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        clearOpenWithCache(this)
        Prefs.init(this)
        // Development harnesses stay reachable from the shell (see docs); anything else opens the app.
        val extras = intent
        val sync = extras?.getStringExtra("sync") != null
        val stream = extras?.getStringExtra("stream") != null
        val host = extras?.getStringExtra("host")
        val shortcutStorage = extras?.getStringExtra("shortcut_storage")
        val shortcutPath = extras?.getStringExtra("shortcut_path")
        setContent {
            when {
                stream -> MaterialTheme {
                    StreamTestScreen(
                        initialHost = host ?: "",
                        initialShare = extras?.getStringExtra("share") ?: "",
                        initialUser = extras?.getStringExtra("user") ?: "",
                        initialPath = extras?.getStringExtra("path") ?: "filemanager-test/video.mp4",
                    )
                }

                sync -> MaterialTheme {
                    SyncTestScreen(
                        initialHost = host ?: "",
                        initialShare = extras?.getStringExtra("share") ?: "",
                        initialUser = extras?.getStringExtra("user") ?: "",
                        initialLocal = extras?.getStringExtra("local") ?: "sync-local",
                        initialRemote = extras?.getStringExtra("remote") ?: "filemanager-test",
                    )
                }

                host != null -> MaterialTheme {
                    SmbTestScreen(
                        initialHost = host,
                        initialShare = extras?.getStringExtra("share") ?: "",
                        initialUser = extras?.getStringExtra("user") ?: "",
                        initialDir = extras?.getStringExtra("dir") ?: "filemanager-smoketest",
                    )
                }

                else -> FileManagerApp(openStorage = shortcutStorage, openPath = shortcutPath)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }
}
