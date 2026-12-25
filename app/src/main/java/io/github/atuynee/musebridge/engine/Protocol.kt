package io.github.atuynee.musebridge.engine

import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Newline-delimited JSON protocol between the phone (client) and the agent-machine daemon
 * (server). Every line is one JSON object with a "type" field. See docs/PROTOCOL.md.
 */
object Protocol {
    const val VERSION = 1
    const val MAX_LINE_CHARS = 4 * 1024 * 1024

    /** HMAC-SHA256(token, nonce) as lowercase hex — the token itself never crosses the wire. */
    fun proof(token: String, nonce: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(nonce.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }

    fun newNonce(): String {
        val b = ByteArray(16)
        SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    fun encode(msg: Msg): String = Json.stringify(msg.toJson())

    /** Parses one line. Throws IllegalArgumentException with a readable message on bad input. */
    fun decode(line: String, nowMs: Long = 0): Msg {
        require(line.length <= MAX_LINE_CHARS) { "line too long" }
        val o = Json.parseObject(line)
        return when (val t = o.str("type")) {
            // daemon → phone
            "challenge" -> Msg.Challenge(o.str("nonce").also { require(it.isNotEmpty()) { "empty nonce" } }, o.str("server"), o.int("protocol", VERSION))
            "hello_ok" -> Msg.HelloOk(o.str("session"))
            "auth_error" -> Msg.AuthError(o.str("reason", "rejected"))
            "ping" -> Msg.Ping(o.str("id"))
            "request_state" -> Msg.RequestState(o.str("id"))
            "action" -> Msg.ActionCmd(ActionPlan.fromJson(o.obj("plan") ?: throw IllegalArgumentException("action needs plan"), nowMs))
            "affirm" -> Msg.Affirm(
                id = o.str("id").also { require(it.isNotEmpty()) { "affirm needs id" } },
                question = o.str("question"),
                options = o.objList("options").map { opt ->
                    AffirmOption(opt.str("label").ifEmpty { "?" }, opt.obj("plan")?.let { ActionPlan.fromJson(it, nowMs) },
                        OptionLogic.normRisk(opt.strOrNull("risk")))
                }.also { require(it.isNotEmpty()) { "affirm needs options" } },
                timeoutMs = o.long("timeout_ms", 15_000).coerceIn(1000, 300_000),
                screen = ScreenCondition.fromMap(o.obj("screen"))
            )
            "graph_patch" -> Msg.GraphPatch(
                o.str("id"), o.str("storyboard"),
                o.objList("ops").map { PatchOp.fromJson(it) }, o.str("note", "agent correction")
            )
            "pause" -> Msg.Pause(o.str("reason"))
            "resume" -> Msg.Resume
            "stop" -> Msg.Stop(o.str("reason"))
            "install_package" -> Msg.InstallPackage(
                id = o.str("id"),
                url = o.strOrNull("url")?.takeIf { it.isNotBlank() },
                dataB64 = o.strOrNull("data_b64")?.takeIf { it.isNotBlank() },
                sha256 = o.strOrNull("sha256")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() },
                note = o.str("note")
            ).also { require(it.url != null || it.dataB64 != null) { "install_package needs url or data_b64" } }
            "list_modes" -> Msg.ListModes(o.str("id"))
            "run_mode" -> Msg.RunMode(o.str("id"), o.str("storyboard").also { require(it.isNotEmpty()) { "run_mode needs storyboard" } },
                o.int("max_steps", 200).coerceIn(1, 2000))
            "stop_mode" -> Msg.StopMode(o.str("id"))
            "session_cmd" -> Msg.SessionCmd(o.str("id"), o.str("command").also { require(it in Msg.SessionCmd.COMMANDS) { "unknown session command" } },
                o.strOrNull("target"), o.strOrNull("storyboard"))
            "screenshot" -> Msg.Screenshot(o.str("id").also { require(it.isNotEmpty()) { "screenshot needs id" } },
                DaemonScreenshot.clampWidth(o.int("max_width", DaemonScreenshot.DEFAULT_WIDTH)))
            "msg_send" -> Msg.MsgSend(
                id = o.str("id").also { require(it.isNotEmpty()) { "msg_send needs id" } },
                thread = o.str("thread"), msgType = o.str("msg_type", o.str("kind", "info")), text = o.str("text"),
                // strict: an executable option with an invalid plan rejects the whole message (never half-parsed).
                options = o.list("options").mapNotNull { MsgOption.fromAny(it, strict = true, nowMs = nowMs) }, urgent = o.bool("urgent", false),
                timeoutS = o.intOrNull("timeout_s")?.coerceIn(5, 86_400), context = o.obj("context"),
                screen = ScreenCondition.fromMap(o.obj("screen"))
            )
            "msg_ack" -> Msg.MsgAck(o.str("id").also { require(it.isNotEmpty()) { "msg_ack needs id" } }, o.bool("read", false))
            "timeline_ack" -> Msg.TimelineAck(o.str("batch").also { require(it.isNotEmpty()) { "timeline_ack needs batch" } }, o.str("status", "stored"))
            // phone → daemon
            "hello" -> Msg.Hello(o.str("device"), o.str("app_version"), o.str("proof"), o.int("protocol", VERSION), o.strList("capabilities"))
            "state" -> Msg.State(o.str("id"), o.str("package"), o.obj("tree"), o.bool("paused", false), o.bool("allowed", true), o.strOrNull("note"))
            "event" -> Msg.Event(o.str("kind"), o.obj("data") ?: emptyMap())
            "action_result" -> Msg.ActionResult(o.str("plan"), o.str("status"), o.str("detail"), o.int("executed", 0))
            "affirm_result" -> Msg.AffirmResult(o.str("id"), o.intOrNull("choice"), o.strOrNull("label"), o.str("status"), o.str("detail"))
            "graph_patch_result" -> Msg.GraphPatchResult(o.str("id"), o.str("status"), o.int("version", 0), o.str("detail"))
            "pong" -> Msg.Pong(o.str("id"))
            "status" -> Msg.Status(o.bool("paused", false), o.bool("accessibility", false), o.bool("overlay", false), o.int("allowlist", 0), o.bool("screenshots", false),
                o.bool("daemon_screenshots", false), o.int("a11y_generation", 0), o.bool("a11y_restarting", false),
                o.obj("a11y_diag"), o.strOrNull("recording"), o.strOrNull("recording_reason"))
            "error" -> Msg.Error(o.str("code"), o.str("detail"))
            "install_result" -> Msg.InstallResult(o.str("id"), o.str("status"), o.strOrNull("package"), o.strOrNull("version"),
                o.objList("storyboards"), o.strList("report"), o.str("detail"))
            "modes" -> Msg.Modes(o.str("id"), o.objList("modes"))
            "run_result" -> Msg.RunResult(o.str("id"), o.str("storyboard"), o.str("status"), o.int("steps", 0), o.str("detail"))
            "screenshot_result" -> Msg.ScreenshotResult(o.str("id"), o.str("status"), o.str("detail"), o.str("package"),
                o.strOrNull("format"), o.int("width", 0), o.int("height", 0), o.strOrNull("data_b64"))
            // both directions
            "chat" -> Msg.Chat(o.str("id"), o.str("text"), o.str("from", "agent"), o.obj("context"))
            else -> throw IllegalArgumentException("unknown message type '$t'")
        }
    }
}

/** [risk]: navigation (default) | normal | risky | account | payment — the last three need a 600 ms hold. */
data class AffirmOption(val label: String, val plan: ActionPlan?, val risk: String = "navigation") {
    fun toJson(): Map<String, Any?> = linkedMapOf("label" to label, "plan" to plan?.toJson(), "risk" to risk)
}

sealed class Msg {
    abstract val type: String
    protected abstract fun body(): Map<String, Any?>
    fun toJson(): Map<String, Any?> = linkedMapOf<String, Any?>("type" to type) + body()

    // ---- daemon → phone ----
    data class Challenge(val nonce: String, val server: String = "muse-bridge-daemon", val protocol: Int = Protocol.VERSION) : Msg() {
        override val type = "challenge"
        override fun body() = mapOf("nonce" to nonce, "server" to server, "protocol" to protocol)
    }
    data class HelloOk(val session: String) : Msg() {
        override val type = "hello_ok"
        override fun body() = mapOf("session" to session)
    }
    data class AuthError(val reason: String) : Msg() {
        override val type = "auth_error"
        override fun body() = mapOf("reason" to reason)
    }
    data class Ping(val id: String) : Msg() {
        override val type = "ping"
        override fun body() = mapOf("id" to id)
    }
    data class RequestState(val id: String) : Msg() {
        override val type = "request_state"
        override fun body() = mapOf("id" to id)
    }
    data class ActionCmd(val plan: ActionPlan) : Msg() {
        override val type = "action"
        override fun body() = mapOf("plan" to plan.toJson())
    }
    /** Older one-shot question; shown as a ready option on the edge handle. [screen] is optional (backwards compatible). */
    data class Affirm(val id: String, val question: String, val options: List<AffirmOption>, val timeoutMs: Long = 15_000,
                      val screen: ScreenCondition = ScreenCondition()) : Msg() {
        override val type = "affirm"
        override fun body() = mapOf("id" to id, "question" to question, "options" to options.map { it.toJson() }, "timeout_ms" to timeoutMs,
            "screen" to screen.toMap())
    }
    data class GraphPatch(val id: String, val storyboard: String, val ops: List<PatchOp>, val note: String) : Msg() {
        override val type = "graph_patch"
        override fun body() = mapOf("id" to id, "storyboard" to storyboard, "ops" to ops.map { it.toJson() }, "note" to note)
    }
    data class Pause(val reason: String) : Msg() {
        override val type = "pause"
        override fun body() = mapOf("reason" to reason)
    }
    data object Resume : Msg() {
        override val type = "resume"
        override fun body() = emptyMap<String, Any?>()
    }
    data class Stop(val reason: String) : Msg() {
        override val type = "stop"
        override fun body() = mapOf("reason" to reason)
    }

    /** Ask the phone to install a package (URL or inline base64 zip). The user must approve. */
    data class InstallPackage(val id: String, val url: String?, val dataB64: String?, val sha256: String?, val note: String = "") : Msg() {
        override val type = "install_package"
        override fun body() = mapOf("id" to id, "url" to url, "data_b64" to dataB64, "sha256" to sha256, "note" to note)
    }
    data class ListModes(val id: String) : Msg() {
        override val type = "list_modes"
        override fun body() = mapOf("id" to id)
    }
    /** Run an installed mode (storyboard) with the auto runner, after user approval. */
    data class RunMode(val id: String, val storyboard: String, val maxSteps: Int = 200) : Msg() {
        override val type = "run_mode"
        override fun body() = mapOf("id" to id, "storyboard" to storyboard, "max_steps" to maxSteps)
    }
    /** Session control from the daemon (session_start/stop/capture/mark/teach/shadow/run/pause). */
    data class SessionCmd(val id: String, val command: String, val target: String? = null, val storyboard: String? = null) : Msg() {
        override val type = "session_cmd"
        override fun body() = mapOf("id" to id, "command" to command, "target" to target, "storyboard" to storyboard)
        companion object {
            val COMMANDS = setOf("start", "stop", "capture", "mark", "teach", "shadow", "run", "pause", "resume", "status")
        }
    }
    data class StopMode(val id: String) : Msg() {
        override val type = "stop_mode"
        override fun body() = mapOf("id" to id)
    }
    /** One downscaled screenshot on demand; refused unless every gate in [DaemonScreenshot] holds. */
    data class Screenshot(val id: String, val maxWidth: Int = DaemonScreenshot.DEFAULT_WIDTH) : Msg() {
        override val type = "screenshot"
        override fun body() = mapOf("id" to id, "max_width" to maxWidth)
    }

    /** Discussion message from Muse for the session dock (see engine/Messages.kt). */
    /**
     * Discussion message / ready option set from Muse. Options may carry an executable plan
     * (`action_plan`); [screen] is the condition re-checked before such a plan runs.
     */
    data class MsgSend(val id: String, val thread: String, val msgType: String, val text: String, val options: List<MsgOption> = emptyList(),
                       val urgent: Boolean = false, val timeoutS: Int? = null, val context: JObj? = null,
                       val screen: ScreenCondition = ScreenCondition()) : Msg() {
        override val type = "msg_send"
        override fun body() = mapOf("id" to id, "thread" to thread, "msg_type" to msgType, "text" to text,
            "options" to options.map { it.toMap() }, "urgent" to urgent, "timeout_s" to timeoutS, "context" to context,
            "screen" to screen.toMap())
    }
    /** Daemon stored a timeline batch (it dedupes by batch id); only then does the phone mark it sent. */
    data class TimelineAck(val batchId: String, val status: String = "stored") : Msg() {
        override val type = "timeline_ack"
        override fun body() = mapOf("batch" to batchId, "status" to status)
    }
    /** Daemon ack of a phone message: delivered to the daemon queue, or [read] = explicitly read by the Muse process. */
    data class MsgAck(val id: String, val read: Boolean = false) : Msg() {
        override val type = "msg_ack"
        override fun body() = mapOf("id" to id, "read" to read)
    }

    // ---- phone → daemon ----
    data class Hello(val device: String, val appVersion: String, val proof: String, val protocol: Int = Protocol.VERSION, val capabilities: List<String> = emptyList()) : Msg() {
        override val type = "hello"
        override fun body() = mapOf("device" to device, "app_version" to appVersion, "proof" to proof, "protocol" to protocol, "capabilities" to capabilities)
    }
    data class State(val id: String, val pkg: String, val tree: JObj?, val paused: Boolean, val allowed: Boolean, val note: String? = null) : Msg() {
        override val type = "state"
        override fun body() = mapOf("id" to id, "package" to pkg, "paused" to paused, "allowed" to allowed, "note" to note, "tree" to tree)
    }
    data class Event(val kind: String, val data: JObj = emptyMap()) : Msg() {
        override val type = "event"
        override fun body() = mapOf("kind" to kind, "data" to data)
    }
    data class ActionResult(val plan: String, val status: String, val detail: String, val executed: Int) : Msg() {
        override val type = "action_result"
        override fun body() = mapOf("plan" to plan, "status" to status, "detail" to detail, "executed" to executed)
    }
    data class AffirmResult(val id: String, val choice: Int?, val label: String?, val status: String, val detail: String) : Msg() {
        override val type = "affirm_result"
        override fun body() = mapOf("id" to id, "choice" to choice, "label" to label, "status" to status, "detail" to detail)
    }
    data class GraphPatchResult(val id: String, val status: String, val version: Int, val detail: String) : Msg() {
        override val type = "graph_patch_result"
        override fun body() = mapOf("id" to id, "status" to status, "version" to version, "detail" to detail)
    }
    data class Pong(val id: String) : Msg() {
        override val type = "pong"
        override fun body() = mapOf("id" to id)
    }
    /** [screenshots]: the device can capture (storyboard vision); [daemonScreenshots]: the user allows the daemon `screenshot` command. */
    /**
     * Optional (0.2.4+, omitted when null so older daemons see the same shape): [recording] =
     * off/recording/paused, [recordingReason] = why it is paused (`user`, `accessibility_restarting`, …),
     * [a11yDiag] = compact churn diagnosis (see engine/A11yDiag.kt; no screen data, no other packages).
     */
    data class Status(val paused: Boolean, val accessibility: Boolean, val overlay: Boolean, val allowlist: Int, val screenshots: Boolean,
                      val daemonScreenshots: Boolean = false, val a11yGeneration: Int = 0, val a11yRestarting: Boolean = false,
                      val a11yDiag: JObj? = null, val recording: String? = null, val recordingReason: String? = null) : Msg() {
        override val type = "status"
        override fun body(): Map<String, Any?> = linkedMapOf<String, Any?>("paused" to paused, "accessibility" to accessibility, "overlay" to overlay,
            "allowlist" to allowlist, "screenshots" to screenshots, "daemon_screenshots" to daemonScreenshots,
            "a11y_generation" to a11yGeneration, "a11y_restarting" to a11yRestarting).also { m ->
            recording?.let { m["recording"] = it }
            recordingReason?.let { m["recording_reason"] = it }
            a11yDiag?.let { m["a11y_diag"] = it }
        }
    }
    data class Error(val code: String, val detail: String) : Msg() {
        override val type = "error"
        override fun body() = mapOf("code" to code, "detail" to detail)
    }

    data class InstallResult(
        val id: String, val status: String, val pkg: String?, val version: String?,
        val storyboards: List<JObj>, val report: List<String>, val detail: String
    ) : Msg() {
        override val type = "install_result"
        override fun body() = mapOf("id" to id, "status" to status, "package" to pkg, "version" to version,
            "storyboards" to storyboards, "report" to report, "detail" to detail)
    }
    data class Modes(val id: String, val modes: List<JObj>) : Msg() {
        override val type = "modes"
        override fun body() = mapOf("id" to id, "modes" to modes)
    }
    data class RunResult(val id: String, val storyboard: String, val status: String, val steps: Int, val detail: String) : Msg() {
        override val type = "run_result"
        override fun body() = mapOf("id" to id, "storyboard" to storyboard, "status" to status, "steps" to steps, "detail" to detail)
    }
    /**
     * Answer to [Screenshot]. [status] is `ok` (with [format] `jpeg` and base64 [dataB64]),
     * `refused` ([detail] says which gate) or `failed`; [dataB64] is null unless `ok`.
     */
    data class ScreenshotResult(
        val id: String, val status: String, val detail: String, val pkg: String = "",
        val format: String? = null, val width: Int = 0, val height: Int = 0, val dataB64: String? = null
    ) : Msg() {
        override val type = "screenshot_result"
        override fun body() = mapOf("id" to id, "status" to status, "detail" to detail, "package" to pkg,
            "format" to format, "width" to width, "height" to height, "data_b64" to dataB64)
    }

    // ---- both directions ----
    data class Chat(val id: String, val text: String, val from: String, val context: JObj? = null) : Msg() {
        override val type = "chat"
        override fun body() = mapOf("id" to id, "text" to text, "from" to from, "context" to context)
    }
}
