package io.github.atuynee.musebridge.session

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.engine.Json
import io.github.atuynee.musebridge.engine.MessageLogic
import io.github.atuynee.musebridge.engine.Msg
import io.github.atuynee.musebridge.engine.MsgContext
import io.github.atuynee.musebridge.engine.MsgDir
import io.github.atuynee.musebridge.engine.MsgStatus
import io.github.atuynee.musebridge.engine.MsgType
import io.github.atuynee.musebridge.engine.OptionLogic
import io.github.atuynee.musebridge.engine.ThreadMsg
import io.github.atuynee.musebridge.engine.ThreadStore

/**
 * Phone side of the session discussion channel (handle/compose ↔ daemon ↔ Muse process). The thread is
 * persisted in SharedPreferences so queued messages survive a process kill; queued outgoing
 * messages are (re)sent in order every time the bridge authenticates. Local work only: no Muse
 * tokens are used until the Muse process actually reads a message.
 */
object MessageCenter {
    private const val PREFS = "messages"
    private const val KEY = "thread"
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    @Volatile private var cached: ThreadStore? = null
    @Volatile private var app: Context? = null
    private val listeners = mutableListOf<() -> Unit>()

    fun addListener(l: () -> Unit) = synchronized(listeners) { if (l !in listeners) listeners.add(l) }
    fun removeListener(l: () -> Unit) = synchronized(listeners) { listeners.remove(l) }

    /** Idempotent: remembers the app context and registers the reconnect flush. */
    fun attach(ctx: Context) {
        if (app != null) return
        app = ctx.applicationContext
        BridgeHub.onConnected { app?.let { flush(it) } }
        main.post { tick() }
    }

    fun store(ctx: Context): ThreadStore = synchronized(lock) {
        cached ?: (ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
            ?.let { runCatching { MessageLogic.fromMap(Json.parseObject(it)) }.getOrNull() } ?: ThreadStore()).also { cached = it }
    }

    private fun mutate(ctx: Context, f: (ThreadStore) -> ThreadStore): ThreadStore {
        val next = synchronized(lock) {
            val n = f(store(ctx))
            cached = n
            // commit(): the queue must survive an immediate process kill (MIUI).
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, Json.stringify(MessageLogic.toMap(n))).commit()
            n
        }
        main.post { synchronized(listeners) { listeners.toList() }.forEach { runCatching { it() } } }
        return next
    }

    fun context(ctx: Context): MsgContext {
        val s = SessionController.state(ctx)
        return MsgContext(s.target, s.storyboardId, s.keyframeCount, s.phase.wire)
    }

    val connected: Boolean get() = BridgeHub.conn == BridgeHub.Conn.CONNECTED

    fun unread(ctx: Context) = MessageLogic.unread(store(ctx))
    fun queued(ctx: Context) = MessageLogic.pendingOutgoing(store(ctx)).size

    /** Daemon → phone msg_send: store, ack delivery to the daemon, surface in the dock (never full-screen). */
    fun incoming(ctx: Context, m: Msg.MsgSend) {
        attach(ctx)
        val now = System.currentTimeMillis()
        val tm = ThreadMsg(
            id = m.id, threadId = m.thread.ifEmpty { "t_${m.id}" }, dir = MsgDir.TO_USER, type = MsgType.fromWire(m.msgType),
            text = m.text, options = m.options.take(8), urgent = m.urgent, createdAt = now, status = MsgStatus.DELIVERED_TO_DAEMON,
            context = MsgContext.fromMap(m.context).let { if (it.storyboard.isEmpty()) context(ctx) else it },
            deadline = m.timeoutS?.let { now + it * 1000L }, screen = m.screen
        )
        mutate(ctx) { MessageLogic.receive(it, tm) }
        BridgeHub.send(Msg.Event("msg_delivered", mapOf("id" to m.id, "thread" to tm.threadId)))
        val runnable = tm.options.count { it.run != null }
        BridgeHub.log("message ${m.id} (${tm.type.wire}${if (m.urgent) ", urgent" else ""}${if (runnable > 0) ", $runnable executable option(s)" else ""}) badged on the handle")
        main.post { SessionController.onMessage(ctx) }
    }

    fun acked(ctx: Context, id: String, read: Boolean) { mutate(ctx) { MessageLogic.ack(it, id, read) } }

    /** Reply (free text or option index). Returns false when it can no longer be answered (timed out / answered). */
    fun reply(ctx: Context, toId: String, text: String, choice: Int?): Boolean = reply(ctx, toId, text, choice, null)

    /** Reply carrying the local execution [result] of an executable option (status/detail/executed). */
    fun reply(ctx: Context, toId: String, text: String, choice: Int?, result: Map<String, Any?>?): Boolean {
        var out: ThreadMsg? = null
        mutate(ctx) { s -> MessageLogic.reply(s, toId, text, choice, System.currentTimeMillis(), context(ctx), BridgeHub.newId("r"), result).also { out = it.second }.first }
        out?.let { sendOne(ctx, it) }
        if (out == null && result != null) BridgeHub.log("option result for $toId could not be recorded (question no longer open): ${result["status"]}")
        return out != null
    }

    /** Creation time of the newest message to the user (the handle comes back only for newer items). */
    fun newestIncomingAt(ctx: Context): Long =
        store(ctx).messages.filter { it.dir == MsgDir.TO_USER }.maxOfOrNull { it.createdAt } ?: 0L

    fun compose(ctx: Context, text: String): Boolean {
        var out: ThreadMsg? = null
        mutate(ctx) { s -> MessageLogic.compose(s, text, System.currentTimeMillis(), context(ctx), BridgeHub.newId("u")).also { out = it.second }.first }
        out?.let { sendOne(ctx, it) }
        return out != null
    }

    fun markSeen(ctx: Context) { if (unread(ctx) > 0) mutate(ctx) { MessageLogic.markSeen(it) } }

    /** Sends one message if connected; it stays QUEUED_LOCALLY until the daemon acks it. */
    private fun sendOne(ctx: Context, m: ThreadMsg) {
        val (kind, data) = MessageLogic.wire(store(ctx), m)
        BridgeHub.send(Msg.Event(kind, data))
    }

    /** Resends every unacknowledged outgoing message in creation order (daemon dedupes by id). */
    fun flush(ctx: Context) {
        val s = store(ctx)
        val pending = MessageLogic.pendingOutgoing(s)
        pending.forEach { m -> val (kind, data) = MessageLogic.wire(s, m); BridgeHub.send(Msg.Event(kind, data)) }
        if (pending.isNotEmpty()) BridgeHub.log("flushed ${pending.size} queued message(s) to the daemon")
    }

    /** Expires unanswered questions (no action is ever taken) and reports it to the daemon. */
    private fun tick() {
        val ctx = app ?: return
        // An option plan is running right now: its result reply must not be pre-empted by a timeout.
        if (OptionCenter.anyRunning()) { main.postDelayed({ tick() }, 3000); return }
        val (_, gone) = MessageLogic.expire(store(ctx), System.currentTimeMillis())
        if (gone.isNotEmpty()) {
            mutate(ctx) { MessageLogic.expire(it, System.currentTimeMillis()).first }
            gone.forEach {
                BridgeHub.send(Msg.Event("msg_timeout", mapOf("id" to it.id, "thread" to it.threadId, "action" to "none")))
                BridgeHub.log("message ${it.id} timed out: no action taken, session stays at its safe point")
            }
            // Executable options among them: short "Timed out" feedback on the handle (no action).
            OptionCenter.timedOut(gone.mapNotNull { OptionLogic.fromMessage(it) }, System.currentTimeMillis())
            SessionController.onMessage(ctx)
        }
        main.postDelayed({ tick() }, 3000)
    }
}
