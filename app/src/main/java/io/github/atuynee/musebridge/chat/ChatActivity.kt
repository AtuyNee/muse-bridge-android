package io.github.atuynee.musebridge.chat

import android.app.Activity
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.TextView
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.engine.Msg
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
        val col = Flat.screen(this, "Chat with agent", "through the bridge daemon")
        status = Flat.panel(col, "Connection")
        val conv = Flat.panel(col, "Conversation")
        log = Flat.label(this, "", mono = true, sizeSp = 13f)
        conv.addView(log)
        val compose = Flat.panel(col, "Message")
        val input = Flat.field(this, "Type a message for the agent", multiLine = true)
        compose.addView(input)
        compose.addView(Flat.button(this, "Send", Flat.Kind.PRIMARY) {
            val text = input.text.toString().trim()
            if (text.isEmpty()) return@button
            if (BridgeHub.send(Msg.Chat(BridgeHub.newId("c"), text, "user"))) {
                BridgeHub.addChat(BridgeHub.ChatEntry("you", text, System.currentTimeMillis()))
                input.setText("")
            } else {
                Flat.toast(this, "Not sent: the bridge is not connected.")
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
        status.addView(Flat.status(this, ok, "Daemon: ${BridgeHub.conn.label} ${BridgeHub.connDetail}"))
        if (!ok) status.addView(Flat.caption(this, "Start the bridge on the dashboard to chat."))
        val entries = BridgeHub.chat()
        log.text = if (entries.isEmpty()) "(no messages yet)" else entries.joinToString("\n\n") {
            "[${fmt.format(Date(it.timeMs))}] ${it.from}:\n${it.text}"
        }
    }
}
