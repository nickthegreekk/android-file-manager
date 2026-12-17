package com.nikosm.filemanager.vault

import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Password-based key derivation and the vault password rule. */
object Kdf {
    const val DEFAULT_ITERATIONS = 600_000
    const val SALT_BYTES = 16
    const val KEY_BITS = 256

    private val random = SecureRandom()

    fun newSalt(): ByteArray = ByteArray(SALT_BYTES).also { random.nextBytes(it) }

    fun deriveKey(password: String, salt: ByteArray, iterations: Int = DEFAULT_ITERATIONS): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS)
        try {
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            return SecretKeySpec(factory.generateSecret(spec).encoded, "AES").encoded
        } finally {
            spec.clearPassword()
        }
    }

    /** The rule: at least 6 characters and at least one capital letter. Symbols are fine. */
    fun validatePassword(password: String): PasswordProblem? = when {
        password.length < 6 -> PasswordProblem.TOO_SHORT
        password.none { it.isUpperCase() } -> PasswordProblem.NO_CAPITAL
        else -> null
    }

    enum class PasswordProblem { TOO_SHORT, NO_CAPITAL }
}
