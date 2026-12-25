package io.github.atuynee.musebridge.engine

import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Passphrase encryption for the optional "include pairing token" backup option:
 * PBKDF2-HMAC-SHA256 (120k iterations, random 16-byte salt) → AES-256-GCM (random 12-byte IV).
 * Output is a small JSON object; nothing secret is stored in the clear.
 */
object SecretBox {
    private const val ITERATIONS = 120_000
    const val MIN_ITERATIONS = 1_000
    const val MAX_ITERATIONS = 2_000_000
    private const val KDF = "PBKDF2WithHmacSHA256"
    private const val CIPHER = "AES/GCM/NoPadding"

    fun encrypt(passphrase: String, plaintext: String, iterations: Int = ITERATIONS): Map<String, Any?> {
        require(passphrase.length >= 8) { "passphrase must be at least 8 characters" }
        val rnd = SecureRandom()
        val salt = ByteArray(16).also { rnd.nextBytes(it) }
        val iv = ByteArray(12).also { rnd.nextBytes(it) }
        val c = Cipher.getInstance(CIPHER)
        c.init(Cipher.ENCRYPT_MODE, key(passphrase, salt, iterations), GCMParameterSpec(128, iv))
        val ct = c.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val b64 = Base64.getEncoder()
        return linkedMapOf(
            "alg" to CIPHER, "kdf" to KDF, "iterations" to iterations,
            "salt" to b64.encodeToString(salt), "iv" to b64.encodeToString(iv), "ct" to b64.encodeToString(ct)
        )
    }

    /** Throws IllegalArgumentException on a wrong passphrase or tampered data. */
    fun decrypt(passphrase: String, box: JObj): String {
        require(box.str("alg") == CIPHER && box.str("kdf") == KDF) { "unsupported encryption format" }
        // The iteration count comes from the (untrusted) file: bound it so a crafted backup
        // cannot freeze the app with billions of PBKDF2 rounds.
        val iterations = box.int("iterations", ITERATIONS)
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) { "unsupported key-derivation cost ($iterations)" }
        val d = Base64.getDecoder()
        return try {
            val c = Cipher.getInstance(CIPHER)
            c.init(Cipher.DECRYPT_MODE, key(passphrase, d.decode(box.str("salt")), iterations),
                GCMParameterSpec(128, d.decode(box.str("iv"))))
            String(c.doFinal(d.decode(box.str("ct"))), Charsets.UTF_8)
        } catch (e: Exception) {
            throw IllegalArgumentException("wrong passphrase or damaged data")
        }
    }

    private fun key(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, 256)
        val raw = SecretKeyFactory.getInstance(KDF).generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(raw, "AES")
    }
}
