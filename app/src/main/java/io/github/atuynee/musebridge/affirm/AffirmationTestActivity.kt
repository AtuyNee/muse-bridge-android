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
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.ui.Flat

/** Local test of the affirmation overlay with synthetic options (no daemon needed). */
class AffirmationTestActivity : Activity() {
    private lateinit var result: TextView
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = Flat.screen(this, tr("title.affirm"), tr("aff.subtitle"))
        val how = Flat.panel(col, tr("aff.what_panel"))
        how.addView(Flat.label(this, tr("aff.what")))
        how.addView(Flat.status(this, AffirmationOverlay.canShow(this),
            if (AffirmationOverlay.canShow(this)) tr("aff.available") else tr("aff.unavailable")))

        val go = Flat.panel(col, tr("aff.try_panel"))
        go.addView(Flat.button(this, tr("aff.show_now"), Flat.Kind.PRIMARY) { show() })
        go.addView(Flat.button(this, tr("aff.show_delayed")) {
            Flat.toast(this, tr("aff.switch_toast"))
            main.postDelayed({ show() }, 5000)
        })
        result = Flat.label(this, tr("aff.result_none"), mono = true)
        go.addView(result)
    }

    private fun show() {
        val now = System.currentTimeMillis()
        val a = Msg.Affirm(
            id = BridgeHub.newId("t"),
            question = tr("aff.q"),
            options = listOf(
                AffirmOption(tr("aff.opt_scroll"), ActionPlan("t-scroll", listOf(Action.Swipe(0.5, 0.75, 0.5, 0.35, 300)), 30_000, now)),
                AffirmOption(tr("aff.opt_back"), ActionPlan("t-back", listOf(Action.Back), 30_000, now)),
                AffirmOption(tr("aff.opt_nothing"), null)
            ),
            timeoutMs = 15_000
        )
        val shown = AffirmationOverlay.show(this, a) { choice, label, status, detail ->
            // status (executed / timeout / dismissed…) and detail are protocol values, shown as-is.
            val outcome = status + (label?.let { tr("aff.result_option", choice?.plus(1), it) } ?: "") + if (detail.isNotEmpty()) " · $detail" else ""
            val text = tr("aff.result", outcome)
            BridgeHub.log("affirmation test → $text")
            if (!isDestroyed) result.text = text
            Flat.toast(applicationContext, text)
        }
        if (!shown) Flat.toast(this, tr("aff.no_overlay"))
    }
}
