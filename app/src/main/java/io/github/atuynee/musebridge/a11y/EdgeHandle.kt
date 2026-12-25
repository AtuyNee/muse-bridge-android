package io.github.atuynee.musebridge.a11y

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.atuynee.musebridge.R
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.bridge.Safety
import io.github.atuynee.musebridge.engine.ChoiceResult
import io.github.atuynee.musebridge.engine.Edge
import io.github.atuynee.musebridge.engine.FinishGuard
import io.github.atuynee.musebridge.engine.HandleGlyph
import io.github.atuynee.musebridge.engine.HandleTouch
import io.github.atuynee.musebridge.engine.HandleInputs
import io.github.atuynee.musebridge.engine.HandleMode
import io.github.atuynee.musebridge.engine.HandlePolicy
import io.github.atuynee.musebridge.engine.HandleView
import io.github.atuynee.musebridge.engine.I18n
import io.github.atuynee.musebridge.engine.OptionCheck
import io.github.atuynee.musebridge.engine.OptionLogic
import io.github.atuynee.musebridge.engine.OptionSource
import io.github.atuynee.musebridge.engine.RailAction
import io.github.atuynee.musebridge.engine.ReadyOption
import io.github.atuynee.musebridge.engine.RecChurn
import io.github.atuynee.musebridge.engine.RecState
import io.github.atuynee.musebridge.engine.ReconnectTracker
import io.github.atuynee.musebridge.engine.ResultPolicy
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.record.TimelineRecorder
import io.github.atuynee.musebridge.session.ComposeActivity
import io.github.atuynee.musebridge.session.MessageCenter
import io.github.atuynee.musebridge.session.OptionCenter
import io.github.atuynee.musebridge.session.SessionController
import io.github.atuynee.musebridge.ui.Flat
import io.github.atuynee.musebridge.ui.MainActivity
import io.github.atuynee.musebridge.ui.Trail

/**
 * Owns the edge handle. All decisions come from [HandlePolicy]; this object only gathers the
 * live inputs and keeps exactly one handle bound to the *current* accessibility service:
 * a reconnect always builds a fresh, collapsed handle (never reuses views of a dead service),
 * so repeated reconnects cannot create duplicates.
 */
object HandleController {
    private val main = Handler(Looper.getMainLooper())
    private var handle: EdgeHandle? = null
    private val reconnects = ReconnectTracker()
    @Volatile var unstable = false
        private set
    private var hiddenUntil = 0L
    private var finishedAt = 0L
    var lastExpandedAt = 0L
    /** Last foreground package that is not the keyboard. */
    @Volatile var lastFg: String = ""
        private set
    @Volatile var imeVisible = false
        private set
    @Volatile var imeTop: Int? = null
        private set
    private var imeCache: Pair<Long, Set<String>>? = null
    private var lastFailLog = 0L
    /** Application context kept for the notification while the service is away. */
    @Volatile private var appCtx: Context? = null

    /** Packages of the enabled keyboards (cached 30 s). */
    fun imePackages(ctx: Context): Set<String> {
        val now = System.currentTimeMillis()
        imeCache?.let { (at, set) -> if (now - at < 30_000) return set }
        val set = runCatching {
            ctx.getSystemService(InputMethodManager::class.java)?.enabledInputMethodList?.map { it.packageName }?.toSet()
        }.getOrNull() ?: emptySet()
        imeCache = now to set
        return set
    }

    fun onServiceConnected(svc: MuseAccessibilityService) {
        appCtx = svc.applicationContext
        // Same binding again (duplicate connect / rebind): keep the existing handle and rail
        // state instead of destroying and rebuilding the overlay under the user.
        if (handle?.svc !== svc) {
            handle?.destroy()
            handle = null
        }
        unstable = reconnects.connected(System.currentTimeMillis())
        if (unstable) BridgeHub.log("accessibility reconnected more than ${HandlePolicy.RECONNECT_LIMIT}× in 2 min: handle marked unstable (the system may be killing the service)")
        lastFg = svc.foregroundPackage().takeIf { it !in imePackages(svc) }.orEmpty()
        refresh()
    }

    fun onServiceGone(svc: MuseAccessibilityService) {
        reconnects.disconnected()
        if (handle?.svc === svc) {
            handle?.destroy()
            handle = null
        }
        appCtx = svc.applicationContext
        notifyWithoutService(svc.applicationContext)
    }

    /**
     * No service, so no handle: a paused recording still keeps the notification (with its
     * Finish / Emergency stop) and says honestly that it waits for accessibility; otherwise it goes.
     */
    private fun notifyWithoutService(ctx: Context) {
        val rec = TimelineRecorder.state
        HandleNotifier.update(ctx, wanted = rec != RecState.OFF, hidden = false, display = TimelineRecorder.display(ctx))
    }

    fun onForeground(svc: MuseAccessibilityService, pkg: String) {
        if (pkg in imePackages(svc)) imeVisible = true else lastFg = pkg
        updateIme(svc)
        refresh()
    }

    fun onWindowsChanged(svc: MuseAccessibilityService) {
        var changed = updateIme(svc)
        // Closing the notification shade or a system dialog often sends no window-state event for
        // the app underneath; re-read the active window so the handle comes back over it.
        val fg = runCatching { svc.foregroundPackage() }.getOrDefault("")
        if (fg.isNotEmpty() && fg != lastFg && fg !in imePackages(svc)) {
            lastFg = fg
            changed = true
        }
        if (changed) refresh()
    }

    /** Reads whether a keyboard window is on screen and where its top edge is. Returns true on change. */
    private fun updateIme(svc: MuseAccessibilityService): Boolean {
        val ws = try { svc.windows } catch (e: Exception) { emptyList() }
        val ime = ws.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val top = ime?.let { w -> Rect().also { w.getBoundsInScreen(it) }.top }
        val vis = ime != null
        val changed = vis != imeVisible || top != imeTop
        imeVisible = vis
        imeTop = top
        return changed
    }

    fun inputs(ctx: Context): HandleInputs {
        val st = BridgeSettings(ctx)
        val svc = MuseAccessibilityService.instance
        val fgPkg = lastFg.ifEmpty { svc?.foregroundPackage().orEmpty() }
        val fg = HandlePolicy.classify(fgPkg, ctx.packageName, st.isPackageAllowed(fgPkg, ctx.packageName), imePackages(ctx))
        val s = SessionController.state(ctx)
        val now = System.currentTimeMillis()
        return HandleInputs(
            a11y = svc != null, killSwitch = st.killSwitch, paused = st.paused, sessionActive = s.active,
            rec = TimelineRecorder.state, fg = fg, imeVisible = imeVisible,
            unread = MessageCenter.unread(ctx), readyOptions = OptionCenter.count(ctx, fgPkg),
            newestIncomingAt = maxOf(OptionCenter.newestAt(ctx), MessageCenter.newestIncomingAt(ctx)),
            now = now, hiddenUntil = hiddenUntil, finishedAt = finishedAt,
            lastExpandedAt = lastExpandedAt, unstable = unstable, keyframes = s.keyframeCount, unmarked = s.unmarked,
            result = OptionCenter.currentResult(now, finishedAt),
            recPauseReason = TimelineRecorder.pauseReason, recAutoPaused = TimelineRecorder.autoPaused,
            recServiceAway = TimelineRecorder.serviceAway
        )
    }

    /** Re-evaluates when the temporary choice result is due to go away. */
    private val resultExpiry = Runnable { refresh() }

    private fun scheduleResultExpiry(i: HandleInputs) {
        main.removeCallbacks(resultExpiry)
        ResultPolicy.nextCheckAt(i.result, i.now, i.finishedAt)?.let { at ->
            main.postDelayed(resultExpiry, (at - i.now).coerceAtLeast(0) + 150)
        }
    }

    /** Called while the rail is open: a visible result stays until the user is done reading. */
    fun holdResult() {
        OptionCenter.holdResults(System.currentTimeMillis(), finishedAt)
    }

    /** Earlier results for the rail (after the last Finish). */
    fun earlierResults(current: ChoiceResult?): List<ChoiceResult> =
        ResultPolicy.earlier(OptionCenter.resultHistory(), current, finishedAt)

    /** Re-evaluates and (re)draws the handle. Safe to call from any thread, any number of times. */
    fun refresh() {
        if (Looper.myLooper() != Looper.getMainLooper()) { main.post { refresh() }; return }
        val svc = MuseAccessibilityService.instance ?: run { appCtx?.let { notifyWithoutService(it) }; return }
        val i = inputs(svc)
        val v = HandlePolicy.view(i)
        HandleNotifier.update(svc.applicationContext, HandlePolicy.notifyWanted(i), i.now < hiddenUntil, i.recDisplay)
        scheduleResultExpiry(i)
        if (v.mode == HandleMode.GONE) {
            // Never pull the tab from under a finger that is dragging it (e.g. a result expiring
            // mid-drag); the release calls refresh() again. Kill switch/emergency stop use destroy().
            if (handle?.dragging == true && !i.killSwitch && i.a11y) return
            handle?.hide()
            return
        }
        val h = handle?.takeIf { it.svc === svc } ?: EdgeHandle(svc).also { handle?.destroy(); handle = it }
        h.render(v, i)
        if (!h.show()) {
            val now = System.currentTimeMillis()
            if (now - lastFailLog > 10_000) {
                lastFailLog = now
                BridgeHub.log("edge handle could not be shown (window manager refused the overlay)")
            }
        }
    }

    /**
     * Bounded retries after flows that leave and come back (Mark/Save, compose, resume): the
     * foreground-change hook usually redraws first; these catch the cases it misses.
     */
    fun ensureSoon(reason: String) {
        unhideQuietly()
        for (d in longArrayOf(250, 900, 2200)) main.postDelayed({ refresh() }, d)
        main.postDelayed({
            val svc = MuseAccessibilityService.instance
            if (svc == null) BridgeHub.log("handle not shown after $reason: accessibility service is off")
            else {
                val v = HandlePolicy.view(inputs(svc))
                if (v.mode != HandleMode.GONE && handle?.isShown != true) BridgeHub.log("handle not shown after $reason (retried 3×)")
            }
        }, 2600)
    }

    private fun unhideQuietly() { hiddenUntil = 0 }

    fun isShown(): Boolean = handle?.isShown == true

    fun collapse() { handle?.collapse() }

    /** Hides the handle for one screenshot (no-op when it is not shown). */
    fun hiddenWhile(block: (done: () -> Unit) -> Unit) {
        val h = handle
        if (h == null || !h.isShown) block {} else h.hiddenWhile(block)
    }

    fun hideFor(ctx: Context, ms: Long = HandlePolicy.HIDE_MS) {
        hiddenUntil = System.currentTimeMillis() + ms
        BridgeHub.log("handle hidden for ${ms / 60000} min")
        refresh()
        main.postDelayed({ refresh() }, ms + 200)
    }

    fun unhide() {
        hiddenUntil = 0
        refresh()
    }

    /** Finish: ends the task session and the recording; the handle goes away until something new arrives. */
    fun finish(ctx: Context) {
        if (TimelineRecorder.state != RecState.OFF) TimelineRecorder.stop(ctx, "finish")
        if (SessionController.state(ctx).active) SessionController.stop(ctx)
        finishedAt = System.currentTimeMillis()
        hiddenUntil = 0
        collapse()
        refresh()
    }

    fun openCompose(ctx: Context, replyTo: String?) {
        collapse()
        runCatching {
            ctx.startActivity(Intent(ctx, ComposeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .apply { if (replyTo != null) putExtra(ComposeActivity.EXTRA_REPLY_TO, replyTo) })
        }.onFailure { BridgeHub.log("could not open the message screen: ${it.message}") }
    }

    fun perform(ctx: Context, action: RailAction) {
        // Correlation only (which tool was tapped, when); rate limited, never what is on screen.
        A11yDiag.record(io.github.atuynee.musebridge.engine.DiagKind.ACTION, "rail_${action.name.lowercase()}")
        when (action) {
            RailAction.ALLOW_APP -> if (lastFg !in HandlePolicy.SYSTEM_UI) {
                SessionController.allowForeground(ctx)?.let { BridgeHub.log("allowlisted $it from the handle") }
            }
            RailAction.REC_START -> TimelineRecorder.start(ctx, BridgeSettings(ctx).recordFrames)?.let { SessionController.say(ctx, it) }
            RailAction.REC_PAUSE -> TimelineRecorder.pause(ctx)
            RailAction.REC_RESUME -> TimelineRecorder.resume(ctx)?.let { SessionController.say(ctx, it) }
            // Opened inside the rail itself (EdgeHandle keeps it open); nothing to do here.
            RailAction.MORE -> return
            RailAction.REC_STOP -> TimelineRecorder.stop(ctx)
            RailAction.CAPTURE -> SessionController.capture(ctx)
            RailAction.MARK -> SessionController.mark(ctx)
            RailAction.RUN -> SessionController.run(ctx)
            RailAction.SHADOW -> SessionController.shadow(ctx)
            RailAction.MESSAGES -> openCompose(ctx, null)
            RailAction.RESUME_AUTOMATION -> Safety.setPaused(ctx, false, "handle")
            RailAction.PAUSE_AUTOMATION -> Safety.setPaused(ctx, true, "handle")
            RailAction.OPEN_APP -> runCatching { ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            RailAction.HIDE -> hideFor(ctx)
            RailAction.FINISH -> finish(ctx)
        }
        collapse()
        refresh()
    }

    /** Emergency stop / service gone: drop the handle entirely. */
    fun destroy() {
        handle?.destroy()
        handle = null
    }
}

/**
 * The handle views: a 40×72dp tab on a screen edge plus, when tapped, a compact option rail
 * next to it. Both windows are TYPE_ACCESSIBILITY_OVERLAY, never focusable (OverlayHost
 * enforces it) and never contain text input.
 */
class EdgeHandle(val svc: MuseAccessibilityService) {
    private val ctx: Context = svc
    private val main = Handler(Looper.getMainLooper())
    private val prefs = ctx.getSharedPreferences("handle", Context.MODE_PRIVATE)
    private var edge = Edge.fromWire(prefs.getString("edge", Edge.RIGHT.wire))
    private var yPos = prefs.getInt("y", -1)
    private val wPx = Flat.dp(ctx, HandlePolicy.SIZE_W_DP)
    private val hPx = Flat.dp(ctx, HandlePolicy.SIZE_H_DP)

    private val stripe = View(ctx)
    private val glyph = TextView(ctx).apply { textSize = 15f; gravity = Gravity.CENTER; typeface = Flat.SANS_BOLD }
    private val badge = TextView(ctx).apply { textSize = 13f; gravity = Gravity.CENTER; typeface = Flat.SANS_BOLD; setTextColor(Flat.BONE) }
    private val mark = Flat.micro(ctx, "MB", Flat.MUTE).apply { textSize = 9f; gravity = Gravity.CENTER }
    /** Result strip: short status word + choice label, beside the glyph column (inner side). */
    private val resultWord = Flat.micro(ctx, "").apply { textSize = 10f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
    private val resultLabel = TextView(ctx).apply {
        textSize = 12.5f; setTextColor(Flat.TEXT); maxLines = 2; ellipsize = TextUtils.TruncateAt.END
    }
    private val resultBox = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        visibility = View.GONE
    }
    private val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    val tab = FrameLayout(ctx)
    private val tabLp = OverlayHost.params(width = wPx, height = hPx, gravity = Gravity.TOP or Gravity.END)

    private var rail: RailLayout? = null
    private var railLp: WindowManager.LayoutParams? = null
    /** Rail parts: scrollable cards on top, fixed action footer (tools, Messages/Hide, Finish) below. */
    private var railScroll: MaxHeightScroll? = null
    private var railContent: LinearLayout? = null
    private var railFooter: LinearLayout? = null
    /** "More" was tapped: every context tool is shown until the rail closes. */
    private var moreOpen = false
    private var expanded = false
    private var escape = false
    private var lastTouch = 0L
    private var outsideAt = 0L
    private var railOpenedAt = 0L
    /** First Finish tap (armed); null = not armed. */
    private var finishArmedAt: Long? = null
    var isShown = false
        private set
    private var view: HandleView = HandleView.GONE
    private var inputs: HandleInputs? = null
    private var optionIndex = 0
    private var countdown: Pair<ReadyOption, LinearLayout>? = null
    private var pulseOn = false

    init {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        col.addView(glyph)
        col.addView(badge)
        col.addView(mark)
        resultBox.addView(resultWord)
        resultBox.addView(resultLabel)
        resultBox.setPadding(Flat.dp(ctx, 8), Flat.dp(ctx, 4), Flat.dp(ctx, 4), Flat.dp(ctx, 4))
        // The glyph column keeps its 40dp; the strip only exists while a result is shown.
        row.addView(col, LinearLayout.LayoutParams(wPx, ViewGroup.LayoutParams.MATCH_PARENT))
        row.addView(resultBox, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        tab.background = Trail.overlaySurface(ctx)
        tab.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        tab.addView(stripe, FrameLayout.LayoutParams(Flat.dp(ctx, 3), ViewGroup.LayoutParams.MATCH_PARENT))
        tab.isClickable = true
        installTouch()
    }

    // --- window management --------------------------------------------------------------------

    fun show(): Boolean {
        if (isShown && svc.overlays.contains(tab)) return true
        positionTab(update = false)
        isShown = svc.overlays.add(tab, tabLp)
        if (isShown) A11yDiag.record(io.github.atuynee.musebridge.engine.DiagKind.ACTION, "handle_add")
        return isShown
    }

    fun hide() {
        collapse()
        if (isShown) A11yDiag.record(io.github.atuynee.musebridge.engine.DiagKind.ACTION, "handle_remove")
        svc.overlays.remove(tab)
        isShown = false
    }

    fun destroy() {
        hide()
        main.removeCallbacksAndMessages(null)
    }

    fun hiddenWhile(block: (done: () -> Unit) -> Unit) {
        val railView = rail
        tab.visibility = View.INVISIBLE
        railView?.visibility = View.INVISIBLE
        main.postDelayed({
            block { main.post { tab.visibility = View.VISIBLE; railView?.visibility = View.VISIBLE } }
        }, 150)
    }

    private fun screen(): Pair<Int, Int> = svc.screenSize()

    private fun positionTab(update: Boolean = true) {
        val (_, h) = screen()
        val base = if (yPos < 0) HandlePolicy.defaultY(h) else yPos
        tabLp.y = HandlePolicy.clampY(base, hPx, h, Flat.dp(ctx, 48), Flat.dp(ctx, HandlePolicy.BOTTOM_RESERVE_DP),
            if (HandleController.imeVisible) HandleController.imeTop else null)
        tabLp.x = 0
        tabLp.width = if (view.wide) Flat.dp(ctx, HandlePolicy.RESULT_W_DP) else wPx
        tabLp.gravity = Gravity.TOP or if (edge == Edge.LEFT) Gravity.START else Gravity.END
        // Glyph column on the screen edge, result strip on the inner side.
        row.layoutDirection = if (edge == Edge.LEFT) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
        (stripe.layoutParams as FrameLayout.LayoutParams).gravity = if (edge == Edge.LEFT) Gravity.END else Gravity.START
        stripe.requestLayout()
        if (update && isShown) svc.overlays.update(tab, tabLp)
    }

    // --- state --------------------------------------------------------------------------------

    fun render(v: HandleView, i: HandleInputs) {
        view = v
        inputs = i
        val r = v.result
        // A fresh result stays readable even over an app that is not allowed (e.g. after "open app").
        tab.alpha = if (v.mode == HandleMode.DIMMED && r == null) 0.55f else 1f
        val (ch, color) = glyphOf(v.glyph)
        glyph.text = ch
        glyph.setTextColor(color)
        badge.text = if (v.badge > 0) v.badge.toString() else ""
        badge.visibility = if (v.badge > 0) View.VISIBLE else View.GONE
        if (r != null && v.wide) {
            resultWord.text = tr(ResultPolicy.wordKey(r)).uppercase()
            resultWord.setTextColor(resultColor(r))
            resultLabel.text = ResultPolicy.shortLabel(r.label)
            resultBox.visibility = View.VISIBLE
        } else resultBox.visibility = View.GONE
        stripe.setBackgroundColor(stripeColor())
        val state = if (r == null && v.recDisplay.kind != io.github.atuynee.musebridge.engine.RecDisplayKind.STOPPED)
            tr(v.recDisplay.labelKey) else tr("handle.glyph_${v.glyph.name.lowercase()}")
        tab.contentDescription = if (r != null) tr("handle.cd_result", state, r.label) else tr("handle.cd", state, v.badge)
        if (v.pulse && !pulseOn) startPulse()
        if (!v.canExpand && expanded) collapse()
        // Mid-drag the finger owns the position (and the width): applied on release.
        if (!touch.dragging) positionTab()
        if (expanded) buildRail()
    }

    private fun glyphOf(g: HandleGlyph): Pair<String, Int> = when (g) {
        HandleGlyph.RECORDING -> "●" to Flat.ORANGE
        HandleGlyph.REC_PAUSED -> "‖" to Flat.WARN
        HandleGlyph.PAUSED -> "‖" to Flat.WARN
        HandleGlyph.OPTIONS -> "◆" to Flat.ORANGE
        HandleGlyph.BLOCKED -> "–" to Flat.MUTE
        HandleGlyph.UNSTABLE -> "!" to Flat.RED
        HandleGlyph.IDLE -> "○" to Flat.BONE
        // Running is a hollow ring (no check until the plan has really finished).
        HandleGlyph.RESULT_RUNNING -> "◌" to Flat.ORANGE
        HandleGlyph.RESULT_EXECUTED -> "✓" to Flat.OK
        HandleGlyph.RESULT_ANSWERED -> "↩" to Flat.BONE
        HandleGlyph.RESULT_FAILED -> "✕" to Flat.RED
        // Shadow verdict: an open eye-ring in bone, never the success check or the answer arrow.
        HandleGlyph.RESULT_SHADOW -> "◎" to Flat.BONE
    }

    private fun resultColor(r: ChoiceResult): Int = glyphOf(ResultPolicy.glyph(r)).second

    private fun stripeColor(): Int = when {
        view.result != null -> resultColor(view.result!!)
        view.pulse || view.glyph == HandleGlyph.RECORDING -> Flat.ORANGE
        else -> Flat.LINE2
    }

    /** Orange stripe blinks a few times for new items. Never opens anything by itself. */
    private fun startPulse() {
        pulseOn = true
        var n = 0
        fun step() {
            if (!view.pulse || n >= 8 || expanded) {
                pulseOn = false
                stripe.setBackgroundColor(stripeColor())
                return
            }
            stripe.setBackgroundColor(if (n % 2 == 0) Flat.LINE2 else Flat.ORANGE)
            n++
            main.postDelayed({ step() }, 450)
        }
        step()
    }

    // --- touch: tap = rail, long-press = escape menu, drag = move + snap to an edge ----------------

    private val touch = HandleTouch(Flat.dpf(ctx, HandlePolicy.TAP_SLOP_DP.toFloat()))

    /** A drag is in progress: redraws must not move the tab back, and the policy hide waits for the release. */
    val dragging: Boolean get() = touch.dragging

    private fun installTouch() {
        var startY = 0
        var lastX = 0f
        val longPress = Runnable { if (touch.longPress() == HandleTouch.Out.LONG_PRESS) expand(escapeMenu = true) }
        fun endDrag(rawX: Float) {
            val (w, h) = screen()
            val (e, y) = HandleTouch.release(rawX.toInt(), w, tabLp.y, hPx, h, Flat.dp(ctx, 48), Flat.dp(ctx, HandlePolicy.BOTTOM_RESERVE_DP))
            edge = e
            yPos = y
            prefs.edit().putString("edge", edge.wire).putInt("y", yPos).apply()
            positionTab()
            // Whatever changed during the drag (result expired, option arrived) is applied now.
            HandleController.refresh()
        }
        tab.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touch.down(ev.rawX, ev.rawY)
                    startY = tabLp.y; lastX = ev.rawX
                    main.removeCallbacks(longPress)
                    main.postDelayed(longPress, 550)
                }
                MotionEvent.ACTION_MOVE -> {
                    lastX = ev.rawX
                    when (touch.move(ev.rawX, ev.rawY)) {
                        HandleTouch.Out.DRAG_START -> {
                            main.removeCallbacks(longPress)
                            collapse() // also closes a long-press menu, so its Finish is never under the finger
                        }
                        else -> Unit
                    }
                    if (touch.dragging) {
                        // Kept inside the usable area while moving: never off screen or under the gesture bar.
                        val (_, h) = screen()
                        tabLp.y = HandlePolicy.clampY((startY + touch.dy(ev.rawY)).toInt(), hPx, h, Flat.dp(ctx, 48),
                            Flat.dp(ctx, HandlePolicy.BOTTOM_RESERVE_DP), if (HandleController.imeVisible) HandleController.imeTop else null)
                        if (isShown) svc.overlays.update(tab, tabLp)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(longPress)
                    when (touch.up(ev.rawX, ev.rawY)) {
                        HandleTouch.Out.DRAG_END -> endDrag(ev.rawX)
                        HandleTouch.Out.TAP -> { tab.performClick(); onTap() }
                        else -> Unit
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPress)
                    // The system took the touch mid-drag: still snap/clamp/save at the last known x.
                    if (touch.cancel() == HandleTouch.Out.DRAG_END) endDrag(lastX)
                }
            }
            true
        }
    }

    private fun onTap() {
        if (expanded) { collapse(); return }
        if (System.currentTimeMillis() - outsideAt < 700) return // this tap already closed the rail
        // Keyboard up: never expand over it (the keyboard and Back stay with the app).
        if (!view.canExpand) return
        expand(escapeMenu = false)
    }

    private fun expand(escapeMenu: Boolean) {
        if (view.mode == HandleMode.GONE) return
        if (!view.canExpand && !escapeMenu) return
        escape = escapeMenu
        expanded = true
        lastTouch = System.currentTimeMillis()
        railOpenedAt = lastTouch
        finishArmedAt = null
        HandleController.lastExpandedAt = lastTouch
        optionIndex = 0
        buildRail()
        main.removeCallbacks(ticker)
        main.post(ticker)
    }

    fun collapse() {
        main.removeCallbacks(ticker)
        countdown = null
        rail?.let { svc.overlays.remove(it) }
        rail = null
        railLp = null
        railScroll = null
        railContent = null
        railFooter = null
        moreOpen = false
        expanded = false
        finishArmedAt = null
    }

    private val ticker = object : Runnable {
        override fun run() {
            if (!expanded) return
            val now = System.currentTimeMillis()
            if (HandlePolicy.shouldCollapse(expanded, lastTouch, now, countdown != null)) { collapse(); return }
            if (view.result != null) HandleController.holdResult()
            countdown?.let { (o, bar) ->
                if (OptionLogic.expired(o, now)) { buildRail() } else {
                    val f = OptionLogic.fractionLeft(o, now)
                    if (f != null && bar.childCount == 2) {
                        (bar.getChildAt(0).layoutParams as LinearLayout.LayoutParams).weight = f.toFloat()
                        (bar.getChildAt(1).layoutParams as LinearLayout.LayoutParams).weight = (1 - f).toFloat()
                        bar.requestLayout()
                    }
                }
            }
            main.postDelayed(this, 500)
        }
    }

    /** Root of the rail window: any touch restarts the idle timer; a touch outside collapses it. */
    private inner class RailLayout : LinearLayout(ctx) {
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
            lastTouch = System.currentTimeMillis()
            if (ev.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                // Also fires for a tap on the tab itself; remember it so that tap does not reopen the rail.
                outsideAt = lastTouch
                collapse()
                return false
            }
            return super.dispatchTouchEvent(ev)
        }
    }

    private fun compactButton(label: String, kind: Flat.Kind = Flat.Kind.NORMAL, onClick: () -> Unit): Button =
        Flat.button(ctx, label, kind) { onClick() }.apply {
            textSize = 13.5f
            minHeight = Flat.dp(ctx, 44); minimumHeight = Flat.dp(ctx, 44)
            setPadding(Flat.dp(ctx, 8), Flat.dp(ctx, 4), Flat.dp(ctx, 8), Flat.dp(ctx, 4))
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }

    private fun buildRail() {
        val i = inputs ?: return
        val (w, h) = screen()
        val col = rail ?: RailLayout().apply {
            orientation = LinearLayout.VERTICAL
            background = Trail.overlaySurface(ctx)
            setPadding(Flat.dp(ctx, 12), Flat.dp(ctx, 10), Flat.dp(ctx, 12), Flat.dp(ctx, 10))
        }
        // Built once per open rail and reused, so the scroll position survives redraws.
        if (railScroll?.parent !== col || railContent == null || railFooter?.parent !== col) {
            col.removeAllViews()
            val sc = MaxHeightScroll(ctx).apply { isFocusable = false; isVerticalScrollBarEnabled = true }
            val content = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            val footer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            sc.addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            col.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            col.addView(footer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            railScroll = sc; railContent = content; railFooter = footer
        }
        val scroll = railScroll!!
        val content = railContent!!
        val footer = railFooter!!
        content.removeAllViews()
        footer.removeAllViews()
        countdown = null

        // Header: state + app in front.
        val fgShort = HandleController.lastFg.substringAfterLast('.').ifEmpty { "—" }
        val headState = if (view.recDisplay.kind != io.github.atuynee.musebridge.engine.RecDisplayKind.STOPPED)
            tr(view.recDisplay.labelKey) else tr("handle.glyph_${view.glyph.name.lowercase()}")
        content.addView(Flat.micro(ctx, "MUSE BRIDGE · " + headState, Flat.BONE))
        content.addView(TextView(ctx).apply {
            text = if (view.mode == HandleMode.DIMMED) tr("rail.not_allowed", fgShort) else tr("rail.app", fgShort)
            setTextColor(if (view.mode == HandleMode.DIMMED) Flat.WARN else Flat.MUTE)
            textSize = 12.5f
            setPadding(0, Flat.dp(ctx, 2), 0, Flat.dp(ctx, 4))
        })
        SessionController.statusMessage.takeIf { it.isNotEmpty() }?.let { m ->
            content.addView(TextView(ctx).apply {
                text = m
                setTextColor(Flat.TEXT)
                textSize = 13f
                maxLines = 3
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, 0, 0, Flat.dp(ctx, 6))
            })
        }

        // Temporary result of the last choice (detail, earlier results, dismiss), then ready options.
        if (!escape) view.result?.let { content.addView(resultCard(it, HandleController.earlierResults(it))) }

        // Ready options first (affirmation-first), never in the escape menu.
        if (!escape) {
            val opts = OptionCenter.ready(ctx, HandleController.lastFg)
            if (opts.isNotEmpty()) content.addView(optionCard(opts))
        }

        // Actions live in the fixed footer, two per row: context tools (never cut silently: on a
        // short screen the rest sits behind "More"), then Messages + Hide, then Finish full width.
        val maxCtx = HandlePolicy.maxContextFor((h / ctx.resources.displayMetrics.density).toInt())
        val actions = HandlePolicy.railActions(i, escape, maxCtx, moreOpen)
        val hidden = HandlePolicy.overflow(i, maxCtx).size
        val rest = actions.filter { it != RailAction.FINISH }
        val groups = if (escape) listOf(rest) else listOf(rest.filter { it !in HandlePolicy.FIXED_TAIL }, rest.filter { it in HandlePolicy.FIXED_TAIL })
        groups.forEach { g ->
            g.chunked(2).forEach { pair ->
                footer.addView(Flat.row(ctx, *pair.map { a ->
                    if (a == RailAction.MORE) compactButton(tr("rail.more", hidden), Flat.Kind.QUIET) { openMore() }
                    else compactButton(actionLabel(a)) { HandleController.perform(ctx, a) }
                }.toTypedArray()))
            }
        }
        if (RailAction.FINISH in actions) {
            // Two taps (see FinishGuard): a stray tap next to the tab can never end the session.
            val armed = FinishGuard.armed(finishArmedAt, System.currentTimeMillis())
            footer.addView(compactButton(tr(if (armed) "rail.finish_confirm" else RailAction.FINISH.key), Flat.Kind.QUIET) { onFinishTap() }.apply {
                setTextColor(if (armed) Flat.WARN else Flat.BONE)
            })
        }

        val tabW = tabLp.width.takeIf { it > 0 } ?: wPx
        val lp = railLp ?: OverlayHost.params(width = minOf(w - tabW - Flat.dp(ctx, 24), Flat.dp(ctx, 300))).apply {
            flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
        }
        lp.width = minOf(w - tabW - Flat.dp(ctx, 24), Flat.dp(ctx, 300))
        val side = if (edge == Edge.LEFT) Gravity.START else Gravity.END
        lp.x = tabW + Flat.dp(ctx, 6)
        // Fit on screen: the cards scroll, the footer never leaves the screen (small/landscape screens).
        val topInset = Flat.dp(ctx, 48)
        val bottomMargin = Flat.dp(ctx, RAIL_BOTTOM_MARGIN_DP)
        val innerW = (lp.width - col.paddingLeft - col.paddingRight).coerceAtLeast(1)
        footer.measure(View.MeasureSpec.makeMeasureSpec(innerW, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val availInner = h - topInset - bottomMargin - col.paddingTop - col.paddingBottom
        scroll.maxH = (availInner - footer.measuredHeight).coerceAtLeast(Flat.dp(ctx, 40))
        col.measure(View.MeasureSpec.makeMeasureSpec(lp.width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((h - topInset - bottomMargin).coerceAtLeast(1), View.MeasureSpec.AT_MOST))
        lp.gravity = Gravity.TOP or side
        lp.y = HandlePolicy.railY(tabLp.y, hPx, col.measuredHeight, h, topInset, bottomMargin)
        if (rail == null) {
            if (svc.overlays.add(col, lp)) { rail = col; railLp = lp } else {
                expanded = false
                railScroll = null; railContent = null; railFooter = null
                BridgeHub.log("option rail could not be shown")
            }
        } else {
            svc.overlays.update(col, lp)
        }
    }

    /** "More": shows every context tool in the footer; the rail stays open (closes as usual). */
    private fun openMore() {
        moreOpen = true
        lastTouch = System.currentTimeMillis()
        buildRail()
    }

    private val finishDisarm = Runnable { finishArmedAt = null; if (expanded) buildRail() }

    private fun onFinishTap() {
        val now = System.currentTimeMillis()
        when (FinishGuard.tap(finishArmedAt, railOpenedAt, now)) {
            FinishGuard.Step.IGNORED -> Unit
            FinishGuard.Step.ARMED -> {
                finishArmedAt = now
                buildRail()
                main.removeCallbacks(finishDisarm)
                main.postDelayed(finishDisarm, FinishGuard.CONFIRM_MS + 50)
            }
            FinishGuard.Step.FINISH -> {
                finishArmedAt = null
                main.removeCallbacks(finishDisarm)
                HandleController.perform(ctx, RailAction.FINISH)
            }
        }
    }

    private fun actionLabel(a: RailAction): String = when (a) {
        RailAction.MESSAGES -> tr(a.key) + (inputs?.unread?.takeIf { it > 0 }?.let { " ($it)" } ?: "")
        else -> tr(a.key)
    }

    /**
     * What happened to the last choice: status word, one readable sentence, up to three earlier
     * results and Dismiss. Hide 5 min and Finish stay below in the rail as always.
     */
    private fun resultCard(r: ChoiceResult, earlier: List<ChoiceResult>): View {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Flat.box(ctx, Flat.SURFACE2, Flat.LINE2)
            setPadding(Flat.dp(ctx, 10), Flat.dp(ctx, 8), Flat.dp(ctx, 10), Flat.dp(ctx, 8))
            layoutParams = Flat.blockParams(ctx, 4)
        }
        card.addView(Flat.micro(ctx, glyphOf(ResultPolicy.glyph(r)).first + " " + tr("result.head") + " · " + tr(ResultPolicy.wordKey(r)), resultColor(r)))
        card.addView(TextView(ctx).apply {
            text = r.detail.ifEmpty { r.label }
            setTextColor(Flat.BONE)
            textSize = 14f
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, Flat.dp(ctx, 4), 0, Flat.dp(ctx, 2))
        })
        if (earlier.isNotEmpty()) {
            card.addView(Flat.micro(ctx, tr("result.earlier"), Flat.MUTE).apply { setPadding(0, Flat.dp(ctx, 4), 0, 0) })
            earlier.forEach { e ->
                card.addView(TextView(ctx).apply {
                    text = glyphOf(ResultPolicy.glyph(e)).first + "  " + ResultPolicy.shortLabel(e.label) + " · " + tr(ResultPolicy.wordKey(e))
                    setTextColor(Flat.MUTE)
                    textSize = 12f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
        }
        card.addView(compactButton(tr("result.dismiss"), Flat.Kind.QUIET) { OptionCenter.dismissResults(); collapse() })
        return card
    }

    /** Question, up to 3 choices, alternatives and a thin countdown bar. One option at a time. */
    private fun optionCard(opts: List<ReadyOption>): View {
        val o = opts[optionIndex % opts.size]
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = Flat.box(ctx, Flat.SURFACE2, Flat.LINE2)
            setPadding(Flat.dp(ctx, 10), Flat.dp(ctx, 8), Flat.dp(ctx, 10), Flat.dp(ctx, 8))
            layoutParams = Flat.blockParams(ctx, 4)
        }
        val src = when (o.source) { OptionSource.MUSE, OptionSource.AFFIRM -> tr("rail.src_muse"); OptionSource.LOCAL -> tr("rail.src_local") }
        val head = (if (o.urgent) tr("rail.urgent") + " · " else "") + src + (if (opts.size > 1) " · ${optionIndex % opts.size + 1}/${opts.size}" else "")
        card.addView(Flat.micro(ctx, head, if (o.urgent) Flat.ORANGE else Flat.MUTE))
        card.addView(TextView(ctx).apply {
            text = o.question
            setTextColor(Flat.BONE)
            textSize = 15f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, Flat.dp(ctx, 4), 0, Flat.dp(ctx, 2))
        })
        if (o.context.isNotEmpty()) card.addView(TextView(ctx).apply { text = o.context; setTextColor(Flat.MUTE); textSize = 12f })
        // Countdown bar (thin, orange) + seconds.
        val now = System.currentTimeMillis()
        OptionLogic.fractionLeft(o, now)?.let { f ->
            val bar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            bar.addView(View(ctx).apply { setBackgroundColor(Flat.ORANGE) }, LinearLayout.LayoutParams(0, Flat.dp(ctx, 2), f.toFloat()))
            bar.addView(View(ctx).apply { setBackgroundColor(Flat.LINE) }, LinearLayout.LayoutParams(0, Flat.dp(ctx, 2), (1 - f).toFloat()))
            card.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Flat.dp(ctx, 2)).apply { topMargin = Flat.dp(ctx, 6) })
            if ((o.expiresAt ?: 0L) - now < 10 * 60_000L) countdown = o to bar
        }
        o.choices.forEachIndexed { idx, c ->
            val label = c.label + when {
                c.holdMs > 0 -> "  · " + tr("rail.hold")
                !c.runs -> "  · " + tr("rail.answer_only")
                else -> ""
            }
            val b = compactButton(label, if (idx == 0 && c.runs) Flat.Kind.PRIMARY else Flat.Kind.NORMAL) { if (c.holdMs == 0L) choose(o, idx) }
            if (c.holdMs > 0) {
                var downAt = 0L
                b.setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { downAt = System.currentTimeMillis(); v.isPressed = true }
                        MotionEvent.ACTION_UP -> {
                            v.isPressed = false
                            if (OptionLogic.holdSatisfied(c, downAt, System.currentTimeMillis())) choose(o, idx)
                            else { OptionCenter.notes[o.id] = tr("rail.hold_hint"); buildRail() }
                        }
                        MotionEvent.ACTION_CANCEL -> v.isPressed = false
                    }
                    true
                }
            }
            card.addView(b)
        }
        OptionCenter.notes[o.id]?.let { n ->
            card.addView(TextView(ctx).apply { text = n; setTextColor(Flat.WARN); textSize = 12.5f; setPadding(0, Flat.dp(ctx, 4), 0, 0) })
        }
        val alt = mutableListOf<Pair<String, () -> Unit>>()
        alt += (if (o.source == OptionSource.LOCAL) tr("rail.dismiss") else tr("rail.not_now")) to { OptionCenter.dismiss(ctx, o.id); buildRail() }
        if (o.source == OptionSource.MUSE) alt += tr("rail.ask_muse") to { HandleController.openCompose(ctx, o.id) }
        if (opts.size > 1) alt += tr("rail.next_option") to { optionIndex++; buildRail() }
        card.addView(Flat.row(ctx, *alt.map { (l, f) -> compactButton(l, Flat.Kind.QUIET) { f() } }.toTypedArray()))
        return card
    }

    private fun choose(o: ReadyOption, idx: Int) {
        val r = OptionCenter.choose(ctx, o.id, idx)
        if (r == OptionCheck.OK) collapse() else buildRail()
    }

    companion object {
        /** Space kept free below the rail (gesture bar / navigation buttons). */
        const val RAIL_BOTTOM_MARGIN_DP = 24
    }
}

/** Scroll area of the rail: never taller than [maxH], so the action footer below it stays on screen. */
internal class MaxHeightScroll(ctx: Context) : ScrollView(ctx) {
    var maxH: Int = Int.MAX_VALUE

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = View.MeasureSpec.getMode(heightMeasureSpec)
        val size = View.MeasureSpec.getSize(heightMeasureSpec)
        val cap = if (mode == View.MeasureSpec.UNSPECIFIED) maxH else minOf(size, maxH)
        super.onMeasure(widthMeasureSpec, View.MeasureSpec.makeMeasureSpec(cap.coerceAtLeast(0), View.MeasureSpec.AT_MOST))
    }
}

/**
 * Ongoing notification while the handle stands for something: a system-level escape path that
 * works even when the overlay is hidden or misplaced (Show / Hide 5 min / Finish / Emergency stop).
 */
object HandleNotifier {
    const val CHANNEL = "handle"
    const val NOTIF_ID = 43
    const val ACTION_SHOW = "io.github.atuynee.musebridge.HANDLE_SHOW"
    const val ACTION_HIDE = "io.github.atuynee.musebridge.HANDLE_HIDE"
    const val ACTION_FINISH = "io.github.atuynee.musebridge.HANDLE_FINISH"
    const val ACTION_ESTOP = "io.github.atuynee.musebridge.HANDLE_ESTOP"
    private var lastKey: String? = null

    /** Text follows [display] exactly, so automation-paused never reads as actively recording. */
    fun update(ctx: Context, wanted: Boolean, hidden: Boolean, display: io.github.atuynee.musebridge.engine.RecDisplay) {
        val key = "$wanted|$hidden|${display.kind}|${display.automationPaused}|${I18n.lang}"
        if (key == lastKey) return
        lastKey = key
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        if (!wanted) { nm.cancel(NOTIF_ID); return }
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, tr("hn.channel"), NotificationManager.IMPORTANCE_LOW))
        }
        fun action(a: String, label: String, code: Int) = Notification.Action.Builder(null, label,
            PendingIntent.getBroadcast(ctx, code, Intent(ctx, HandleActionReceiver::class.java).setAction(a),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build()
        val open = PendingIntent.getActivity(ctx, 10, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = if (display.kind == io.github.atuynee.musebridge.engine.RecDisplayKind.RESTARTING)
            tr(display.notificationKey(hidden), RecChurn.RESUME_WINDOW_MS / 1000)
        else tr(display.notificationKey(hidden))
        val b = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_bridge)
            .setContentTitle(tr("hn.title"))
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(if (hidden) action(ACTION_SHOW, tr("hn.show"), 11) else action(ACTION_HIDE, tr("hn.hide"), 12))
            .addAction(action(ACTION_FINISH, tr("hn.finish"), 13))
            .addAction(action(ACTION_ESTOP, tr("hn.estop"), 14))
        runCatching { nm.notify(NOTIF_ID, b.build()) }
    }
}

/** Notification actions of [HandleNotifier]. Not exported: only our own PendingIntents reach it. */
class HandleActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            HandleNotifier.ACTION_SHOW -> HandleController.unhide()
            HandleNotifier.ACTION_HIDE -> HandleController.hideFor(app)
            HandleNotifier.ACTION_FINISH -> HandleController.finish(app)
            HandleNotifier.ACTION_ESTOP -> Safety.emergencyStop(app, "handle notification")
        }
    }
}
