package io.github.atuynee.musebridge.ui

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Bundle
import android.widget.TextView
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.engine.JObj
import io.github.atuynee.musebridge.engine.Json
import io.github.atuynee.musebridge.engine.Msg
import io.github.atuynee.musebridge.engine.asObj
import io.github.atuynee.musebridge.engine.objList
import io.github.atuynee.musebridge.engine.str
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.storyboard.CaptureFlow

/**
 * Layout viewer: shows the compact accessibility tree exactly as the daemon would receive it.
 * Capture is user-initiated via a floating button over the target app. The tree lines themselves
 * are wire data (class names, texts, flags) and are not translated.
 */
class LayoutViewerActivity : Activity() {
    private lateinit var summary: TextView
    private lateinit var tree: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = Flat.screen(this, tr("title.layout"), tr("layout.subtitle"))
        val cap = Flat.panel(col, tr("layout.capture_panel"))
        cap.addView(Flat.button(this, tr("layout.capture_btn"), Flat.Kind.PRIMARY) {
            CaptureFlow.floating(this, tr("layout.float_title"), tr("layout.float_msg"), tr("layout.float_btn")) { svc, panel, done ->
                done()
                val r = svc.snapshotLocal()
                if (r == null) {
                    panel.setMessage(tr("layout.no_window"))
                    return@floating
                }
                BridgeHub.lastLayoutJson = Json.stringify(r.tree)
                panel.hide()
                CaptureFlow.dismiss()
                svc.startActivity(Intent(svc, LayoutViewerActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
        })
        cap.addView(Flat.caption(this, tr("layout.local_caption")))
        cap.addView(Flat.row(this,
            Flat.button(this, tr("layout.copy_json")) {
                val j = BridgeHub.lastLayoutJson ?: return@button
                getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("layout", j))
                Flat.toast(this, tr("layout.copied", j.length))
            },
            Flat.button(this, tr("layout.send")) { sendToDaemon() }
        ))
        val out = Flat.panel(col, tr("layout.snapshot"))
        summary = Flat.label(this, "", mono = true, bold = true)
        out.addView(summary)
        tree = Flat.label(this, "", mono = true, sizeSp = 11f)
        out.addView(tree)
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    private fun render() {
        val j = BridgeHub.lastLayoutJson
        if (j == null) {
            summary.text = tr("layout.none")
            tree.text = ""
            return
        }
        val o = Json.parseObject(j)
        summary.text = tr("layout.summary", o.str("package"), o["count"], o["w"], o["h"]) +
            if (o["truncated"] == true) tr("layout.truncated") else ""
        val lines = mutableListOf<String>()
        fun walk(n: JObj?, depth: Int) {
            if (n == null || lines.size > 400) return
            val b = (n["b"] as? List<*>)?.joinToString(",") { "%.2f".format((it as Number).toDouble()) } ?: ""
            val flags = buildString {
                if (n["k"] != null) append("C")
                if (n["e"] != null) append("E")
                if (n["s"] != null) append("S")
            }
            val parts = listOfNotNull(
                n.str("c"),
                n["t"]?.let { "\"$it\"" },
                n["d"]?.let { "desc=\"$it\"" },
                if (n["p"] != null) "[password]" else null,
                if (flags.isNotEmpty()) "<$flags>" else null,
                "@$b"
            )
            lines.add("  ".repeat(depth.coerceAtMost(12)) + parts.joinToString(" "))
            n.objList("ch").forEach { walk(it, depth + 1) }
        }
        walk(asObj(o["root"]), 0)
        tree.text = lines.joinToString("\n")
    }

    private fun sendToDaemon() {
        val j = BridgeHub.lastLayoutJson ?: return Flat.toast(this, tr("layout.capture_first"))
        val o = Json.parseObject(j)
        val pkg = o.str("package")
        val s = BridgeSettings(this)
        if (s.paused || !s.isPackageAllowed(pkg, packageName)) {
            Flat.toast(this, tr("layout.not_allowed", pkg))
            return
        }
        val ok = BridgeHub.send(Msg.State(BridgeHub.newId("manual"), pkg, o, false, true, "sent manually from Layout viewer"))
        Flat.toast(this, if (ok) tr("common.sent") else tr("common.not_connected"))
    }
}
