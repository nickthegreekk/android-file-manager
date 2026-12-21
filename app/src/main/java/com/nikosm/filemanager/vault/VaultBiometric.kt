package com.nikosm.filemanager.vault
import com.nikosm.filemanager.i18n.Tr

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Finds the [FragmentActivity] inside a Compose context. */
fun Context.findFragmentActivity(): FragmentActivity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is FragmentActivity) return c
        c = c.baseContext
    }
    return null
}

/**
 * Fingerprint unlock: the vault key is wrapped by an Android Keystore AES key that requires
 * BIOMETRIC_STRONG user authentication for every use. New fingerprint enrolment invalidates that
 * key (password still works; re-enrol to get fingerprint back).
 */
object VaultBiometric {
    private const val ALIAS = "filemanager_vault_bio"

    /** BiometricManager result: SUCCESS, ERROR_NONE_ENROLLED, or ERROR_HW_UNAVAILABLE (incl. lockout). */
    fun status(context: Context): Int =
        BiometricManager.from(context)
            .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG)

    fun isAvailable(context: Context): Boolean = status(context) == BiometricManager.BIOMETRIC_SUCCESS

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun existingKey(): SecretKey? =
        (keyStore().getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.secretKey

    private fun getOrCreateKey(): SecretKey {
        existingKey()?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val b = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
        if (Build.VERSION.SDK_INT >= 30) {
            b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        }
        gen.init(b.build())
        return gen.generateKey()
    }

    private fun auth(
        activity: FragmentActivity,
        cipher: Cipher,
        title: String,
        onOk: (Cipher) -> Unit,
        onErr: (String) -> Unit,
    ) {
        val executor = ContextCompat.getMainExecutor(activity)
        val callback = object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                val c = result.cryptoObject?.cipher
                if (c == null) onErr(Tr.t("Authentication failed")) else onOk(c)
            }

            override fun onAuthenticationError(errorCode: Int, errorMessage: CharSequence) {
                onErr(errorMessage.toString())
            }
        }
        val prompt = BiometricPrompt(activity, executor, callback)
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setNegativeButtonText(Tr.t("Cancel"))
            .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .build()
        prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
    }

    /** A new encryption cipher over the Keystore key; an invalidated old key is replaced. */
    private fun encryptCipher(): Cipher {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        return try {
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            cipher
        } catch (e: KeyPermanentlyInvalidatedException) {
            reset()
            val fresh = Cipher.getInstance("AES/GCM/NoPadding")
            fresh.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
            fresh
        }
    }

    /** Wraps the (unlocked) vault key with the Keystore key after a fingerprint prompt. */
    fun enroll(activity: FragmentActivity, onDone: () -> Unit, onErr: (String) -> Unit) {
        try {
            auth(
                activity, encryptCipher(), Tr.t("Enable fingerprint unlock"),
                onOk = { c ->
                    try {
                        val ct = c.doFinal(VaultManager.key())
                        val meta = VaultManager.readMeta(activity) ?: error("no vault")
                        VaultManager.writeMeta(activity, meta.withBiometric(c.iv, ct))
                        onDone()
                    } catch (e: Exception) {
                        onErr(e.message ?: "failed")
                    }
                },
                onErr = onErr,
            )
        } catch (e: Exception) {
            onErr(e.message ?: "failed")
        }
    }

    /** Prompts for a fingerprint, unwraps the vault key and unlocks the vault. */
    fun unlock(activity: FragmentActivity, onDone: () -> Unit, onErr: (String) -> Unit) {
        val meta = VaultManager.readMeta(activity)
        val nonce = meta?.biometricNonce
        val wrap = meta?.biometricWrap
        if (meta == null || nonce == null || wrap == null) {
            onErr(Tr.t("Fingerprint unlock is not set up"))
            return
        }
        val resetMsg = "Fingerprint unlock was reset — unlock with the password and verify your fingerprint to turn it on again"
        val key = existingKey()
        if (key == null) {
            // Keep the wish for fingerprint (resetBiometric): the next password unlock re-enrolls it.
            VaultManager.writeMeta(activity, meta.resetBiometric())
            reset()
            onErr(Tr.t(resetMsg))
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        try {
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce))
        } catch (e: KeyPermanentlyInvalidatedException) {
            // A burst of failed reads (dust, sensor lockout) or changed fingerprints can invalidate
            // the Keystore key. The wrap is dead; keep the wish and re-arm on the next password
            // unlock with one fingerprint instead of silently turning fingerprint unlock off.
            VaultManager.writeMeta(activity, meta.resetBiometric())
            reset()
            onErr(Tr.t(resetMsg))
            return
        }
        auth(
            activity, cipher, Tr.t("Unlock vault"),
            onOk = { c ->
                try {
                    val k = c.doFinal(wrap)
                    VaultManager.unlockWithKey(activity, k)
                    onDone()
                } catch (e: KeyPermanentlyInvalidatedException) {
                    VaultManager.writeMeta(activity, meta.resetBiometric())
                    reset()
                    onErr(Tr.t(resetMsg))
                } catch (e: Exception) {
                    onErr(e.message ?: "failed")
                }
            },
            onErr = onErr,
        )
    }

    fun reset() {
        runCatching { keyStore().deleteEntry(ALIAS) }
    }
}
