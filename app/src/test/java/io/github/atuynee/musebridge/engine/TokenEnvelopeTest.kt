package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/** Pairing-token envelope and migration rules, with a software AES key standing in for Keystore. */
class TokenEnvelopeTest {
    private fun key(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val k = key()

    private fun expectOpenFails(key: SecretKey, stored: String) {
        try {
            TokenEnvelope.open(key, stored)
            fail("expected OpenException for $stored")
        } catch (e: TokenEnvelope.OpenException) {
            assertFalse("message must not leak the token", e.message!!.contains("change-me"))
        }
    }

    // --- envelope ------------------------------------------------------------------------------

    @Test
    fun roundTripAndFreshIvEachTime() {
        val a = TokenEnvelope.seal(k, "change-me")
        val b = TokenEnvelope.seal(k, "change-me")
        assertTrue(a.startsWith("mbk1:"))
        assertFalse(a.contains("change-me"))
        assertNotEquals(a, b)
        assertEquals("change-me", TokenEnvelope.open(k, a))
        assertEquals("change-me", TokenEnvelope.open(k, b))
        assertEquals("tökén ✓", TokenEnvelope.open(k, TokenEnvelope.seal(k, "tökén ✓")))
    }

    @Test
    fun wrongKeyFails() {
        expectOpenFails(key(), TokenEnvelope.seal(k, "change-me"))
    }

    @Test
    fun tamperedCiphertextOrIvFails() {
        val env = TokenEnvelope.seal(k, "change-me")
        val (_, iv, ct) = env.split(':')
        val d = Base64.getDecoder()
        val e = Base64.getEncoder()
        val ctBytes = d.decode(ct).also { it[0] = (it[0].toInt() xor 1).toByte() }
        expectOpenFails(k, "mbk1:$iv:${e.encodeToString(ctBytes)}")
        val ivBytes = d.decode(iv).also { it[3] = (it[3].toInt() xor 0x40).toByte() }
        expectOpenFails(k, "mbk1:${e.encodeToString(ivBytes)}:$ct")
        expectOpenFails(k, "mbk1:$iv:${ct.dropLast(4)}")
        expectOpenFails(k, "mbk1:$iv")
        expectOpenFails(k, "mbk1:$iv:$ct:extra")
        expectOpenFails(k, "mbk1:!!!:$ct")
        expectOpenFails(k, "mbk1::")
    }

    @Test
    fun versionPrefixParsing() {
        assertEquals(1, TokenEnvelope.version("mbk1:abc:def"))
        assertEquals(2, TokenEnvelope.version("mbk2:abc:def"))
        assertEquals(12, TokenEnvelope.version("mbk12:x"))
        assertNull(TokenEnvelope.version("change-me"))
        assertNull(TokenEnvelope.version("mbk:abc"))
        assertNull(TokenEnvelope.version("mbkx:abc"))
        assertNull(TokenEnvelope.version("MBK1:abc"))
        assertNull(TokenEnvelope.version(""))
        // A newer format is refused, never misread as v1.
        val (_, iv, ct) = TokenEnvelope.seal(k, "change-me").split(':')
        expectOpenFails(k, "mbk2:$iv:$ct")
        expectOpenFails(k, "change-me")
    }

    // --- migration decisions -------------------------------------------------------------------

    @Test
    fun nothingStoredIsNotSet() {
        val r = TokenMigration.resolve(null, null, k)
        assertEquals(TokenState.NOT_SET, r.state)
        assertEquals("", r.token)
        assertEquals(TokenState.NOT_SET, TokenMigration.resolve("", "", null).state)
    }

    @Test
    fun legacyPlainIsMigratedWithVerifiedEnvelope() {
        val r = TokenMigration.resolve(null, "change-me", k)
        assertEquals(TokenState.OK, r.state)
        assertEquals("change-me", r.token)
        assertTrue(r.migrated)
        assertTrue(r.removeLegacy)
        assertEquals("change-me", TokenEnvelope.open(k, r.write!!))
        // Next read after persisting: plain decrypt, no further writes.
        val again = TokenMigration.resolve(r.write, null, k)
        assertEquals("change-me", again.token)
        assertFalse(again.migrated)
        assertFalse(again.removeLegacy)
    }

    @Test
    fun keystoreUnavailableNeverDropsLegacyOrStoresPlain() {
        val r = TokenMigration.resolve(null, "change-me", null)
        assertEquals(TokenState.KEYSTORE_UNAVAILABLE, r.state)
        assertEquals("", r.token)
        assertNull(r.write)
        assertFalse(r.removeLegacy)
        val s = TokenMigration.resolve(TokenEnvelope.seal(k, "change-me"), null, null)
        assertEquals(TokenState.KEYSTORE_UNAVAILABLE, s.state)
        assertEquals("", s.token)
        assertNull(TokenMigration.sealForSave("change-me", null))
    }

    @Test
    fun undecryptableEnvelopeNeedsReentry() {
        val r = TokenMigration.resolve(TokenEnvelope.seal(key(), "change-me"), null, k)
        assertEquals(TokenState.NEEDS_REENTRY, r.state)
        assertEquals("", r.token)
        assertNull(r.write)
        assertFalse(r.removeLegacy)
        assertEquals(TokenState.NEEDS_REENTRY, TokenMigration.resolve("mbk9:a:b", null, k).state)
    }

    @Test
    fun brokenEnvelopeWithLegacyRecoversFromLegacy() {
        val r = TokenMigration.resolve(TokenEnvelope.seal(key(), "old"), "change-me", k)
        assertEquals(TokenState.OK, r.state)
        assertEquals("change-me", r.token)
        assertEquals("change-me", TokenEnvelope.open(k, r.write!!))
        assertTrue(r.removeLegacy)
    }

    @Test
    fun goodEnvelopeWinsAndStaleLegacyIsDropped() {
        val r = TokenMigration.resolve(TokenEnvelope.seal(k, "change-me"), "stale", k)
        assertEquals("change-me", r.token)
        assertNull(r.write)
        assertTrue(r.removeLegacy)
    }

    @Test
    fun sealForSaveProducesOpenableEnvelope() {
        assertEquals("change-me", TokenEnvelope.open(k, TokenMigration.sealForSave("change-me", k)!!))
        assertNull(TokenMigration.sealForSave("", k))
    }
}
