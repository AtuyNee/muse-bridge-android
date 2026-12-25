package io.github.atuynee.musebridge.session

import android.app.Activity
import android.os.Bundle
import android.widget.EditText
import android.widget.LinearLayout
import io.github.atuynee.musebridge.a11y.HandleController
import io.github.atuynee.musebridge.engine.MessageLogic
import io.github.atuynee.musebridge.engine.MsgDir
import io.github.atuynee.musebridge.engine.ThreadMsg
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.ui.Flat
import io.github.atuynee.musebridge.ui.Trail

/**
 * Message screen opened from the edge handle. Typing happens here, in a normal activity, never
 * in an overlay: the keyboard, Back and focus behave like in any app. Closing returns to the app
 * that was in front (own task, excluded from recents) and the handle comes back collapsed.
 */
class ComposeActivity : Activity() {
    private lateinit var body: LinearLayout
    private var draft: EditText? = null
    private var replyTo: String? = null
    private var history = false
    private val listener: () -> Unit = { runOnUiThread { if (!isFinishing) render() } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        replyTo = intent.getStringExtra(EXTRA_REPLY_TO)
        val col = Flat.screen(this, tr("compose.title"), tr("compose.subtitle"))
        body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(body)
        MessageCenter.attach(this)
    }

    override fun onResume() {
        super.onResume()
        MessageCenter.addListener(listener)
        render()
        MessageCenter.markSeen(this)
    }

    override fun onPause() {
        MessageCenter.removeListener(listener)
        super.onPause()
    }

    override fun finish() {
        super.finish()
        HandleController.ensureSoon("message screen closed")
    }

    private fun render() {
        val keep = draft?.text?.toString().orEmpty()
        body.removeAllViews()
        body.addView(Flat.row(this,
            Flat.button(this, tr("compose.close")) { finish() },
            Flat.button(this, tr(if (history) "msg.btn_queue" else "msg.btn_history")) { history = !history; render() }
        ))
        val st = MessageCenter.store(this)
        val queued = MessageLogic.pendingOutgoing(st).size
        body.addView(Flat.status(this, if (MessageCenter.connected) true else null,
            if (MessageCenter.connected) tr("msg.conn_on", queued) else tr("msg.conn_off", queued)))

        val waiting = MessageLogic.waiting(st)
        val q = waiting.firstOrNull { it.id == replyTo } ?: waiting.firstOrNull()
        replyTo = q?.id
        if (q != null) questionCard(q, waiting.size) // Flat.panel attaches itself to body

        body.addView(Trail.section(this, tr(if (history) "compose.history" else "compose.recent")))
        val lines = if (history) MessageLogic.history(st, null).takeLast(20)
            else (st.messages.filter { it.dir == MsgDir.TO_USER }.takeLast(4) + MessageLogic.pendingOutgoing(st)).distinctBy { it.id }.takeLast(8)
        if (lines.isEmpty()) body.addView(Flat.caption(this, tr("msg.empty")))
        lines.forEach { m -> body.addView(line(m)) }

        body.addView(Trail.section(this, tr(if (q != null) "compose.reply" else "compose.new")))
        val field = Flat.field(this, tr(if (q != null) "msg.hint_reply" else "msg.hint_new"), keep, multiLine = true)
        draft = field
        body.addView(field)
        body.addView(Flat.button(this, tr("msg.send"), Flat.Kind.PRIMARY) {
            val t = field.text.toString()
            if (t.isBlank()) return@button
            val ok = if (q != null) MessageCenter.reply(this, q.id, t, null) else MessageCenter.compose(this, t)
            if (ok) { field.setText(""); draft = null; Flat.toast(this, tr("compose.sent")) } else Flat.toast(this, tr("msg.expired"))
            render()
        })
        body.addView(Trail.notice(this, tr("compose.tokens"), Flat.LINE2))
    }

    private fun questionCard(q: ThreadMsg, total: Int) {
        val card = Flat.panel(body, (if (q.urgent) tr("msg.urgent") + " " else "") + tr("compose.question"))
        card.addView(Flat.label(this, q.text, sizeSp = 16f, color = Flat.BONE))
        q.options.forEachIndexed { i, o ->
            if (o.run != null) {
                // Executable choices run only from the handle, over the app they act on (screen re-check first).
                card.addView(Flat.caption(this, tr("compose.runs_from_handle", o.label)))
            } else {
                card.addView(Flat.button(this, o.label, if (i == 0) Flat.Kind.PRIMARY else Flat.Kind.NORMAL) {
                    if (!MessageCenter.reply(this, q.id, "", i)) Flat.toast(this, tr("msg.expired"))
                    render()
                })
            }
        }
        if (total > 1) card.addView(Flat.caption(this, tr("msg.more_waiting", total - 1)))
    }

    private fun line(m: ThreadMsg) = Flat.label(this,
        (if (m.dir == MsgDir.TO_USER) "Muse" else tr("msg.you")) + " · " + tr("msg.type_${m.type.wire}") + " · " +
            tr("msg.st_${m.status.wire}") + "\n" + m.text.take(400),
        sizeSp = 14f, color = if (m.dir == MsgDir.TO_USER) Flat.TEXT else Flat.MUTE).apply {
        layoutParams = Flat.blockParams(this@ComposeActivity, 8)
    }

    companion object {
        const val EXTRA_REPLY_TO = "reply_to"
    }
}
