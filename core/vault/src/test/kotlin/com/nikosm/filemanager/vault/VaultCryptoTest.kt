package com.nikosm.filemanager.vault

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

class VaultCryptoTest {

    private val vaultKey = ByteArray(32) { (it * 7 + 3).toByte() }

    private fun bytes(n: Int): ByteArray = ByteArray(n) { (it % 251).toByte() }

    // ---- AesGcm
    @Test
    fun gcmRoundTripAndTamper() {
        val key = ByteArray(32) { 1 }
        val nonce = ByteArray(12) { 2 }
        val ct = AesGcm.seal(key, nonce, "hello vault".toByteArray(), "aad".toByteArray())
        assertArrayEquals("hello vault".toByteArray(), AesGcm.open(key, nonce, ct, "aad".toByteArray()))
        ct[0] = (ct[0].toInt() xor 1).toByte()
        try {
            AesGcm.open(key, nonce, ct, "aad".toByteArray())
            fail("tampered ciphertext accepted")
        } catch (e: Exception) {
            // expected
        }
    }

    // ---- Kdf
    @Test
    fun kdfDeterministicAndSaltDependent() {
        val a = Kdf.deriveKey("Password1", byteArrayOf(1, 2, 3), 1000)
        val b = Kdf.deriveKey("Password1", byteArrayOf(1, 2, 3), 1000)
        val c = Kdf.deriveKey("Password1", byteArrayOf(1, 2, 4), 1000)
        val d = Kdf.deriveKey("Password2", byteArrayOf(1, 2, 3), 1000)
        assertEquals(32, a.size)
        assertArrayEquals(a, b)
        assertFalse(a.contentEquals(c))
        assertFalse(a.contentEquals(d))
    }

    @Test
    fun passwordPolicy() {
        assertEquals(Kdf.PasswordProblem.TOO_SHORT, Kdf.validatePassword("Abc1"))
        assertEquals(Kdf.PasswordProblem.NO_CAPITAL, Kdf.validatePassword("abcdef"))
        assertNull(Kdf.validatePassword("Abcdef"))
        assertNull(Kdf.validatePassword("A!@#12"))   // symbols allowed
        assertNull(Kdf.validatePassword("Abcdefghijklmnop1234567890!@#\$%^&*()"))
    }

    // ---- VaultMeta
    @Test
    fun newVaultWrapUnwrapAndChangePassword() {
        val (meta, key) = VaultMeta.newVault("Secret1", iterations = 1000)
        assertArrayEquals(key, meta.unwrapVaultKey("Secret1"))
        try {
            meta.unwrapVaultKey("Wrong12")
            fail("wrong password accepted")
        } catch (e: WrongPasswordException) {
            // expected
        }
        val changed = meta.rewrapPassword(key, "Newpass1")
        // A password change derives a fresh salt, not the old one.
        assertFalse(meta.salt.contentEquals(changed.salt))
        assertArrayEquals(key, changed.unwrapVaultKey("Newpass1"))
        try {
            changed.unwrapVaultKey("Secret1")
            fail("old password still works")
        } catch (e: WrongPasswordException) {
            // expected
        }
    }

    @Test
    fun metaEncodeDecodeRoundTrip() {
        val (meta, key) = VaultMeta.newVault("Secret1", iterations = 1000)
        val withBio = meta.withBiometric(ByteArray(12) { 5 }, ByteArray(48) { 6 }).copy(failedAttempts = 3, lockedUntil = 123456L)
        val back = VaultMeta.decode(withBio.encode())
        assertEquals(withBio.iterations, back.iterations)
        assertArrayEquals(withBio.salt, back.salt)
        assertArrayEquals(withBio.biometricNonce, back.biometricNonce)
        assertArrayEquals(withBio.biometricWrap, back.biometricWrap)
        assertEquals(3, back.failedAttempts)
        assertEquals(123456L, back.lockedUntil)
        assertTrue(back.hasBiometric())
        assertFalse(meta.hasBiometric())
        assertArrayEquals(key, back.unwrapVaultKey("Secret1"))
        assertFalse(back.withoutBiometric().hasBiometric())
        assertTrue(back.biometricWanted)
        assertFalse(back.withoutBiometric().biometricWanted)
    }

    @Test
    fun biometricWishSurvivesKeyInvalidation() {
        val (meta, _) = VaultMeta.newVault("Secret1", iterations = 1000)
        assertFalse(meta.biometricWanted)
        val withBio = meta.withBiometric(ByteArray(12) { 1 }, ByteArray(48) { 2 })
        assertTrue(withBio.biometricWanted)
        val reset = withBio.resetBiometric()
        assertFalse(reset.hasBiometric())
        assertTrue(reset.biometricWanted)
        val back = VaultMeta.decode(reset.encode())
        assertFalse(back.hasBiometric())
        assertTrue(back.biometricWanted)
        // A meta file from before the flag existed: a wrap means fingerprint was wanted.
        val legacy = withBio.encode().lineSequence().filterNot { it.startsWith("biometricWanted") }.joinToString("\n")
        val old = VaultMeta.decode(legacy)
        assertTrue(old.hasBiometric())
        assertTrue(old.biometricWanted)
        val legacyOff = meta.encode().lineSequence().filterNot { it.startsWith("biometricWanted") }.joinToString("\n")
        assertFalse(VaultMeta.decode(legacyOff).biometricWanted)
    }

    @Test
    fun lockoutAfterTenFailures() {
        var meta = VaultMeta.newVault("Secret1", iterations = 1000).first
        val now = 1_000_000L
        repeat(9) { meta = meta.registerFailure(now) }
        assertEquals(9, meta.failedAttempts)
        assertFalse(meta.isLocked(now))
        meta = meta.registerFailure(now)          // 10th
        assertTrue(meta.isLocked(now))
        assertFalse(meta.isLocked(now + VaultMeta.LOCKOUT_MS + 1))
        assertEquals(now + VaultMeta.LOCKOUT_MS, meta.lockedUntil)
        assertEquals(0, meta.failedAttempts)
        val ok = meta.registerSuccess()
        assertEquals(0L, ok.lockedUntil)
        assertEquals(0, ok.failedAttempts)
    }

    // ---- ChunkedFile
    private fun roundTrip(size: Int, chunk: Int = 1024) {
        val plain = bytes(size)
        val ct = ChunkedFile.encryptAll(plain, vaultKey, chunk)
        val back = ChunkedFile.decryptAll(ct, vaultKey)
        assertArrayEquals("size $size chunk $chunk", plain, back)
        // RangeInput: read the whole and slices from random offsets
        val layout = ChunkedFile.layout(ct.size.toLong(), chunk)
        assertEquals(size.toLong(), layout.plainSize)
        fun openAt(off: Long) = ByteArrayInputStream(ct, off.toInt(), ct.size - off.toInt())
        ChunkedFile.RangeInput(::openAt, ct.size.toLong(), vaultKey).use { assertEquals(size, it.readBytes().size) }
        for (start in listOf(0, 1, chunk - 1, chunk, chunk + 1, maxOf(0, size - 1), size).filter { it in 0..size }) {
            ChunkedFile.RangeInput(::openAt, ct.size.toLong(), vaultKey, start.toLong()).use { inp ->
                val got = inp.readBytes()
                assertArrayEquals("slice at $start of $size", plain.copyOfRange(start, size), got)
            }
        }
    }

    @Test
    fun chunkRoundTripsAllBoundaries() {
        for (size in listOf(0, 1, 15, 16, 511, 512, 1023, 1024, 1025, 2048, 2048 + 7, 5 * 1024 + 13)) {
            roundTrip(size)
        }
    }

    @Test
    fun chunkTamperAndTruncationDetected() {
        val plain = bytes(3000)
        val ct = ChunkedFile.encryptAll(plain, vaultKey, 1024)
        // tamper in the middle of a chunk
        val bad = ct.copyOf()
        bad[ChunkedFile.HEADER_SIZE + 10] = (bad[ChunkedFile.HEADER_SIZE + 10].toInt() xor 0x55).toByte()
        try {
            ChunkedFile.decryptAll(bad, vaultKey)
            fail("tampered blob accepted")
        } catch (e: IOException) {
            // expected
        }
        // wrong vault key
        try {
            ChunkedFile.decryptAll(ct, ByteArray(32) { 9 })
            fail("wrong vault key accepted")
        } catch (e: IOException) {
            // expected
        }
        // truncation (drop the terminator)
        try {
            ChunkedFile.decryptAll(ct.copyOf(ct.size - 16), vaultKey)
            fail("truncated blob accepted")
        } catch (e: IOException) {
            // expected
        }
        // trailing garbage
        try {
            ChunkedFile.decryptAll(ct + byteArrayOf(0, 0, 0), vaultKey)
            fail("trailing data accepted")
        } catch (e: IOException) {
            // expected
        }
        // chunk reordering: swap two full chunks
        val reordered = ct.copyOf()
        val c = 1024 + 16
        for (i in 0 until c) {
            val t = reordered[ChunkedFile.HEADER_SIZE + i]
            reordered[ChunkedFile.HEADER_SIZE + i] = reordered[ChunkedFile.HEADER_SIZE + c + i]
            reordered[ChunkedFile.HEADER_SIZE + c + i] = t
        }
        try {
            ChunkedFile.decryptAll(reordered, vaultKey)
            fail("reordered chunks accepted")
        } catch (e: IOException) {
            // expected
        }
    }

    // ---- VaultIndex
    @Test
    fun indexRoundTripTreeAndTrash() {
        val idx = VaultIndex()
        idx.put(VaultEntry("d1", null, "Photos", true))
        idx.put(VaultEntry("f1", "d1", "a.jpg", false, 100, 111))
        idx.put(VaultEntry("f2", "d1", "b.jpg", false, 200, 222, thumb = "t1"))
        idx.put(VaultEntry("f3", null, "note.txt", false, 5, 333))
        val back = VaultIndex.decode(idx.encode())
        assertEquals(4, back.size)
        assertEquals(listOf("Photos", "note.txt"), back.children(null).map { it.name })
        assertEquals(listOf("a.jpg", "b.jpg"), back.findByPath(listOf("Photos"))!!.let { back.children(it.id) }.map { it.name })
        assertNull(back.findByPath(listOf("note.txt", "a")))
        assertNotNull(back.findByPath(listOf("Photos", "a.jpg")))
        back.trash("d1", 5000)
        assertTrue(back.all().filter { it.parentId == "d1" }.all { it.trashed })
        assertEquals(listOf("d1", "f1", "f2"), back.trashed().map { it.id }.sorted())
        assertEquals(listOf("note.txt"), back.children(null).map { it.name })
        back.restore("d1")
        assertTrue(back.trashed().isEmpty())
        assertEquals(listOf("Photos", "note.txt"), back.children(null).map { it.name })
        assertEquals(listOf("Photos", "a.jpg"), back.pathOf(back.get("f1")!!))
    }

    @Test
    fun indexRejectsGarbage() {
        try {
            VaultIndex.decode("not an index".toByteArray())
            fail("garbage accepted")
        } catch (e: IOException) {
            // expected
        }
    }
}

