package io.github.atuynee.musebridge.chat

import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.engine.Msg
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.ui.Flat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Plain chat with the agent over the daemon channel. Messages are never faked as sent. */
class ChatActivity : Activity() {
    private lateinit var status: LinearLayout
    private lateinit var log: TextView
    private val fmt = SimpleDateFormat("HH:mm", Locale.US)
    private val listener: () -> Unit = { refresh() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = Flat.screen(this, tr("title.chat"), tr("chat.subtitle"))
        status = Flat.panel(col, tr("chat.conn_panel"))
        val conv = Flat.panel(col, tr("chat.conv_panel"))
        log = Flat.label(this, "", mono = true, sizeSp = 13f)
        conv.addView(log)
        val compose = Flat.panel(col, tr("chat.msg_panel"))
        val input = Flat.field(this, tr("chat.hint"), multiLine = true)
        compose.addView(input)
        compose.addView(Flat.button(this, tr("chat.send"), Flat.Kind.PRIMARY) {
            val text = input.text.toString().trim()
            if (text.isEmpty()) return@button
            if (BridgeHub.send(Msg.Chat(BridgeHub.newId("c"), text, "user"))) {
                BridgeHub.addChat(BridgeHub.ChatEntry("you", text, System.currentTimeMillis()))
                input.setText("")
            } else {
                Flat.toast(this, tr("chat.not_sent"))
            }
        })
    }

    override fun onResume() {
        super.onResume()
        BridgeHub.addListener(listener)
        refresh()
    }

    override fun onPause() {
        BridgeHub.removeListener(listener)
        super.onPause()
    }

    private fun refresh() {
        status.removeAllViews()
        val ok = BridgeHub.conn == BridgeHub.Conn.CONNECTED
        status.addView(Flat.status(this, ok, tr("dash.ch_daemon", "${BridgeHub.conn.uiLabel} ${BridgeHub.connDetail}")))
        if (!ok) status.addView(Flat.caption(this, tr("chat.start_hint")))
        val entries = BridgeHub.chat()
        // "you" is the stored sender id of the user's own messages; the agent's name is shown as sent.
        log.text = if (entries.isEmpty()) tr("chat.empty") else entries.joinToString("\n\n") {
            "[${fmt.format(Date(it.timeMs))}] ${if (it.from == "you") tr("chat.you") else it.from}:\n${it.text}"
        }
    }
}
