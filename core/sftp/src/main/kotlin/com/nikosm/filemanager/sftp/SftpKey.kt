package com.nikosm.filemanager.sftp

import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.Base64

/**
 * OpenSSH ed25519 keys for SFTP public-key authentication.
 *
 * generateEd25519 makes an unencrypted "openssh-key-v1" PEM using the bundled Bouncy Castle;
 * parsePrivate reads such a PEM back (to normalise an imported key and to derive the public
 * line the user adds to the server's authorized_keys).
 */
object SftpKey {
    private const val BEGIN = "-----BEGIN OPENSSH PRIVATE KEY-----"
    private const val END = "-----END OPENSSH PRIVATE KEY-----"
    private val rnd = SecureRandom()

    class BadKey(message: String) : Exception(message)

    data class Generated(val privatePem: String, val publicLine: String)

    data class Parsed(val seed: ByteArray, val publicKey: ByteArray, val comment: String)

    private class R(val b: ByteArray, var p: Int = 0) {
        fun u32(): Int {
            if (p + 4 > b.size) throw BadKey("Truncated key")
            val v = ((b[p].toInt() and 0xff) shl 24) or ((b[p + 1].toInt() and 0xff) shl 16) or
                ((b[p + 2].toInt() and 0xff) shl 8) or (b[p + 3].toInt() and 0xff)
            p += 4
            return v
        }

        fun bytes(): ByteArray {
            val n = u32()
            if (n < 0 || p + n > b.size) throw BadKey("Truncated key")
            val out = b.copyOfRange(p, p + n)
            p += n
            return out
        }

        fun str(): String = String(bytes(), Charsets.UTF_8)
    }

    private fun u32(n: Int): ByteArray =
        byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())

    private fun str(b: ByteArray): ByteArray = u32(b.size) + b

    private fun str(s: String): ByteArray = str(s.toByteArray(Charsets.UTF_8))

    fun generateEd25519(comment: String = ""): Generated {
        ensureBundledBouncyCastle()
        val kp = java.security.KeyPairGenerator.getInstance("Ed25519", "BC").generateKeyPair()
        val pkcs8 = kp.private.encoded
        val x509 = kp.public.encoded
        // PKCS#8 v1 embeds the public key after the 32-byte seed: 04 22 04 20 <seed>
        var off = -1
        for (i in 0..pkcs8.size - 4) {
            if (pkcs8[i] == 4.toByte() && pkcs8[i + 1] == 0x22.toByte() && pkcs8[i + 2] == 4.toByte() && pkcs8[i + 3] == 0x20.toByte()) {
                off = i + 4
                break
            }
        }
        if (off < 0 || off + 32 > pkcs8.size) throw IllegalStateException("unexpected private key encoding")
        val seed = pkcs8.copyOfRange(off, off + 32)
        val pub = x509.copyOfRange(x509.size - 32, x509.size)
        ensureBundledBouncyCastle()
        val derived = org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded
        if (!derived.contentEquals(pub)) throw IllegalStateException("key pair mismatch")
        val c = comment.trim()
        return Generated(encodePrivate(seed, pub, c), publicLine(pub, c))
    }

    fun publicLine(publicKey: ByteArray, comment: String = ""): String {
        val blob = str("ssh-ed25519".toByteArray(Charsets.US_ASCII)) + str(publicKey)
        val line = "ssh-ed25519 " + Base64.getEncoder().encodeToString(blob)
        return if (comment.isBlank()) line else line + " " + comment.trim()
    }

    fun encodePrivate(seed: ByteArray, pub: ByteArray, comment: String = ""): String {
        val pubBlob = str("ssh-ed25519".toByteArray(Charsets.US_ASCII)) + str(pub)
        val check = rnd.nextInt()
        val priv = ByteArrayOutputStream()
        priv.write(u32(check)); priv.write(u32(check))
        priv.write(str("ssh-ed25519".toByteArray(Charsets.US_ASCII)))
        priv.write(str(pub))
        priv.write(str(seed + pub))
        priv.write(str(comment))
        var pad = 1
        while (priv.size() % 8 != 0) priv.write(pad++)
        val all = ByteArrayOutputStream()
        all.write("openssh-key-v1".toByteArray(Charsets.US_ASCII)); all.write(0)
        all.write(str("none")); all.write(str("none")); all.write(str(ByteArray(0)))
        all.write(u32(1))
        all.write(str(pubBlob))
        all.write(str(priv.toByteArray()))
        val b64 = Base64.getMimeEncoder(70, ByteArray(1) { 10 }).encodeToString(all.toByteArray())
        return BEGIN + "\n" + b64 + "\n" + END + "\n"
    }

    fun parsePrivate(pem: String): Parsed {
        val text = pem.replace("\r", "")
        val b = text.indexOf(BEGIN)
        val e = text.indexOf(END)
        if (b < 0 || e < b) throw BadKey("Not an OpenSSH private key")
        val body = text.substring(b + BEGIN.length, e).filter { !it.isWhitespace() }
        val raw = try { Base64.getDecoder().decode(body) } catch (x: IllegalArgumentException) { throw BadKey("Not an OpenSSH private key") }
        val magic = "openssh-key-v1".toByteArray(Charsets.US_ASCII)
        if (raw.size < magic.size + 1 || !raw.copyOfRange(0, magic.size).contentEquals(magic) || raw[magic.size] != 0.toByte())
            throw BadKey("Not an OpenSSH private key")
        val r = R(raw, magic.size + 1)
        val cipher = r.str()
        val kdf = r.str()
        r.bytes()
        val n = r.u32()
        if (n != 1) throw BadKey("Only single-key files are supported")
        r.bytes()
        if (cipher != "none" || kdf != "none") throw BadKey("Encrypted keys are not supported — remove the passphrase first")
        val block = r.bytes()
        val p = R(block, 0)
        val c1 = p.u32(); val c2 = p.u32()
        if (c1 != c2) throw BadKey("Key is encrypted or corrupt")
        val type = p.str()
        if (type != "ssh-ed25519") throw BadKey("Only ed25519 keys are supported")
        val pub = p.bytes()
        val sk = p.bytes()
        if (pub.size != 32 || sk.size != 64 || !sk.copyOfRange(32, 64).contentEquals(pub)) throw BadKey("Bad ed25519 key")
        val comment = if (p.p < block.size) p.str() else ""
        val seed32 = sk.copyOfRange(0, 32)
        ensureBundledBouncyCastle()
        val derived = org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters(seed32, 0).generatePublicKey().encoded
        if (!derived.contentEquals(pub)) throw BadKey("Key does not match its public half")
        return Parsed(seed32, pub, comment)
    }
}
