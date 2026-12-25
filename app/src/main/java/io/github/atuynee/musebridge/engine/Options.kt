package io.github.atuynee.musebridge.engine

/**
 * Affirmation-first action model (pure, no Android).
 *
 * A *ready option* is a concrete outcome the user can approve with one tap: a question, up to
 * [OptionLogic.MAX_CHOICES] choices that each carry a precomputed local [ActionPlan], a screen
 * condition and an expiry. Approving runs the plan on the phone immediately — Muse is not asked
 * again. Ignoring it, or letting it expire, never causes an action.
 *
 * Options come from three places: a Muse message (`msg_send` with executable options), the
 * older `affirm` command, or locally (a "repeat this" option made from a timeline recording).
 */

/** What must be on screen before an option's plan may run. Empty = no extra condition. */
data class ScreenCondition(val pkg: String? = null, val text: String? = null) {
    val isEmpty: Boolean get() = pkg.isNullOrBlank() && text.isNullOrBlank()

    fun toMap(): Map<String, Any?> = linkedMapOf("package" to pkg, "text" to text)

    companion object {
        fun fromMap(o: JObj?): ScreenCondition = if (o == null) ScreenCondition() else ScreenCondition(
            o.strOrNull("package")?.trim()?.takeIf { it.isNotEmpty() },
            o.strOrNull("text")?.trim()?.takeIf { it.isNotEmpty() }?.take(120)
        )
    }
}

enum class OptionSource(val wire: String) {
    MUSE("muse"), AFFIRM("affirm"), LOCAL("local");

    companion object {
        fun fromWire(s: String?) = entries.firstOrNull { it.wire == s } ?: LOCAL
    }
}

/**
 * One choice. [plan] null (or empty) = answering only: nothing runs on the phone. [risk] is
 * `navigation` (default), `normal`, `risky`, `account` or `payment`; the last three must be held
 * for [holdMs] so a stray tap cannot approve them.
 */
data class ReadyChoice(val label: String, val plan: ActionPlan? = null, val risk: String = "navigation") {
    val runs: Boolean get() = plan != null && plan.actions.isNotEmpty()
    val holdMs: Long get() = if (risk in OptionLogic.HOLD_RISKS) OptionLogic.HOLD_MS else 0L

    fun toMap(): Map<String, Any?> = linkedMapOf("label" to label, "plan" to plan?.toJson(), "risk" to risk)

    companion object {
        fun fromMap(o: JObj): ReadyChoice? {
            val label = o.str("label").takeIf { it.isNotBlank() } ?: return null
            val plan = o.obj("plan")?.let { runCatching { ActionPlan.fromJson(it, 0) }.getOrNull() }
            return ReadyChoice(label, plan, OptionLogic.normRisk(o.strOrNull("risk")))
        }
    }
}

data class ReadyOption(
    val id: String,
    val source: OptionSource,
    val question: String,
    val choices: List<ReadyChoice>,
    val screen: ScreenCondition = ScreenCondition(),
    val createdAt: Long,
    /** Absolute expiry; null = until dismissed (local options are pruned by retention instead). */
    val expiresAt: Long? = null,
    val urgent: Boolean = false,
    /** Short context line (target app / task), metadata only. */
    val context: String = ""
) {
    fun toMap(): Map<String, Any?> = linkedMapOf(
        "id" to id, "source" to source.wire, "question" to question, "choices" to choices.map { it.toMap() },
        "screen" to screen.toMap(), "created_at" to createdAt, "expires_at" to expiresAt, "urgent" to urgent, "context" to context
    )

    companion object {
        fun fromMap(o: JObj): ReadyOption? {
            val id = o.str("id").takeIf { it.isNotEmpty() } ?: return null
            val choices = o.objList("choices").mapNotNull { ReadyChoice.fromMap(it) }
            if (choices.isEmpty()) return null
            return ReadyOption(id, OptionSource.fromWire(o.strOrNull("source")), o.str("question"), choices,
                ScreenCondition.fromMap(o.obj("screen")), o.long("created_at", 0), (o["expires_at"] as? Number)?.toLong(),
                o.bool("urgent", false), o.str("context"))
        }
    }
}

/** Result of the re-check made right before a plan runs. Anything but [OK] means: do nothing. */
enum class OptionCheck(val wire: String) {
    OK("ok"),
    EXPIRED("expired"),
    KILL_SWITCH("kill_switch"),
    PAUSED("paused"),
    NO_ACCESSIBILITY("no_accessibility"),
    NOT_ALLOWED("not_allowed"),
    SCREEN_CHANGED("screen_changed"),
    BAD_CHOICE("bad_choice");

    /** The option stays offered (the user may fix the situation and tap again before it expires). */
    val retryable: Boolean get() = this == PAUSED || this == NOT_ALLOWED || this == SCREEN_CHANGED || this == NO_ACCESSIBILITY
}

/**
 * Live environment at the moment of the tap. [visibleTexts] null = the screen could not be read
 * (no window, not allowlisted): a text condition then counts as not met.
 */
data class OptionEnv(
    val now: Long,
    val a11y: Boolean,
    val paused: Boolean,
    val killSwitch: Boolean,
    val foreground: String,
    val foregroundAllowed: Boolean,
    val visibleTexts: List<String>?
)

object OptionLogic {
    const val MAX_CHOICES = 3
    const val MAX_SHOWN = 3
    const val HOLD_MS = 600L
    /** Defaults when Muse gives no timeout: navigation-type questions 20 s, user requests 60 s. */
    const val NAV_TTL_MS = 20_000L
    const val USER_TTL_MS = 60_000L
    /** Local "repeat" options are kept this long unless dismissed. */
    const val LOCAL_TTL_MS = 7L * 24 * 3600 * 1000
    val HOLD_RISKS = setOf("risky", "account", "payment")
    private val RISKS = setOf("navigation", "normal", "risky", "account", "payment")

    fun normRisk(s: String?): String = s?.lowercase()?.takeIf { it in RISKS } ?: "navigation"

    fun expired(o: ReadyOption, now: Long): Boolean = o.expiresAt != null && now >= o.expiresAt

    fun secondsLeft(o: ReadyOption, now: Long): Long? = o.expiresAt?.let { ((it - now) / 1000).coerceAtLeast(0) }

    /** Fraction of the lifetime left (1 → 0) for the thin countdown bar; null without expiry. */
    fun fractionLeft(o: ReadyOption, now: Long): Double? {
        val end = o.expiresAt ?: return null
        val total = (end - o.createdAt).coerceAtLeast(1)
        return ((end - now).toDouble() / total).coerceIn(0.0, 1.0)
    }

    /** Package must match (when given); the text must be visible somewhere (case-insensitive). */
    fun screenMatches(cond: ScreenCondition, foreground: String, texts: List<String>?): Boolean {
        if (!cond.pkg.isNullOrBlank() && cond.pkg != foreground) return false
        val want = cond.text?.trim().orEmpty()
        if (want.isNotEmpty()) {
            val list = texts ?: return false
            if (list.none { it.contains(want, ignoreCase = true) }) return false
        }
        return true
    }

    /**
     * Gate checked immediately before execution, in this order: expiry, kill switch, pause,
     * accessibility, allowlisted foreground, screen condition. An answer-only choice (no plan)
     * only needs to be unexpired: nothing runs.
     */
    fun check(o: ReadyOption, choice: Int, env: OptionEnv): OptionCheck {
        if (expired(o, env.now)) return OptionCheck.EXPIRED
        val c = o.choices.getOrNull(choice) ?: return OptionCheck.BAD_CHOICE
        if (!c.runs) return OptionCheck.OK
        if (env.killSwitch) return OptionCheck.KILL_SWITCH
        if (env.paused) return OptionCheck.PAUSED
        if (!env.a11y) return OptionCheck.NO_ACCESSIBILITY
        if (!env.foregroundAllowed) return OptionCheck.NOT_ALLOWED
        if (!screenMatches(o.screen, env.foreground, env.visibleTexts)) return OptionCheck.SCREEN_CHANGED
        return OptionCheck.OK
    }

    /** A hold-to-confirm choice fires only when the press lasted long enough. */
    fun holdSatisfied(c: ReadyChoice, downAt: Long, upAt: Long): Boolean = upAt - downAt >= c.holdMs

    /**
     * Options worth showing in the rail for the app in front: unexpired, not dismissed, package
     * condition met (or none), urgent first then newest, at most [MAX_SHOWN].
     */
    fun relevant(list: List<ReadyOption>, foreground: String, now: Long, dismissed: Set<String> = emptySet()): List<ReadyOption> =
        list.filter { !expired(it, now) && it.id !in dismissed && (it.screen.pkg.isNullOrBlank() || it.screen.pkg == foreground) }
            .sortedWith(compareBy<ReadyOption>({ !it.urgent }, { -it.createdAt }))
            .take(MAX_SHOWN)

    /** Splits into (still valid, expired). Expired ones are reported as "no action". */
    fun prune(list: List<ReadyOption>, now: Long): Pair<List<ReadyOption>, List<ReadyOption>> = list.partition { !expired(it, now) }

    /** The plan as it is executed: fresh from the moment of the tap (the option expiry was already checked). */
    fun planForRun(p: ActionPlan, now: Long): ActionPlan = p.copy(receivedAtMs = now)

    /** Builds a ready option from a waiting Muse message (options may or may not carry plans). */
    fun fromMessage(m: ThreadMsg): ReadyOption? {
        if (!m.waiting || m.options.isEmpty()) return null
        val choices = m.options.take(MAX_CHOICES).map { ReadyChoice(it.label, it.run, normRisk(it.risk)) }
        return ReadyOption(m.id, OptionSource.MUSE, m.text, choices, m.screen, m.createdAt, m.deadline, m.urgent,
            listOf(m.context.target.substringAfterLast('.'), m.context.storyboard).filter { it.isNotEmpty() }.joinToString(" · "))
    }

    /** The older `affirm` command shown as a ready option (same rules, result goes back as affirm_result). */
    fun fromAffirm(id: String, question: String, options: List<AffirmOption>, timeoutMs: Long, now: Long, screen: ScreenCondition = ScreenCondition()): ReadyOption =
        ReadyOption(id, OptionSource.AFFIRM, question, options.take(MAX_CHOICES).map { ReadyChoice(it.label, it.plan, normRisk(it.risk)) },
            screen, now, now + timeoutMs)
}
