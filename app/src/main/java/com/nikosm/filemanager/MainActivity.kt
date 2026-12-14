package com.nikosm.filemanager

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import com.nikosm.filemanager.ui.BrowserScreen
import com.nikosm.filemanager.ui.SmbTestScreen

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // `adb shell am start ... -e host 192.168.2.60 -e share hdd320 -e user nikos` opens the
        // SMB harness prefilled, so the only thing typed on the device is the password.
        val host = intent?.getStringExtra("host")
        setContent {
            MaterialTheme {
                if (host != null) {
                    SmbTestScreen(
                        initialHost = host,
                        initialShare = intent?.getStringExtra("share") ?: "",
                        initialUser = intent?.getStringExtra("user") ?: "",
                        initialDir = intent?.getStringExtra("dir") ?: "filemanager-smoketest",
                    )
                } else {
                    BrowserScreen()
                }
            }
        }
    }
}
