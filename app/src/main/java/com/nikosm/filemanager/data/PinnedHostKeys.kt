package com.nikosm.filemanager.data

import android.content.Context
import com.nikosm.filemanager.sftp.HostKeyTrust
import com.nikosm.filemanager.sftp.hostKeyFingerprint
import java.security.PublicKey

/**
 * Trust-on-first-use host key pinning for SFTP, persisted in SharedPreferences ("ssh_host_keys"),
 * keyed by host:port. The first connection pins the server's SHA-256 fingerprint; any later
 * connection that presents a different key is refused (the SSH handshake fails before auth).
 */
class PinnedHostKeys private constructor(context: Context) : HostKeyTrust {

    private val prefs = context.applicationContext.getSharedPreferences("ssh_host_keys", Context.MODE_PRIVATE)

    override fun verify(host: String, port: Int, key: PublicKey): Boolean {
        val id = "$host:$port"
        val presented = hostKeyFingerprint(key)
        val stored = prefs.getString(id, null)
        if (stored == null) {
            prefs.edit().putString(id, presented).apply()
            return true
        }
        return stored == presented
    }

    companion object {
        @Volatile
        private var instance: PinnedHostKeys? = null

        fun get(context: Context): PinnedHostKeys =
            instance ?: synchronized(this) {
                instance ?: PinnedHostKeys(context).also { instance = it }
            }

        /** Forget the pin for a host — call when a storage is deleted or the user resets it. */
        fun forget(context: Context, host: String, port: Int) {
            context.applicationContext.getSharedPreferences("ssh_host_keys", Context.MODE_PRIVATE)
                .edit().remove("$host:$port").apply()
        }
    }
}
