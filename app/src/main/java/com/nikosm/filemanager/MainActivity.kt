package com.nikosm.filemanager

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import com.nikosm.filemanager.data.Prefs
import com.nikosm.filemanager.ui.FileManagerApp
import com.nikosm.filemanager.ui.clearOpenWithCache
import com.nikosm.filemanager.ui.incomingFrom
import com.nikosm.filemanager.ui.clearShareCache

class MainActivity : ComponentActivity() {

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        clearOpenWithCache(this)
        clearShareCache(this)
        Prefs.init(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val extras = intent
        val shortcutStorage = extras?.getStringExtra("shortcut_storage")
        val shortcutPath = extras?.getStringExtra("shortcut_path")
        val shortcutDir = extras?.getBooleanExtra("shortcut_dir", false) ?: false
        val incoming = incomingFrom(intent)
        setContent {
            // Debug builds: the development harnesses (SmbTestScreen, SyncTestScreen,
            // StreamTestScreen) open from the shell. Release: a stub that always returns false.
            if (!DevHarness(extras)) {
                FileManagerApp(openStorage = shortcutStorage, openPath = shortcutPath, openAsFolder = shortcutDir, incoming = incoming)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        recreate()
    }
}
