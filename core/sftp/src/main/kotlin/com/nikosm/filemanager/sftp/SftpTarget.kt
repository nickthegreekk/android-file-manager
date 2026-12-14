package com.nikosm.filemanager.sftp

/**
 * Where an SFTP server is. Not the credential: the password is passed to [SftpFs] from the
 * app's encrypted storage.
 */
data class SftpTarget(
    val host: String,
    val username: String,
    val port: Int = 22,
) {
    override fun toString(): String = "sftp://$host:$port"
}
