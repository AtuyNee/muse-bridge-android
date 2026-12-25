package io.github.atuynee.musebridge.bridge

import io.github.atuynee.musebridge.engine.Msg
import io.github.atuynee.musebridge.engine.Protocol
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Persistent TCP connection to the agent-machine daemon.
 *
 * - The phone is the client; the daemon listens.
 * - Handshake: daemon sends `challenge{nonce}`, phone answers `hello{proof=HMAC(token, nonce)}`,
 *   daemon replies `hello_ok` or `auth_error`. The token never crosses the wire.
 * - Reconnects with exponential backoff (1 s → 60 s, with jitter). A rejected token stops
 *   retrying until the user fixes the settings (no hammering with a wrong token).
 * - Reads on a dedicated thread; writes go through a single-thread executor so callers on the
 *   main thread never touch the network.
 */
class DaemonClient(
    private val host: String,
    private val port: Int,
    private val token: String,
    private val deviceLabel: String,
    private val appVersion: String,
    private val capabilities: List<String>,
    private val onMessage: (Msg) -> Unit,
    private val onConnected: () -> Unit
) {
    @Volatile private var running = false
    @Volatile private var socket: Socket? = null
    @Volatile private var writer: BufferedWriter? = null
    private var thread: Thread? = null
    private val writeExec: ExecutorService = Executors.newSingleThreadExecutor()
    private val wake = Object()

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "muse-bridge-daemon").apply { isDaemon = true; start() }
    }

    fun stop() {
        running = false
        synchronized(wake) { wake.notifyAll() }
        closeSocket()
        writeExec.shutdownNow()
        BridgeHub.setConn(BridgeHub.Conn.STOPPED)
    }

    /** Queue a message. Returns false when there is no authenticated connection. */
    fun send(msg: Msg): Boolean {
        val w = writer ?: return false
        if (writeExec.isShutdown) return false
        val line = Protocol.encode(msg)
        writeExec.execute {
            try {
                synchronized(w) {
                    w.write(line)
                    w.write("\n")
                    w.flush()
                }
            } catch (e: Exception) {
                BridgeHub.log("send failed: ${e.javaClass.simpleName}")
                closeSocket()
            }
        }
        return true
    }

    private fun loop() {
        var backoffMs = 1000L
        while (running) {
            var authenticated = false
            try {
                BridgeHub.setConn(BridgeHub.Conn.CONNECTING, "$host:$port")
                val s = Socket()
                socket = s
                s.tcpNoDelay = true
                s.keepAlive = true
                s.connect(InetSocketAddress(host, port), 8000)
                // Daemon pings every ~15 s; 60 s of silence means the link is dead.
                s.soTimeout = 60_000
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                val w = BufferedWriter(OutputStreamWriter(s.getOutputStream(), Charsets.UTF_8))

                BridgeHub.setConn(BridgeHub.Conn.AUTHENTICATING)
                val challenge = Protocol.decode(readLineLimited(reader) ?: throw IllegalStateException("closed before challenge"))
                if (challenge !is Msg.Challenge) throw IllegalStateException("expected challenge, got ${challenge.type}")
                val hello = Msg.Hello(deviceLabel, appVersion, Protocol.proof(token, challenge.nonce), Protocol.VERSION, capabilities)
                w.write(Protocol.encode(hello)); w.write("\n"); w.flush()
                when (val reply = Protocol.decode(readLineLimited(reader) ?: throw IllegalStateException("closed during auth"))) {
                    is Msg.HelloOk -> {
                        authenticated = true
                        writer = w
                        backoffMs = 1000L
                        BridgeHub.setConn(BridgeHub.Conn.CONNECTED, "$host:$port")
                        onConnected()
                    }
                    is Msg.AuthError -> {
                        BridgeHub.setConn(BridgeHub.Conn.AUTH_FAILED, reply.reason)
                        running = false
                        break
                    }
                    else -> throw IllegalStateException("unexpected ${reply.type} during auth")
                }

                while (running) {
                    val line = readLineLimited(reader) ?: break
                    if (line.isBlank()) continue
                    val msg = try {
                        Protocol.decode(line, System.currentTimeMillis())
                    } catch (e: IllegalArgumentException) {
                        send(Msg.Error("bad_message", e.message ?: "invalid"))
                        continue
                    }
                    try {
                        onMessage(msg)
                    } catch (e: Exception) {
                        BridgeHub.log("handler error: ${e.javaClass.simpleName}: ${e.message}")
                        send(Msg.Error("handler_error", e.message ?: e.javaClass.simpleName))
                    }
                }
            } catch (e: Exception) {
                if (running) BridgeHub.log("connection: ${e.javaClass.simpleName}: ${e.message ?: ""}")
            } finally {
                writer = null
                closeSocket()
            }
            if (!running) break
            if (authenticated) backoffMs = 1000L
            val wait = backoffMs + Random.nextLong(0, backoffMs / 4 + 1)
            BridgeHub.setConn(BridgeHub.Conn.BACKOFF, "retry in ${wait / 1000}s")
            synchronized(wake) {
                try { wake.wait(wait) } catch (_: InterruptedException) { }
            }
            backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
        }
        if (BridgeHub.conn != BridgeHub.Conn.AUTH_FAILED) BridgeHub.setConn(BridgeHub.Conn.STOPPED)
    }

    /** readLine with a hard length cap so a broken peer cannot exhaust memory. */
    private fun readLineLimited(r: BufferedReader): String? {
        val sb = StringBuilder()
        while (true) {
            val c = r.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString()
            if (c != '\r'.code) sb.append(c.toChar())
            if (sb.length > Protocol.MAX_LINE_CHARS) throw IllegalStateException("line too long")
        }
    }

    private fun closeSocket() {
        try { socket?.close() } catch (_: Exception) { }
        socket = null
    }

    @Suppress("unused")
    fun awaitStop(ms: Long) { writeExec.awaitTermination(ms, TimeUnit.MILLISECONDS) }
}
