package com.nikosm.filemanager.vault

import java.io.IOException
import java.io.StringReader
import java.io.StringWriter
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import java.util.Properties
import javax.crypto.AEADBadTagException

class WrongPasswordException : Exception("wrong password")

class VaultLockedOutException(val until: Long, val now: Long) :
    Exception("vault is locked out for ${(until - now) / 1000} s")

/**
 * The unencrypted vault meta file (`.vault/meta`): KDF parameters, the vault key wrapped by the
 * password-derived key (and optionally by a biometric-gated Keystore key, opaque here), and the
 * wrong-password lockout state. Everything else in the vault is encrypted.
 */
data class VaultMeta(
    val version: Int = 1,
    val iterations: Int = Kdf.DEFAULT_ITERATIONS,
    val salt: ByteArray,
    val passwordNonce: ByteArray,
    val passwordWrap: ByteArray,
    val biometricNonce: ByteArray? = null,
    val biometricWrap: ByteArray? = null,
    val failedAttempts: Int = 0,
    val lockedUntil: Long = 0L,
    /**
     * The user wants fingerprint unlock (it was enrolled). Kept when the Keystore key is invalidated
     * so the next password unlock can re-enroll with one fingerprint; cleared only when the user
     * turns fingerprint unlock off.
     */
    val biometricWanted: Boolean = false,
) {
    fun isLocked(now: Long): Boolean = lockedUntil > now

    fun hasBiometric(): Boolean = biometricNonce != null && biometricWrap != null

    fun registerFailure(now: Long): VaultMeta {
        val n = failedAttempts + 1
        return if (n >= MAX_ATTEMPTS) copy(failedAttempts = 0, lockedUntil = now + LOCKOUT_MS)
        else copy(failedAttempts = n)
    }

    fun registerSuccess(): VaultMeta = copy(failedAttempts = 0, lockedUntil = 0L)

    fun unwrapVaultKey(password: String): ByteArray {
        val kek = Kdf.deriveKey(password, salt, iterations)
        return try {
            AesGcm.open(kek, passwordNonce, passwordWrap, PASSWORD_WRAP_AAD)
        } catch (e: AEADBadTagException) {
            throw WrongPasswordException()
        } catch (e: GeneralSecurityException) {
            throw WrongPasswordException()
        }
    }

    fun rewrapPassword(vaultKey: ByteArray, newPassword: String): VaultMeta {
        // A fresh salt on every password change: the new KDF output must not be comparable
        // with the old one (or the old password's derived key).
        val newSalt = Kdf.newSalt()
        val kek = Kdf.deriveKey(newPassword, newSalt, iterations)
        val nonce = ByteArray(AesGcm.NONCE_BYTES).also { random.nextBytes(it) }
        val wrap = AesGcm.seal(kek, nonce, vaultKey, PASSWORD_WRAP_AAD)
        return copy(salt = newSalt, passwordNonce = nonce, passwordWrap = wrap)
    }

    fun withBiometric(nonce: ByteArray, wrap: ByteArray): VaultMeta =
        copy(biometricNonce = nonce, biometricWrap = wrap, biometricWanted = true)

    /** User turned fingerprint unlock off: drop the wrap and the wish. */
    fun withoutBiometric(): VaultMeta =
        copy(biometricNonce = null, biometricWrap = null, biometricWanted = false)

    /**
     * The Keystore key was invalidated (sensor lockout after many failed reads, or changed
     * fingerprints): the wrap is dead, but the wish is kept so a password unlock re-enrolls it.
     */
    fun resetBiometric(): VaultMeta =
        copy(biometricNonce = null, biometricWrap = null, biometricWanted = true)

    fun encode(): String {
        val p = Properties()
        p["version"] = version.toString()
        p["iterations"] = iterations.toString()
        p["salt"] = b64(salt)
        p["passwordNonce"] = b64(passwordNonce)
        p["passwordWrap"] = b64(passwordWrap)
        if (biometricNonce != null) p["biometricNonce"] = b64(biometricNonce)
        if (biometricWrap != null) p["biometricWrap"] = b64(biometricWrap)
        p["biometricWanted"] = biometricWanted.toString()
        p["failedAttempts"] = failedAttempts.toString()
        p["lockedUntil"] = lockedUntil.toString()
        val sw = StringWriter()
        p.store(sw, null)
        return sw.toString()
    }

    companion object {
        const val MAX_ATTEMPTS = 10
        const val LOCKOUT_MS = 10 * 60 * 1000L
        val PASSWORD_WRAP_AAD = "fmvault:password:v1".toByteArray(Charsets.US_ASCII)
        val BIOMETRIC_WRAP_AAD = "fmvault:biometric:v1".toByteArray(Charsets.US_ASCII)

        private val random = SecureRandom()

        private fun b64(b: ByteArray): String = Base64.getEncoder().encodeToString(b)
        private fun unb64(s: String): ByteArray = Base64.getDecoder().decode(s)

        /** Creates a new vault key (32 random bytes) wrapped by a new password. */
        fun newVault(password: String, iterations: Int = Kdf.DEFAULT_ITERATIONS): Pair<VaultMeta, ByteArray> {
            val vaultKey = ByteArray(32).also { random.nextBytes(it) }
            val salt = Kdf.newSalt()
            val nonce = ByteArray(AesGcm.NONCE_BYTES).also { random.nextBytes(it) }
            val kek = Kdf.deriveKey(password, salt, iterations)
            val wrap = AesGcm.seal(kek, nonce, vaultKey, PASSWORD_WRAP_AAD)
            val meta = VaultMeta(iterations = iterations, salt = salt, passwordNonce = nonce, passwordWrap = wrap)
            return meta to vaultKey
        }

        fun decode(text: String): VaultMeta {
            val p = Properties()
            try {
                p.load(StringReader(text))
            } catch (e: IOException) {
                throw IOException("bad vault meta", e)
            }
            fun need(key: String): String = p.getProperty(key) ?: throw IOException("vault meta: missing $key")
            val bioNonce = p.getProperty("biometricNonce")?.let(::unb64)
            val bioWrap = p.getProperty("biometricWrap")?.let(::unb64)
            return VaultMeta(
                version = (p.getProperty("version") ?: "1").toInt(),
                iterations = need("iterations").toInt(),
                salt = unb64(need("salt")),
                passwordNonce = unb64(need("passwordNonce")),
                passwordWrap = unb64(need("passwordWrap")),
                biometricNonce = bioNonce,
                biometricWrap = bioWrap,
                biometricWanted = p.getProperty("biometricWanted")?.toBoolean() ?: (bioNonce != null && bioWrap != null),
                failedAttempts = (p.getProperty("failedAttempts") ?: "0").toInt(),
                lockedUntil = (p.getProperty("lockedUntil") ?: "0").toLong(),
            )
        }
    }
}
