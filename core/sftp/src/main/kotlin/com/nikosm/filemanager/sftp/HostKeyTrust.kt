package com.nikosm.filemanager.sftp

import java.security.MessageDigest
import java.security.PublicKey
import java.util.Base64

/**
 * Decides whether a server's host key is acceptable. The app passes a trust-on-first-use
 * implementation ([com.nikosm.filemanager.data.PinnedHostKeys]); tests pass [Promiscuous].
 * Returning false makes the SSH handshake fail.
 */
fun interface HostKeyTrust {
    fun verify(host: String, port: Int, key: PublicKey): Boolean

    companion object {
        /** Accepts anything — for tests only. Never pass this from the app. */
        val Promiscuous: HostKeyTrust = HostKeyTrust { _, _, _ -> true }
    }
}

/** OpenSSH-style fingerprint: "SHA256:<base64, no padding>". */
fun hostKeyFingerprint(key: PublicKey): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(key.encoded)
    return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest)
}

/**
 * The server presented a different host key than the pinned one. The marker in the message is
 * what the browser looks for to show the "trust the new key" panel instead of a raw error.
 */
class HostKeyChangedException(cause: Throwable? = null) :
    java.io.IOException("HOST_KEY_CHANGED: the server's host key changed", cause)
