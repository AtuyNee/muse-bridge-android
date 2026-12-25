package io.github.atuynee.musebridge.engine

import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * At-rest envelope for the daemon pairing token: AES-GCM (128-bit tag) with a fresh random IV
 * chosen by the cipher provider (Android Keystore keys require provider-chosen IVs), bound to
 * a fixed AAD so the blob cannot be reused for another purpose.
 *
 * Stored form: `mbk1:<base64 iv>:<base64 ciphertext+tag>`. The leading `mbk<N>:` is the format
 * version. Plain Kotlin on purpose: the real key comes from Android Keystore, but tests use a
 * software AES key.
 */
object TokenEnvelope {
    const val VERSION = 1
    private const val CIPHER = "AES/GCM/NoPadding"
    private const val TAG_BITS = 128
    private val AAD = "muse-bridge/pairing-token".toByteArray(Charsets.UTF_8)
    private val HEADER = Regex("^mbk(\\d{1,4}):")

    /** Thrown when an envelope cannot be opened; [message] is safe to show (never contains the token). */
    class OpenException(message: String) : Exception(message)

    /** Format version from the `mbk<N>:` prefix, or null when the value has no envelope header. */
    fun version(stored: String): Int? = HEADER.find(stored)?.groupValues?.get(1)?.toIntOrNull()

    fun seal(key: SecretKey, plaintext: String): String {
        require(plaintext.isNotEmpty()) { "nothing to seal" }
        val c = Cipher.getInstance(CIPHER)
        c.init(Cipher.ENCRYPT_MODE, key) // provider picks a random IV
        val iv = c.iv ?: throw IllegalStateException("cipher produced no IV")
        c.updateAAD(AAD)
        val ct = c.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val b64 = Base64.getEncoder()
        return "mbk$VERSION:${b64.encodeToString(iv)}:${b64.encodeToString(ct)}"
    }

    /** Opens an envelope. Throws [OpenException] on unknown version, bad format, tampering or wrong key. */
    fun open(key: SecretKey, stored: String): String {
        val v = version(stored) ?: throw OpenException("not an encrypted token")
        if (v != VERSION) throw OpenException("unsupported token format v$v (written by a newer app?)")
        val parts = stored.substring(stored.indexOf(':') + 1).split(':')
        if (parts.size != 2) throw OpenException("damaged token data")
        val d = Base64.getDecoder()
        val (iv, ct) = try {
            d.decode(parts[0]) to d.decode(parts[1])
        } catch (e: IllegalArgumentException) {
            throw OpenException("damaged token data")
        }
        if (iv.size !in 12..16 || ct.size <= TAG_BITS / 8) throw OpenException("damaged token data")
        return try {
            val c = Cipher.getInstance(CIPHER)
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            c.updateAAD(AAD)
            String(c.doFinal(ct), Charsets.UTF_8)
        } catch (e: Exception) {
            throw OpenException("cannot decrypt (key changed or data damaged)")
        }
    }
}

/** What the dashboard shows about the stored pairing token. */
enum class TokenState(val ok: Boolean, val label: String) {
    NOT_SET(false, "not set"),
    OK(true, "encrypted at rest (Android Keystore)"),
    NEEDS_REENTRY(false, "needs re-entry — the stored copy could not be decrypted"),
    KEYSTORE_UNAVAILABLE(false, "unavailable — Android Keystore is not usable, token not stored")
}

/**
 * Pure read/migration decision for the two preference slots: [sealed] (the envelope) and
 * [legacy] (plain text written by older app versions). `key == null` means Keystore failed.
 *
 * Rules: never return a token that is not backed by a verified envelope, never drop a legacy
 * plain token until a sealed copy has been verified to open, and never ask the caller to store
 * plain text.
 */
object TokenMigration {
    class Resolution(
        val token: String,
        val state: TokenState,
        /** New envelope the caller must persist (together with removing the legacy slot). */
        val write: String? = null,
        /** Caller should remove the plain legacy slot (only ever true when a verified envelope exists). */
        val removeLegacy: Boolean = false,
        /** Safe-to-log reason when [state] is not OK. */
        val reason: String? = null
    ) {
        val migrated: Boolean get() = write != null
    }

    fun resolve(sealed: String?, legacy: String?, key: SecretKey?): Resolution {
        val s = sealed?.takeIf { it.isNotEmpty() }
        val l = legacy?.takeIf { it.isNotEmpty() }
        if (s == null && l == null) return Resolution("", TokenState.NOT_SET)
        // Keystore unusable: report it, change nothing (a legacy value stays for a later retry).
        if (key == null) return Resolution("", TokenState.KEYSTORE_UNAVAILABLE, reason = "Android Keystore unavailable")
        var openFailure: String? = null
        if (s != null) {
            try {
                return Resolution(TokenEnvelope.open(key, s), TokenState.OK, removeLegacy = l != null)
            } catch (e: TokenEnvelope.OpenException) {
                if (l == null) return Resolution("", TokenState.NEEDS_REENTRY, reason = e.message)
                openFailure = e.message
            }
        }
        // Migrate (or recover from) the plain legacy token: seal, verify, then hand back.
        val legacyToken = l!!
        val env = try {
            TokenEnvelope.seal(key, legacyToken).takeIf { TokenEnvelope.open(key, it) == legacyToken }
        } catch (e: Exception) {
            null
        } ?: return Resolution("", TokenState.KEYSTORE_UNAVAILABLE, reason = "could not encrypt the stored token")
        return Resolution(legacyToken, TokenState.OK, write = env, removeLegacy = true,
            reason = openFailure?.let { "previous encrypted copy unreadable ($it); re-sealed the plain copy" })
    }

    /** Seals a token for saving and verifies it opens; null when encryption is not possible (never store plain). */
    fun sealForSave(token: String, key: SecretKey?): String? {
        if (key == null || token.isEmpty()) return null
        return try {
            TokenEnvelope.seal(key, token).takeIf { TokenEnvelope.open(key, it) == token }
        } catch (e: Exception) {
            null
        }
    }
}
