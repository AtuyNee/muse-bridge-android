package io.github.atuynee.musebridge.session

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.github.atuynee.musebridge.a11y.HandleController
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.TreeSerializer
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.engine.ChoiceResult
import io.github.atuynee.musebridge.engine.Json
import io.github.atuynee.musebridge.engine.MessageLogic
import io.github.atuynee.musebridge.engine.Msg
import io.github.atuynee.musebridge.engine.OptionCheck
import io.github.atuynee.musebridge.engine.OptionEnv
import io.github.atuynee.musebridge.engine.OptionLogic
import io.github.atuynee.musebridge.engine.OptionSource
import io.github.atuynee.musebridge.engine.ReadyOption
import io.github.atuynee.musebridge.engine.ResultPolicy
import io.github.atuynee.musebridge.engine.asObj
import io.github.atuynee.musebridge.engine.tr

/**
 * Ready options on the phone (affirmation-first). Three sources, one behaviour:
 *  - Muse messages with options (waiting questions in [MessageCenter]);
 *  - the older `affirm` command (kept in memory, answered with `affirm_result`);
 *  - local "repeat" options made from a timeline recording (persisted).
 *
 * One tap on a choice re-checks expiry, pause/kill switch, allowlist and the screen condition,
 * then runs the precomputed plan locally at once (no new Muse inference). Multi-step plans stop
 * at the first failure (GestureExecutor). Timeout or ignore = no action.
 */
object OptionCenter {
    private const val PREFS = "options"
    private const val KEY = "local"
    private const val KEY_RESULTS = "results"
    private val main = Handler(Looper.getMainLooper())
    private val affirms = LinkedHashMap<String, Pair<ReadyOption, (Int?, String?, String, String) -> Unit>>()
    private val dismissed = HashSet<String>()
    private val inFlight = HashSet<String>()
    /** Last check/outcome per option id, shown on the option card ("Screen changed — nothing done"). */
    val notes = HashMap<String, String>()
    @Volatile private var ticking = false
    /**
     * Recent choice/shadow/run results (newest first), shown temporarily on the edge handle and
     * persisted so the rail history survives a process kill (MIUI) and can be reopened later.
     * Labels/details are step and choice names only — never field contents or secrets.
     */
    private var results: List<ChoiceResult> = emptyList()
    @Volatile private var app: Context? = null

    /**
     * Remembers the app context and loads the persisted result history once, merged with any
     * result recorded in memory before this first attach (never overwritten by the disk copy).
     */
    fun attach(ctx: Context) {
        if (app != null) return
        app = ctx.applicationContext
        val raw = app!!.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_RESULTS, null)
        val loaded = raw?.let {
            runCatching {
                (Json.parseObject(it)["results"] as? List<*>)?.mapNotNull { e -> asObj(e)?.let { o -> ChoiceResult.fromMap(o) } }
            }.getOrNull()
        }.orEmpty()
        val hadMemory = synchronized(this) {
            val mem = results
            results = ResultPolicy.merge(mem, loaded)
            mem.isNotEmpty()
        }
        if (hadMemory) persistResults()
    }

    private fun persistResults() {
        val ctx = app ?: return
        val snapshot = synchronized(this) { results }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_RESULTS, Json.stringify(mapOf("v" to 1, "results" to snapshot.map { it.toMap() }))).apply()
    }

    fun resultHistory(): List<ChoiceResult> = synchronized(this) { results }

    fun currentResult(now: Long, finishedAt: Long): ChoiceResult? = ResultPolicy.current(resultHistory(), now, finishedAt)

    private fun putResult(r: ChoiceResult) {
        synchronized(this) { results = ResultPolicy.record(results, r) }
        persistResults()
        BridgeHub.log("result ${r.status}: ${r.label}")
        // Machine-readable copy for the daemon log, so verification never depends on catching
        // the strip in a screenshot. No screen contents, no secrets.
        BridgeHub.send(Msg.Event("choice_result", mapOf(
            "id" to r.optionId, "label" to r.label, "status" to r.status, "detail" to r.detail,
            "started_at" to r.startedAt, "updated_at" to r.updatedAt)))
    }

    /** Shadow/run (and other local work) report into the same result strip + history. */
    fun recordResult(ctx: Context, label: String, status: String, detail: String) {
        attach(ctx)
        putResult(ResultPolicy.started(BridgeHub.newId("res"), label, status, detail, System.currentTimeMillis()))
        changed()
    }

    /** Rail open: keep visible results on screen while the user reads them. */
    fun holdResults(now: Long, finishedAt: Long) {
        synchronized(this) {
            results = results.map { if (ResultPolicy.visible(it, now, finishedAt)) ResultPolicy.hold(it, now) else it }
        }
        persistResults()
    }

    /** "Dismiss" on the result card: the tab goes back to normal (or away). */
    fun dismissResults() {
        synchronized(this) { results = ResultPolicy.dismissAll(results) }
        persistResults()
        changed()
    }

    private fun locals(ctx: Context): List<ReadyOption> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        return runCatching { (Json.parseObject(raw)["options"] as? List<*>)?.mapNotNull { asObj(it)?.let { o -> ReadyOption.fromMap(o) } } }
            .getOrNull() ?: emptyList()
    }

    private fun saveLocals(ctx: Context, list: List<ReadyOption>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY, Json.stringify(mapOf("v" to 1, "options" to list.map { it.toMap() }))).commit()
    }

    /** Every unexpired option from every source (not filtered by app). */
    fun all(ctx: Context): List<ReadyOption> {
        attach(ctx)
        val now = System.currentTimeMillis()
        val muse = MessageLogic.waiting(MessageCenter.store(ctx)).mapNotNull { OptionLogic.fromMessage(it) }
        val aff = synchronized(affirms) { affirms.values.map { it.first } }
        return (muse + aff + locals(ctx)).filter { !OptionLogic.expired(it, now) && it.id !in inFlight }
    }

    /** Options for the rail over [foreground] (max 3, urgent first). */
    fun ready(ctx: Context, foreground: String): List<ReadyOption> =
        OptionLogic.relevant(all(ctx), foreground, System.currentTimeMillis(), dismissed)

    fun count(ctx: Context, foreground: String): Int = ready(ctx, foreground).size

    fun newestAt(ctx: Context): Long = all(ctx).filter { it.id !in dismissed }.maxOfOrNull { it.createdAt } ?: 0L

    private fun changed() = main.post { HandleController.refresh() }

    /** `affirm` from the daemon: becomes a ready option (badge only, never a big panel). */
    fun addAffirm(ctx: Context, a: Msg.Affirm, onResult: (Int?, String?, String, String) -> Unit) {
        attach(ctx)
        val o = OptionLogic.fromAffirm(a.id, a.question, a.options, a.timeoutMs, System.currentTimeMillis(), a.screen)
        synchronized(affirms) { affirms[a.id] = o to onResult }
        BridgeHub.log("affirm ${a.id}: ready option on the handle (${a.options.size} choice(s), ${a.timeoutMs / 1000}s)")
        startTick(ctx)
        changed()
    }

    /** Local "repeat" option from a recording. */
    fun addLocal(ctx: Context, o: ReadyOption) {
        saveLocals(ctx, locals(ctx).filterNot { it.id == o.id } + o)
        BridgeHub.log("local ready option ${o.id} added (shown when ${o.screen.pkg} is in front)")
        changed()
    }

    fun locals(ctx: Context, includeExpired: Boolean): List<ReadyOption> =
        if (includeExpired) locals(ctx) else locals(ctx).filter { !OptionLogic.expired(it, System.currentTimeMillis()) }

    fun find(ctx: Context, id: String): ReadyOption? = all(ctx).firstOrNull { it.id == id }

    /** "Not now" / "Ignore" / "Dismiss": never an action. */
    fun dismiss(ctx: Context, id: String) {
        val o = find(ctx, id) ?: return
        when (o.source) {
            OptionSource.MUSE -> dismissed.add(id) // stays answerable in Messages; its own timeout reports "no action"
            OptionSource.AFFIRM -> finishAffirm(id, null, null, "dismissed", "user ignored; no action")
            OptionSource.LOCAL -> saveLocals(ctx, locals(ctx).filterNot { it.id == id })
        }
        notes.remove(id)
        changed()
    }

    private fun finishAffirm(id: String, choice: Int?, label: String?, status: String, detail: String) {
        val cb = synchronized(affirms) { affirms.remove(id)?.second } ?: return
        cb(choice, label, status, detail)
    }

    private fun env(ctx: Context): OptionEnv {
        val svc = MuseAccessibilityService.instance
        val st = BridgeSettings(ctx)
        val fg = svc?.foregroundPackage().orEmpty()
        val allowed = st.isPackageAllowed(fg, ctx.packageName)
        // Screen texts are read only for an allowlisted app in front (never editable/password contents).
        val texts = if (svc != null && allowed) svc.rootInActiveWindow?.let { root ->
            val (w, h) = svc.screenSize()
            TreeSerializer.textNodes(root, w, h, skipEditable = true).map { it.text }
        } else null
        return OptionEnv(System.currentTimeMillis(), svc != null, st.paused, st.killSwitch, fg, allowed, texts)
    }

    /**
     * The user tapped [choice] of option [id]. Returns the check result; [OptionCheck.OK] means
     * the plan was started (or the answer recorded when the choice has no plan).
     */
    fun choose(ctx: Context, id: String, choice: Int): OptionCheck {
        val o = find(ctx, id) ?: return OptionCheck.EXPIRED
        val env = env(ctx)
        val check = OptionLogic.check(o, choice, env)
        if (check != OptionCheck.OK) {
            // Notes may end up in the persisted history and choice_result: a package name is only
            // shown when that app is allowlisted (not_allowed reads generically).
            notes[id] = tr("opt.check_${check.wire}", if (env.foregroundAllowed) env.foreground.substringAfterLast('.') else "")
            BridgeHub.log("option $id choice $choice not run: ${check.wire}")
            if (!check.retryable) {
                // The option is gone after this: keep the outcome visible on the handle.
                val label = o.choices.getOrNull(choice)?.label ?: o.question
                putResult(ResultPolicy.started(id, label, check.wire, notes[id].orEmpty(), System.currentTimeMillis()))
                report(ctx, o, choice, check.wire, "not executed: ${check.wire}", 0)
            }
            changed()
            return check
        }
        val c = o.choices[choice]
        val plan = c.plan
        if (plan == null || plan.actions.isEmpty()) {
            putResult(ResultPolicy.started(id, c.label, "chosen", tr("opt.result_chosen", c.label), System.currentTimeMillis()))
            report(ctx, o, choice, "chosen", "answer only; nothing ran on the phone", 0)
            changed()
            return check
        }
        val svc = MuseAccessibilityService.instance ?: return OptionCheck.NO_ACCESSIBILITY
        inFlight.add(id)
        notes[id] = tr("opt.running", c.label)
        val running = ResultPolicy.started(id, c.label, "running", tr("opt.running", c.label), System.currentTimeMillis())
        putResult(running)
        HandleController.collapse()
        BridgeHub.log("option $id: running \"${c.label}\" locally (${plan.describe()})")
        // Give the rail a moment to collapse so gestures reach the app underneath.
        main.postDelayed({
            svc.executor.runPlan(OptionLogic.planForRun(plan, System.currentTimeMillis())) { status, detail, executed ->
                inFlight.remove(id)
                val st = if (status == "ok") "executed" else status
                BridgeHub.log("option $id → $st $detail")
                report(ctx, o, choice, st, detail, executed)
                val text = tr("opt.result_$st".takeIf { st in RESULT_KEYS } ?: "opt.result_other", c.label, st)
                // Emergency stop clears the history; a late callback must not bring a result back.
                if (resultHistory().any { it.optionId == id && it.startedAt == running.startedAt }) {
                    putResult(ResultPolicy.completed(running, st, text, System.currentTimeMillis()))
                }
                SessionController.note(ctx, "option_$st", text)
                changed()
            }
        }, 200)
        return check
    }

    private val RESULT_KEYS = setOf("executed", "failed", "blocked", "paused", "expired", "cancelled")

    /** Sends the outcome back where the option came from. */
    private fun report(ctx: Context, o: ReadyOption, choice: Int, status: String, detail: String, executed: Int) {
        val label = o.choices.getOrNull(choice)?.label
        when (o.source) {
            OptionSource.MUSE -> MessageCenter.reply(ctx, o.id, "", choice,
                mapOf("status" to status, "detail" to detail, "executed" to executed))
            OptionSource.AFFIRM -> finishAffirm(o.id, choice, label, status, detail)
            OptionSource.LOCAL -> if (status == "executed") notes[o.id] = tr("opt.result_executed", label ?: "", status)
        }
        if (o.source != OptionSource.LOCAL) notes.remove(o.id)
    }

    /** Expires `affirm` options: reported as timeout, no action. Local options are pruned silently. */
    private fun startTick(ctx: Context) {
        if (ticking) return
        ticking = true
        val app = ctx.applicationContext
        fun tick() {
            val now = System.currentTimeMillis()
            // A choice already running is not "unanswered": its own result reports back when the plan ends.
            val gone = synchronized(affirms) { affirms.values.map { it.first }.filter { OptionLogic.expired(it, now) && it.id !in inFlight } }
            gone.forEach { finishAffirm(it.id, null, null, "timeout", "no answer in time; no action") }
            if (gone.isNotEmpty()) timedOut(gone, now)
            val (keep, old) = OptionLogic.prune(locals(app), now)
            if (old.isNotEmpty()) saveLocals(app, keep)
            if (synchronized(affirms) { affirms.isNotEmpty() }) main.postDelayed({ tick() }, 1000) else ticking = false
        }
        main.post { tick() }
    }

    /**
     * Ready options (`affirm` or Muse message options) that expired without a tap: nothing ran.
     * Executable ones show a temporary "Timed out" result on the handle; answer-only questions
     * and options the user dismissed stay silent. Local repeat options never come here.
     */
    fun timedOut(gone: List<ReadyOption>, now: Long) {
        var shown = 0
        gone.forEach { o ->
            if (o.createdAt <= stoppedAt) return@forEach
            val r = ResultPolicy.timedOut(o, now, o.id in dismissed, tr("opt.result_timeout", ResultPolicy.shortLabel(o.question))) ?: return@forEach
            putResult(r)
            shown++
        }
        gone.forEach { notes.remove(it.id); dismissed.remove(it.id) }
        if (shown > 0) BridgeHub.log("$shown executable ready option(s) timed out: no action taken")
        changed()
    }

    fun anyRunning(): Boolean = inFlight.isNotEmpty()

    /** Emergency stop: every pending affirm ends with "dismissed", nothing runs. */
    fun dismissAll() {
        val ids = synchronized(affirms) { affirms.keys.toList() }
        ids.forEach { finishAffirm(it, null, null, "dismissed", "dismissed by emergency stop") }
        inFlight.clear()
        synchronized(this) { results = emptyList() }
        persistResults()
        stoppedAt = System.currentTimeMillis()
    }

    /** Last emergency stop: options from before it never produce timeout feedback afterwards. */
    @Volatile private var stoppedAt = 0L
}
