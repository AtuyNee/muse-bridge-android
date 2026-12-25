package io.github.atuynee.musebridge.bridge

import android.os.Handler
import android.os.Looper
import io.github.atuynee.musebridge.engine.Msg
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/** Process-wide bridge state shared by the service and the screens (no coroutines needed). */
object BridgeHub {
    enum class Conn(val label: String) {
        STOPPED("stopped"),
        CONNECTING("connecting…"),
        AUTHENTICATING("authenticating…"),
        CONNECTED("connected"),
        BACKOFF("reconnecting (backoff)"),
        AUTH_FAILED("auth failed — check token");

        /** [label] stays English for the log; screens and the notification use this. */
        val uiLabel: String get() = io.github.atuynee.musebridge.engine.tr("conn.$name")
    }

    data class ChatEntry(val from: String, val text: String, val timeMs: Long, val context: String? = null)

    @Volatile var conn: Conn = Conn.STOPPED
        private set
    @Volatile var connDetail: String = ""
        private set
    @Volatile var client: DaemonClient? = null

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val logLines = ArrayDeque<String>()
    private val chatEntries = mutableListOf<ChatEntry>()
    private val timeFmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    /** Last layout snapshot captured locally (for the Layout viewer). */
    @Volatile var lastLayoutJson: String? = null

    /** Called (on the client thread) right after authentication succeeds: e.g. flush queued messages. */
    private val connectedHooks = CopyOnWriteArrayList<() -> Unit>()
    fun onConnected(h: () -> Unit) { if (h !in connectedHooks) connectedHooks.add(h) }

    fun setConn(c: Conn, detail: String = "") {
        conn = c
        connDetail = detail
        log("bridge: ${c.label}${if (detail.isNotEmpty()) " ($detail)" else ""}")
        if (c == Conn.CONNECTED) connectedHooks.forEach { runCatching { it() } }
    }

    fun log(text: String) {
        synchronized(logLines) {
            logLines.addLast("${timeFmt.format(Date())} $text")
            while (logLines.size > 300) logLines.removeFirst()
        }
        changed()
    }

    fun recentLog(n: Int): List<String> = synchronized(logLines) { logLines.toList().takeLast(n) }

    fun addChat(e: ChatEntry) {
        synchronized(chatEntries) {
            chatEntries.add(e)
            while (chatEntries.size > 200) chatEntries.removeAt(0)
        }
        changed()
    }

    fun chat(): List<ChatEntry> = synchronized(chatEntries) { chatEntries.toList() }

    /** Sends through the live connection. Returns false (and sends nothing) when not connected. */
    fun send(msg: Msg): Boolean {
        val c = client ?: return false
        if (conn != Conn.CONNECTED) return false
        return c.send(msg)
    }

    /** Session state event (phone → daemon), pushed on every session change. */
    fun sendSession(state: Map<String, Any?>): Boolean = send(Msg.Event("session", state))

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    fun changed() {
        main.post { listeners.forEach { runCatching { it() } } }
    }

    fun newId(prefix: String): String = prefix + "_" + java.util.UUID.randomUUID().toString().replace("-", "")
}
