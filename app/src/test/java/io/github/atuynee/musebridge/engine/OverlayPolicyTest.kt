package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Escape rule, enforced on the sources: overlay windows are never focusable and never contain
 * text input, so Back, gestures and the keyboard always belong to the app underneath. Message
 * typing lives in ComposeActivity (a normal activity) instead.
 */
class OverlayPolicyTest {
    private fun src(rel: String): File {
        val base = "src/main/java/io/github/atuynee/musebridge/$rel"
        // Gradle runs unit tests from the module directory; IDEs sometimes from the project root.
        return listOf(File(base), File("app/$base")).firstOrNull { it.isFile }
            ?: throw AssertionError("source not found: $base (cwd=${File(".").absolutePath})")
    }

    private val overlaySources = listOf(
        "a11y/Overlays.kt",
        "a11y/EdgeHandle.kt",
        "affirm/AffirmationOverlay.kt"
    )

    private val forbidden = listOf(
        "setFocusable(true)",
        "FLAG_NOT_FOCUSABLE.inv()",
        "EditText(",
        "Flat.field(",
        "FLAG_ALT_FOCUSABLE_IM"
    )

    @Test fun overlaysNeverFocusableNorTakeTextInput() {
        for (f in overlaySources) {
            val text = src(f).readText()
            for (bad in forbidden) assertFalse("$f contains forbidden '$bad'", bad in text)
        }
    }

    @Test fun overlayHostForcesNotFocusableOnAddAndUpdate() {
        val text = src("a11y/Overlays.kt").readText()
        assertTrue(text.contains("fun enforceNotFocusable"))
        assertTrue("add() must enforce", Regex("""addView\(v, enforceNotFocusable\(lp\)\)""").containsMatchIn(text))
        assertTrue("update() must enforce", Regex("""updateViewLayout\(v, enforceNotFocusable\(lp\)\)""").containsMatchIn(text))
    }

    @Test fun fallbackOverlayAlsoEnforcesNotFocusable() {
        val text = src("affirm/AffirmationOverlay.kt").readText()
        assertTrue(text.contains("OverlayHost.enforceNotFocusable("))
    }

    @Test fun edgeHandleWindowsGoThroughOverlayHost() {
        val text = src("a11y/EdgeHandle.kt").readText()
        // No direct WindowManager.addView: every handle/rail window passes the enforcing host.
        assertFalse(Regex("""\bwm\.addView\(|getSystemService\(WindowManager""").containsMatchIn(text))
        assertTrue(text.contains("svc.overlays.add("))
    }

    @Test fun sessionNoLongerOwnsAnOverlayTextBox() {
        val text = src("session/SessionController.kt").readText()
        assertFalse(text.contains("EditText"))
        assertFalse(text.contains("setFocusable"))
        assertTrue(src("session/ComposeActivity.kt").readText().contains("class ComposeActivity : Activity()"))
    }
}
