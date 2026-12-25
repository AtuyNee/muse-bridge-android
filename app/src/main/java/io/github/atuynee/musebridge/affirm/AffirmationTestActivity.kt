package io.github.atuynee.musebridge.affirm

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.TextView
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.engine.Action
import io.github.atuynee.musebridge.engine.ActionPlan
import io.github.atuynee.musebridge.engine.AffirmOption
import io.github.atuynee.musebridge.engine.Msg
import io.github.atuynee.musebridge.ui.Flat

/** Local test of the affirmation overlay with synthetic options (no daemon needed). */
class AffirmationTestActivity : Activity() {
    private lateinit var result: TextView
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = Flat.screen(this, "Affirmation test", "one tap → precomputed plan runs at once")
        val how = Flat.panel(col, "What this does")
        how.addView(Flat.label(this,
            "Shows the same overlay the agent can send. Each option carries an action plan that runs locally " +
                "the moment you tap it. Ignoring it, or letting the countdown expire, does nothing.\n\n" +
                "Option actions only run on allowlisted apps and never while paused. Tip: use the delayed " +
                "button, switch to an allowlisted app with a scrollable list, then answer."))
        how.addView(Flat.status(this, AffirmationOverlay.canShow(this),
            if (AffirmationOverlay.canShow(this)) "Overlay available" else "Enable the accessibility service or overlay permission first"))

        val go = Flat.panel(col, "Try it")
        go.addView(Flat.button(this, "Show test affirmation now", Flat.Kind.PRIMARY) { show() })
        go.addView(Flat.button(this, "Show in 5 s (switch apps first)") {
            Flat.toast(this, "Switch to another app; the question appears in 5 s.")
            main.postDelayed({ show() }, 5000)
        })
        result = Flat.label(this, "Result: (none yet)", mono = true)
        go.addView(result)
    }

    private fun show() {
        val now = System.currentTimeMillis()
        val a = Msg.Affirm(
            id = BridgeHub.newId("t"),
            question = "Test: scroll the list down?",
            options = listOf(
                AffirmOption("Scroll down", ActionPlan("t-scroll", listOf(Action.Swipe(0.5, 0.75, 0.5, 0.35, 300)), 30_000, now)),
                AffirmOption("Go back", ActionPlan("t-back", listOf(Action.Back), 30_000, now)),
                AffirmOption("Nothing", null)
            ),
            timeoutMs = 15_000
        )
        val shown = AffirmationOverlay.show(this, a) { choice, label, status, detail ->
            val text = "Result: $status${label?.let { " · option ${choice?.plus(1)} \"$it\"" } ?: ""}${if (detail.isNotEmpty()) " · $detail" else ""}"
            BridgeHub.log("affirmation test → $text")
            if (!isDestroyed) result.text = text
            Flat.toast(applicationContext, text)
        }
        if (!shown) Flat.toast(this, "No overlay available: enable the accessibility service or overlay permission.")
    }
}
