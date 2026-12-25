package io.github.atuynee.musebridge.engine

import io.github.atuynee.musebridge.engine.DeviceLabel.Verdict
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The device label is not secret; a pairing token typed into it must never be saved (fake values only). */
class DeviceLabelTest {
    @Test fun realLabelsStayValid() {
        for (l in listOf("phone", "Redmi Note 12 work", "RedmiNote12ProPlus5G", "SM-G991B_GalaxyS21_Ultra5G",
            "Pixel7a-work-phone", "HP kerja Redmi", "iPhone15ProMaxWork", "")) {
            assertEquals(l, Verdict.OK, DeviceLabel.check(l, listOf("", "")))
            assertFalse(l, DeviceLabel.looksLikeSecret(l))
        }
    }

    @Test fun theTokenItselfOrAPartOfItIsRefused() {
        val token = "fake-pair-token-0000"
        assertEquals(Verdict.LOOKS_LIKE_TOKEN, DeviceLabel.check(token, listOf("", token)))
        assertEquals(Verdict.LOOKS_LIKE_TOKEN, DeviceLabel.check("  $token ", listOf(token, "")))
        assertEquals(Verdict.LOOKS_LIKE_TOKEN, DeviceLabel.check("Redmi $token", listOf(token)))
        // A cut-off paste (label field length limit) is still caught.
        assertEquals(Verdict.LOOKS_LIKE_TOKEN, DeviceLabel.check("fake-pair-tok", listOf(token)))
        // Short or empty tokens do not make ordinary names fail.
        assertEquals(Verdict.OK, DeviceLabel.check("phone", listOf("phone-x", "abc")))
        assertEquals(Verdict.OK, DeviceLabel.check("abc", listOf("abc")))
    }

    @Test fun tokenShapedStringsAreRefusedEvenWhenTheTokenFieldIsEmpty() {
        for (s in listOf("3f9a1c0be47d2a58", "aZ3kQ9mX2pL7vR4tB8nW", "q3J-x8vLmTzP0aKdYw4n_R")) {
            assertTrue(s, DeviceLabel.looksLikeSecret(s))
            assertEquals(s, Verdict.LOOKS_LIKE_TOKEN, DeviceLabel.check(s, listOf("", "")))
        }
    }

    @Test fun normalizeKeepsLabelsReadableAndBounded() {
        assertEquals("Redmi Note 12", DeviceLabel.normalize("  Redmi\n  Note\t12  "))
        assertEquals(DeviceLabel.DEFAULT, DeviceLabel.normalize("   "))
        assertEquals("ab", DeviceLabel.normalize("a\u0000b"))
        assertEquals(DeviceLabel.MAX, DeviceLabel.normalize("x".repeat(80)).length)
        assertEquals("phone", DeviceLabel.normalize("phone"))
    }

    @Test fun pairingFormStringsExistInBothLanguages() {
        val keys = listOf("set.field_host", "set.field_port", "set.field_label", "set.field_token", "set.label_cd", "set.token_cd",
            "set.label_caption", "set.token_caption", "set.label_looks_secret", "dash.hint_label", "dash.hint_token")
        for (lang in Lang.entries) assertEquals("$lang", emptyList<String>(), keys.filterNot { I18n.has(lang, it) })
        // The visible labels say which field is secret.
        assertTrue(I18n.t(Lang.EN, "set.field_token").contains("secret", ignoreCase = true))
        assertTrue(I18n.t(Lang.ID, "set.field_token").contains("rahasia", ignoreCase = true))
        assertTrue(I18n.t(Lang.EN, "set.field_label").contains("not secret", ignoreCase = true))
        assertTrue(I18n.t(Lang.ID, "set.field_label").contains("bukan rahasia", ignoreCase = true))
    }
}
