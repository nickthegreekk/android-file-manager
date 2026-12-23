package com.nikosm.filemanager.backup

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class BackupCodecTest {
    private val plain = """{"prefs":{},"storages":["x"]}""".toByteArray(StandardCharsets.UTF_8)

    @Test
    fun encryptThenDecryptRoundTrips() {
        val blob = BackupManager.encryptBytes(plain, "Secret1", iterations = 100_000)
        assertArrayEquals(plain, BackupManager.decryptBytes(blob, "Secret1"))
        assertArrayEquals("FMBKUP01".toByteArray(StandardCharsets.US_ASCII), blob.copyOfRange(0, 8))
        // magic + version + iterations + salt + nonce + GCMM tag at least
        assertTrue(blob.size >= 8 + 1 + 4 + 16 + 12 + 16)
    }

    @Test
    fun wrongPasswordIsANotABackupError() {
        val blob = BackupManager.encryptBytes(plain, "Secret1", iterations = 100_000)
        assertThrows(BackupManager.BadBackup::class.java) { BackupManager.decryptBytes(blob, "Secret2") }
    }

    @Test
    fun tamperedHeaderCiphertextOrShortFileIsRejected() {
        val blob = BackupManager.encryptBytes(plain, "Secret1", iterations = 100_000)
        val headerByte = blob.copyOf().also { it[12] = (it[12].toInt() xor 1).toByte() }
        assertThrows(BackupManager.BadBackup::class.java) { BackupManager.decryptBytes(headerByte, "Secret1") }
        val saltByte = blob.copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() }
        assertThrows(BackupManager.BadBackup::class.java) { BackupManager.decryptBytes(saltByte, "Secret1") }
        val nonceByte = blob.copyOf().also { it[32] = (it[32].toInt() xor 1).toByte() }
        assertThrows(BackupManager.BadBackup::class.java) { BackupManager.decryptBytes(nonceByte, "Secret1") }
        val ctByte = blob.copyOf().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 1).toByte() }
        assertThrows(BackupManager.BadBackup::class.java) { BackupManager.decryptBytes(ctByte, "Secret1") }
        assertThrows(BackupManager.BadBackup::class.java) { BackupManager.decryptBytes(blob.copyOf(10), "Secret1") }
        assertThrows(BackupManager.BadBackup::class.java) { BackupManager.decryptBytes(ByteArray(0), "Secret1") }
    }
}
