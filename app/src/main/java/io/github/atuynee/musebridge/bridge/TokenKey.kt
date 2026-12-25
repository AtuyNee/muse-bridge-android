package io.github.atuynee.musebridge.bridge

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * The only Android-specific part of token encryption: an AES-256-GCM key that lives in
 * AndroidKeyStore (non-exportable, no user authentication so the bridge service can reconnect in
 * the background). Envelope format and migration rules are in engine/TokenEnvelope.kt.
 */
object TokenKey {
    private const val STORE = "AndroidKeyStore"
    private const val ALIAS = "io.github.atuynee.musebridge.pairing_token.v1"

    /** Returns the key (creating it on first use), or null when Keystore is unusable. Never throws. */
    fun getOrCreate(): SecretKey? = try {
        val ks = KeyStore.getInstance(STORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey) ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE).run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
            generateKey()
        }
    } catch (e: Exception) {
        null // reported once by BridgeSettings as TokenState.KEYSTORE_UNAVAILABLE (logging here could loop with UI refresh)
    }
}
