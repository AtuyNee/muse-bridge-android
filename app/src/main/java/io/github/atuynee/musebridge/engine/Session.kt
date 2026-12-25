package io.github.atuynee.musebridge.engine

/** Phase of the continuous work session (dock overlay). */
enum class SessionPhase(val wire: String) {
    IDLE("idle"), CAPTURING("capturing"), MARKING("marking"), TEACHING("teaching"),
    SHADOWING("shadowing"), RUNNING("running"), PAUSED("paused");

    companion object {
        fun fromWire(w: String?): SessionPhase = entries.firstOrNull { it.wire == w } ?: IDLE
    }
}

/** What the dock / dashboard suggests doing next. */
enum class NextAction(val wire: String) {
    ENABLE_A11Y("enable_a11y"), START_SESSION("start_session"), ALLOW_TARGET("allow_target"),
    RESUME("resume"), CAPTURE("capture"), MARK("mark"), SHADOW("shadow"), RUN("run"), WAIT("wait")
}

/** Live environment snapshot used for gating and suggestions (not persisted). */
data class SessionEnv(
    val a11y: Boolean,
    val paused: Boolean,
    val killSwitch: Boolean,
    val foregroundAllowed: Boolean,
    val screenshots: Boolean = true
)

/** Persistent session context. Pure data: survives process death via [SessionLogic.toMap]. */
data class SessionState(
    val active: Boolean = false,
    val target: String = "",
    val storyboardId: String = "",
    val storyboardName: String = "",
    val lastStepId: String = "",
    val keyframeCount: Int = 0,
    /** Steps captured in this session that still have the placeholder (whole-frame) region. */
    val unmarked: Int = 0,
    val phase: SessionPhase = SessionPhase.IDLE,
    val lastAction: String = "",
    val startedAtMs: Long = 0L
)

object SessionLogic {
    fun start(target: String, storyboardId: String, storyboardName: String, steps: Int, lastStepId: String, now: Long) =
        SessionState(
            active = true, target = target, storyboardId = storyboardId, storyboardName = storyboardName,
            lastStepId = lastStepId, keyframeCount = steps, phase = SessionPhase.IDLE,
            lastAction = "session_start", startedAtMs = now
        )

    fun stop(s: SessionState) = s.copy(active = false, phase = SessionPhase.IDLE, lastAction = "session_stop")

    /** A keyframe was appended to the active storyboard. */
    fun captured(s: SessionState, stepId: String, newCount: Int) = s.copy(
        lastStepId = stepId, keyframeCount = maxOf(newCount, s.keyframeCount + 1),
        unmarked = s.unmarked + 1, phase = SessionPhase.IDLE, lastAction = "capture"
    )

    fun marked(s: SessionState, stepId: String, newCount: Int) = s.copy(
        lastStepId = stepId, keyframeCount = newCount, unmarked = maxOf(0, s.unmarked - 1),
        phase = SessionPhase.IDLE, lastAction = "mark"
    )

    fun taught(s: SessionState, added: Int, newCount: Int) = s.copy(
        keyframeCount = newCount, phase = SessionPhase.IDLE, lastAction = "teach:$added"
    )

    fun phase(s: SessionState, p: SessionPhase, action: String = p.wire) = s.copy(phase = p, lastAction = action)

    fun paused(s: SessionState, paused: Boolean) =
        if (paused) s.copy(phase = SessionPhase.PAUSED, lastAction = "pause")
        else s.copy(phase = SessionPhase.IDLE, lastAction = "resume")

    fun action(s: SessionState, action: String) = s.copy(lastAction = action)

    /** i18n key of the reason an automated/capture action is blocked, or null when allowed. */
    fun blockReason(env: SessionEnv, needsScreenshot: Boolean = false): String? = when {
        !env.a11y -> "session.block_a11y"
        env.killSwitch -> "session.block_kill"
        env.paused -> "session.block_paused"
        !env.foregroundAllowed -> "session.block_allowlist"
        needsScreenshot && !env.screenshots -> "session.block_shots"
        else -> null
    }

    fun next(s: SessionState, env: SessionEnv): NextAction = when {
        !env.a11y -> NextAction.ENABLE_A11Y
        !s.active -> NextAction.START_SESSION
        env.paused || env.killSwitch -> NextAction.RESUME
        s.phase in setOf(SessionPhase.RUNNING, SessionPhase.SHADOWING, SessionPhase.TEACHING, SessionPhase.CAPTURING) -> NextAction.WAIT
        !env.foregroundAllowed -> NextAction.ALLOW_TARGET
        s.unmarked > 0 -> NextAction.MARK
        s.keyframeCount == 0 -> NextAction.CAPTURE
        s.lastAction == "shadow_done" -> NextAction.RUN
        s.lastAction == "mark" || s.lastAction.startsWith("teach") || s.lastAction == "package_installed" -> NextAction.SHADOW
        else -> NextAction.CAPTURE
    }

    fun toMap(s: SessionState): Map<String, Any?> = linkedMapOf(
        "active" to s.active, "target" to s.target, "storyboard" to s.storyboardId,
        "storyboard_name" to s.storyboardName, "last_step" to s.lastStepId,
        "keyframes" to s.keyframeCount, "unmarked" to s.unmarked, "phase" to s.phase.wire,
        "last_action" to s.lastAction, "started_at" to s.startedAtMs
    )

    fun fromMap(m: Map<String, Any?>): SessionState = SessionState(
        active = m["active"] as? Boolean ?: false,
        target = m["target"] as? String ?: "",
        storyboardId = m["storyboard"] as? String ?: "",
        storyboardName = m["storyboard_name"] as? String ?: "",
        lastStepId = m["last_step"] as? String ?: "",
        keyframeCount = (m["keyframes"] as? Number)?.toInt() ?: 0,
        unmarked = (m["unmarked"] as? Number)?.toInt() ?: 0,
        // A restored session never resumes mid-run: transient phases fall back to idle.
        phase = SessionPhase.fromWire(m["phase"] as? String).let { if (it == SessionPhase.PAUSED) it else SessionPhase.IDLE },
        lastAction = m["last_action"] as? String ?: "",
        startedAtMs = (m["started_at"] as? Number)?.toLong() ?: 0L
    )
}

/** Continuous setup checklist. */
enum class WizardStep(val key: String) {
    A11Y("wiz.a11y"), OVERLAY("wiz.overlay"), BATTERY("wiz.battery"), ALLOWLIST("wiz.allowlist"),
    TOKEN("wiz.token"), SESSION("wiz.session")
}

data class WizardStatus(
    val a11y: Boolean, val overlay: Boolean, val battery: Boolean,
    val hasAllowed: Boolean, val token: Boolean, val sessionActive: Boolean
)

object WizardLogic {
    fun done(st: WizardStatus, step: WizardStep): Boolean = when (step) {
        WizardStep.A11Y -> st.a11y
        WizardStep.OVERLAY -> st.overlay || st.a11y // the a11y overlay covers the dock; SYSTEM_ALERT_WINDOW is a fallback
        WizardStep.BATTERY -> st.battery
        WizardStep.ALLOWLIST -> st.hasAllowed
        WizardStep.TOKEN -> st.token
        WizardStep.SESSION -> st.sessionActive
    }

    /** The first step not yet done (the highlighted one), or null when everything is ready. */
    fun current(st: WizardStatus): WizardStep? {
        // Token pairing is optional for local capture; do not block the session on it.
        val order = listOf(WizardStep.A11Y, WizardStep.OVERLAY, WizardStep.BATTERY, WizardStep.ALLOWLIST, WizardStep.SESSION)
        return order.firstOrNull { !done(st, it) } ?: if (!st.token) WizardStep.TOKEN else null
    }
}

/**
 * A latch that lets [fire] through exactly once (pure). Used where several paths may end the
 * same thing — e.g. a shadow panel closed by Cancel, by an accessibility reconnect and by a
 * stale Check tap — so the owner's "closed" callback never runs twice.
 */
class Once {
    @Volatile var done: Boolean = false
        private set

    /** True only for the first call; every later call returns false and changes nothing. */
    @Synchronized fun fire(): Boolean {
        if (done) return false
        done = true
        return true
    }
}
