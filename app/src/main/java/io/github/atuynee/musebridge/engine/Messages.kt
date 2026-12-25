package io.github.atuynee.musebridge.engine

/**
 * Two-way discussion channel inside the continuous session: overlay dock ↔ bridge daemon ↔ the
 * Muse process. Pure model + thread logic (no Android), persisted by session/MessageCenter.
 *
 * Rules enforced here:
 *  - A message from Muse that times out (or is ignored) never causes an action: it becomes
 *    TIMED_OUT, cannot be answered afterwards, and the session stays at its safe point.
 *  - Status only moves forward. READ_BY_MUSE is set only by an explicit read ack from Muse,
 *    DELIVERED_TO_DAEMON only by a daemon ack; "sent on the socket" is not "delivered".
 *  - Nothing from the screen is attached: the context is session metadata only.
 */
enum class MsgType(val wire: String) {
    INFO("info"), QUESTION("question"), DATA_REQUEST("data_request"), QUICK_CHOICE("quick_choice"), AFFIRMATION("affirmation");

    /** Types that wait for the user (and therefore can time out). */
    val needsReply: Boolean get() = this != INFO

    companion object {
        fun fromWire(s: String?): MsgType = when (s?.lowercase()) {
            "question" -> QUESTION
            "data", "data_request" -> DATA_REQUEST
            "choice", "quick_choice" -> QUICK_CHOICE
            "affirm", "affirmation" -> AFFIRMATION
            else -> INFO
        }
    }
}

enum class MsgDir(val wire: String) {
    TO_USER("muse_to_user"), TO_MUSE("user_to_muse");
    companion object { fun fromWire(s: String?) = entries.firstOrNull { it.wire == s } ?: TO_USER }
}

enum class MsgStatus(val wire: String, val rank: Int) {
    QUEUED_LOCALLY("queued_locally", 0),
    DELIVERED_TO_DAEMON("delivered_to_daemon", 1),
    READ_BY_MUSE("read_by_muse", 2),
    REPLIED("replied", 3),
    FAILED("failed", 3),
    TIMED_OUT("timed_out", 3);

    val terminal: Boolean get() = rank >= 3
    companion object { fun fromWire(s: String?) = entries.firstOrNull { it.wire == s } ?: QUEUED_LOCALLY }
}

/**
 * A quick-choice option. [plan] is the label of a plan Muse prepared in advance (older protocol,
 * label only). [run] is the executable plan itself (extension, backwards compatible): tapping the
 * option runs it locally at once, with no new inference. [risk] decides whether a hold is needed.
 */
data class MsgOption(val label: String, val plan: String? = null, val run: ActionPlan? = null, val risk: String? = null) {
    fun toMap(): Map<String, Any?> = linkedMapOf<String, Any?>("label" to label, "plan" to plan).also { m ->
        if (run != null) m["action_plan"] = run.toJson()
        if (risk != null) m["risk"] = risk
    }

    companion object {
        /**
         * Accepts "label", {"label","plan":"name"}, {"label","plan":{...plan...}} or
         * {"label","action_plan":{...}}. [strict] (wire input) rejects an invalid plan with an
         * exception; non-strict (local storage) drops just the plan so old data never breaks.
         */
        fun fromAny(a: Any?, strict: Boolean = false, nowMs: Long = 0): MsgOption? = when (a) {
            is String -> a.takeIf { it.isNotBlank() }?.let { MsgOption(it) }
            is Map<*, *> -> asObj(a)?.let { o ->
                val label = o.str("label").takeIf { it.isNotBlank() } ?: return@let null
                val planObj = o.obj("action_plan") ?: o.obj("plan")
                val run = planObj?.let { p ->
                    if (strict) ActionPlan.fromJson(p, nowMs) else runCatching { ActionPlan.fromJson(p, nowMs) }.getOrNull()
                }
                MsgOption(label, o["plan"] as? String, run, o.strOrNull("risk")?.let { OptionLogic.normRisk(it) })
            }
            else -> null
        }
    }
}

/** Session metadata only: never screen contents, never field values. */
data class MsgContext(val target: String = "", val storyboard: String = "", val step: Int = 0, val phase: String = "") {
    fun toMap(): Map<String, Any?> = linkedMapOf("target" to target, "storyboard" to storyboard, "step" to step, "phase" to phase)
    companion object {
        fun fromMap(o: JObj?): MsgContext = if (o == null) MsgContext() else
            MsgContext(o.str("target"), o.str("storyboard"), o.int("step", 0), o.str("phase"))
    }
}

data class ThreadMsg(
    val id: String,
    val threadId: String,
    val dir: MsgDir,
    val type: MsgType,
    val text: String,
    val options: List<MsgOption> = emptyList(),
    val urgent: Boolean = false,
    val createdAt: Long,
    val status: MsgStatus,
    val replyToId: String? = null,
    val context: MsgContext = MsgContext(),
    /** Absolute deadline for an answer (incoming only); null = no timeout. */
    val deadline: Long? = null,
    /** Incoming: the user has seen it in the panel (drives the unread badge). */
    val seen: Boolean = false,
    /** Outgoing reply: chosen option index (quick choice / affirmation). */
    val choice: Int? = null,
    /** Incoming: screen condition for executable options. */
    val screen: ScreenCondition = ScreenCondition(),
    /** Outgoing reply: what happened locally ({status, detail, executed}); null for plain answers. */
    val result: Map<String, Any?>? = null
) {
    val waiting: Boolean get() = dir == MsgDir.TO_USER && type.needsReply && !status.terminal

    fun toMap(): Map<String, Any?> = linkedMapOf(
        "id" to id, "thread" to threadId, "dir" to dir.wire, "type" to type.wire, "text" to text,
        "options" to options.map { it.toMap() }, "urgent" to urgent, "created_at" to createdAt, "status" to status.wire,
        "reply_to" to replyToId, "context" to context.toMap(), "deadline" to deadline, "seen" to seen, "choice" to choice,
        "screen" to screen.toMap(), "result" to result
    )

    companion object {
        fun fromMap(o: JObj): ThreadMsg = ThreadMsg(
            id = o.str("id"), threadId = o.str("thread"), dir = MsgDir.fromWire(o.strOrNull("dir")),
            type = MsgType.fromWire(o.strOrNull("type")), text = o.str("text"),
            options = o.list("options").mapNotNull { MsgOption.fromAny(it) }, urgent = o.bool("urgent", false),
            createdAt = o.long("created_at", 0), status = MsgStatus.fromWire(o.strOrNull("status")),
            replyToId = o.strOrNull("reply_to"), context = MsgContext.fromMap(o.obj("context")),
            deadline = (o["deadline"] as? Number)?.toLong(), seen = o.bool("seen", false), choice = o.intOrNull("choice"),
            screen = ScreenCondition.fromMap(o.obj("screen")), result = o.obj("result")
        )
    }
}

data class ThreadStore(val messages: List<ThreadMsg> = emptyList())

object MessageLogic {
    const val MAX_MESSAGES = 300
    const val MAX_TEXT = 4000

    private fun ThreadStore.put(m: ThreadMsg): ThreadStore {
        val list = messages.filterNot { it.id == m.id } + m
        return ThreadStore(if (list.size > MAX_MESSAGES) trimmed(list) else list)
    }

    /** Drops the oldest *finished* messages first; queued/waiting ones are never dropped. */
    private fun trimmed(list: List<ThreadMsg>): List<ThreadMsg> {
        var over = list.size - MAX_MESSAGES
        return list.filter { m ->
            val droppable = over > 0 && (m.status.terminal || m.status == MsgStatus.READ_BY_MUSE || (m.dir == MsgDir.TO_USER && m.seen && !m.waiting))
            if (droppable) over--
            !droppable
        }
    }

    private fun ThreadStore.update(id: String, f: (ThreadMsg) -> ThreadMsg): ThreadStore =
        ThreadStore(messages.map { if (it.id == id) f(it) else it })

    fun find(s: ThreadStore, id: String): ThreadMsg? = s.messages.firstOrNull { it.id == id }

    /**
     * Incoming msg_send. A true resend (same id, same thread and text, e.g. after a reconnect)
     * is ignored. A *different* message reusing the id of a finished one — the old daemon CLI
     * counter repeated ids across processes — is kept under a suffixed local id instead of
     * being silently deduplicated away; the daemon now sends UUIDs, so this is only a guard.
     */
    fun receive(s: ThreadStore, m: ThreadMsg): ThreadStore {
        val old = find(s, m.id)
        val incoming = m.copy(dir = MsgDir.TO_USER, status = MsgStatus.DELIVERED_TO_DAEMON, seen = false, text = m.text.take(MAX_TEXT))
        val resent = s.messages.any { (it.id == m.id || it.id.startsWith("${m.id}~")) && it.threadId == m.threadId && it.text == incoming.text }
        return when {
            resent -> s
            old == null -> s.put(incoming)
            old.status.terminal -> s.put(incoming.copy(id = "${m.id}~${m.createdAt}"))
            else -> s
        }
    }

    /**
     * User answers [toId] with free text or option [choice]. Returns the outgoing reply (queued
     * locally) or null when the question is unknown, already answered, timed out, or the choice is
     * invalid: an expired question can never be answered into an action.
     */
    fun reply(s: ThreadStore, toId: String, text: String, choice: Int?, now: Long, ctx: MsgContext, newId: String,
              result: Map<String, Any?>? = null): Pair<ThreadStore, ThreadMsg?> {
        val q = find(s, toId) ?: return s to null
        if (q.dir != MsgDir.TO_USER || q.status.terminal) return s to null
        if (q.deadline != null && now >= q.deadline) return expire(s, now).first to null
        if (choice != null && choice !in q.options.indices) return s to null
        val body = if (choice != null) q.options[choice].label else text.trim().take(MAX_TEXT)
        if (body.isEmpty()) return s to null
        val r = ThreadMsg(newId, q.threadId, MsgDir.TO_MUSE, q.type, body, createdAt = now, status = MsgStatus.QUEUED_LOCALLY,
            replyToId = q.id, context = ctx, choice = choice, result = result)
        return s.update(q.id) { it.copy(status = MsgStatus.REPLIED, seen = true) }.put(r) to r
    }

    /** User starts a message/instruction from the dock at any time. */
    fun compose(s: ThreadStore, text: String, now: Long, ctx: MsgContext, newId: String, thread: String? = null): Pair<ThreadStore, ThreadMsg?> {
        val body = text.trim().take(MAX_TEXT)
        if (body.isEmpty()) return s to null
        val m = ThreadMsg(newId, thread ?: "t_$newId", MsgDir.TO_MUSE, MsgType.INFO, body, createdAt = now,
            status = MsgStatus.QUEUED_LOCALLY, context = ctx)
        return s.put(m) to m
    }

    /** Daemon/Muse ack for an outgoing message. Never downgrades; READ only on an explicit read ack. */
    fun ack(s: ThreadStore, id: String, read: Boolean): ThreadStore {
        val m = find(s, id) ?: return s
        if (m.dir != MsgDir.TO_MUSE || m.status.terminal) return s
        val to = if (read) MsgStatus.READ_BY_MUSE else MsgStatus.DELIVERED_TO_DAEMON
        return if (to.rank > m.status.rank) s.update(id) { it.copy(status = to) } else s
    }

    fun fail(s: ThreadStore, id: String): ThreadStore =
        s.update(id) { if (it.status.terminal) it else it.copy(status = MsgStatus.FAILED) }

    /** Expires unanswered incoming questions. Returns the expired messages (reported to the daemon, no action taken). */
    fun expire(s: ThreadStore, now: Long): Pair<ThreadStore, List<ThreadMsg>> {
        val gone = s.messages.filter { it.waiting && it.deadline != null && now >= it.deadline }
        if (gone.isEmpty()) return s to emptyList()
        val ids = gone.map { it.id }.toSet()
        return ThreadStore(s.messages.map { if (it.id in ids) it.copy(status = MsgStatus.TIMED_OUT) else it }) to gone
    }

    fun markSeen(s: ThreadStore): ThreadStore = ThreadStore(s.messages.map { if (it.dir == MsgDir.TO_USER && !it.seen) it.copy(seen = true) else it })

    fun unread(s: ThreadStore): Int = s.messages.count { it.dir == MsgDir.TO_USER && !it.seen }

    /** Outgoing messages not yet acknowledged by the daemon, oldest first (flush order). */
    fun pendingOutgoing(s: ThreadStore): List<ThreadMsg> =
        s.messages.filter { it.dir == MsgDir.TO_MUSE && it.status == MsgStatus.QUEUED_LOCALLY }.sortedBy { it.createdAt }

    /** Incoming questions still waiting for the user, urgent first then oldest. */
    fun waiting(s: ThreadStore): List<ThreadMsg> =
        s.messages.filter { it.waiting }.sortedWith(compareBy<ThreadMsg>({ !it.urgent }, { it.createdAt }))

    fun history(s: ThreadStore, storyboard: String? = null): List<ThreadMsg> =
        s.messages.filter { storyboard == null || it.context.storyboard == storyboard || it.context.storyboard.isEmpty() }

    /** Event payload phone → daemon for an outgoing message (msg_reply or msg_user). */
    fun wire(s: ThreadStore, m: ThreadMsg): Pair<String, Map<String, Any?>> {
        val base = linkedMapOf<String, Any?>("thread" to m.threadId, "text" to m.text, "timestamp" to m.createdAt, "context" to m.context.toMap())
        return if (m.replyToId != null) {
            val q = find(s, m.replyToId)
            base["id"] = m.replyToId
            base["reply_id"] = m.id
            base["type"] = m.type.wire
            if (m.choice != null) {
                base["choice"] = m.choice
                base["choice_label"] = m.text
                val opt = q?.options?.getOrNull(m.choice)
                base["plan"] = opt?.plan ?: opt?.run?.id
            }
            // Local execution outcome of an executable option (executed / failed / screen_changed …).
            if (m.result != null) base["result"] = m.result
            "msg_reply" to base
        } else {
            base["id"] = m.id
            "msg_user" to base
        }
    }

    fun toMap(s: ThreadStore): Map<String, Any?> = mapOf("v" to 1, "messages" to s.messages.map { it.toMap() })
    fun fromMap(o: JObj): ThreadStore = ThreadStore(o.objList("messages").map { ThreadMsg.fromMap(it) }.filter { it.id.isNotEmpty() })
}
