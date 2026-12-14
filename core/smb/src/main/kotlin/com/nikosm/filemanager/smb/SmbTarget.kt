package com.nikosm.filemanager.smb

/**
 * Where a share is. Not the credential: the password is passed to [SmbFs] and must come from the
 * app's encrypted storage, never from a config file that gets logged or backed up.
 */
data class SmbTarget(
    val host: String,
    val share: String,
    val username: String = "guest",
    val domain: String? = null,
    val port: Int = 445,
) {
    override fun toString(): String = "smb://$host:$port/$share"
}
