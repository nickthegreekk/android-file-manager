package com.nikosm.filemanager

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import com.nikosm.filemanager.data.Prefs
import com.nikosm.filemanager.ui.FileManagerApp
import com.nikosm.filemanager.ui.Incoming
import com.nikosm.filemanager.ui.clearOpenWithCache
import com.nikosm.filemanager.ui.clearShareCache
import com.nikosm.filemanager.ui.incomingFrom

/** What the current launch intent asked for: a launcher shortcut, or a shared/opened file. */
private data class LaunchRequest(
    val token: Long,
    val shortcutStorage: String? = null,
    val shortcutPath: String? = null,
    val shortcutDir: Boolean = false,
    val incoming: Incoming? = null,
)

class MainActivity : FragmentActivity() {

    private companion object {
        const val KEY_LAUNCH_TOKEN = "launch_token"
        const val KEY_NEXT_TOKEN = "next_token"
    }

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // Replaced (not recreated) on onNewIntent: a new share or shortcut updates this state so the
    // Compose tree stays alive — playback, navigation state and unsaved editor text survive, and
    // every new intent gets a fresh token instead of being swallowed by a "handled" flag.
    private val launch = mutableStateOf<LaunchRequest?>(null)
    private var nextToken = (1L shl 40) + 1

    private fun requestOf(intent: Intent?, token: Long): LaunchRequest? {
        if (intent == null) return null
        val storage = intent.getStringExtra("shortcut_storage")
        val path = intent.getStringExtra("shortcut_path")
        val incoming = incomingFrom(intent)
        if (storage == null && incoming == null) return null
        return LaunchRequest(
            token = token,
            shortcutStorage = storage,
            shortcutPath = path,
            shortcutDir = intent.getBooleanExtra("shortcut_dir", false),
            incoming = incoming,
        )
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Leaving the app while a video plays shrinks it into Picture-in-Picture.
        com.nikosm.filemanager.ui.VideoPip.tryEnter()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        clearOpenWithCache(this)
        clearShareCache(this)
        com.nikosm.filemanager.data.FsFactory.clearTempRoot(this)
        Prefs.init(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val extras = intent
        // The same intent replayed by a recreation keeps the same token (so it is not handled
        // twice); onNewIntent gets a fresh one. The token is saved in the instance state, never
        // derived from intent.hashCode(), which is not guaranteed to survive parceling.
        savedInstanceState?.getLong(KEY_NEXT_TOKEN, 0L)?.let { if (it > nextToken) nextToken = it }
        val restoredToken = savedInstanceState?.getLong(KEY_LAUNCH_TOKEN, 0L) ?: 0L
        launch.value = requestOf(intent, if (restoredToken != 0L) restoredToken else nextToken++)
        setContent {
            // Debug builds: the development harnesses (SmbTestScreen, SyncTestScreen,
            // StreamTestScreen) open from the shell. Release: a stub that always returns false.
            if (!DevHarness(extras)) {
                val request = launch.value
                FileManagerApp(
                    openStorage = request?.shortcutStorage,
                    openPath = request?.shortcutPath,
                    openAsFolder = request?.shortcutDir ?: false,
                    incoming = request?.incoming,
                    launchToken = request?.token ?: 0L,
                )
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Lock the vault; when a copy/move/export that touches the vault is still running the lock
        // is deferred to the moment that transfer ends (locking mid-transfer would wipe the key and
        // fail the write with "vault locked"). VaultManager.lockOnBackground() records that.
        com.nikosm.filemanager.vault.VaultManager.lockOnBackground()
    }

    override fun onResume() {
        super.onResume()
        // Back in the foreground: a lock deferred while backgrounded no longer applies.
        com.nikosm.filemanager.vault.VaultManager.cancelBackgroundLock()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Keep the launch token across a recreation (locale/dark-mode change …): the intent is
        // replayed to onCreate and must not be handled as a new share/shortcut a second time.
        outState.putLong(KEY_LAUNCH_TOKEN, launch.value?.token ?: 0L)
        outState.putLong(KEY_NEXT_TOKEN, nextToken)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        launch.value = requestOf(intent, nextToken++)
    }
}
