package io.github.atuynee.musebridge.a11y

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.graphics.Point
import android.os.Build
import android.provider.Settings
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.bridge.BridgeSettings
import io.github.atuynee.musebridge.engine.Msg
import io.github.atuynee.musebridge.teach.TeachSession

/**
 * The native layout channel and the gesture hands of Muse Bridge.
 *
 * Privacy model: layout is only serialized for allowlisted packages, never while paused, and
 * password field contents are never read (see [TreeSerializer]). Our own app is never automated.
 */
class MuseAccessibilityService : AccessibilityService() {
    lateinit var executor: GestureExecutor
        private set
    lateinit var overlays: OverlayHost
        private set
    private lateinit var settings: BridgeSettings

    @Volatile var currentPackage: String = ""
        private set

    /** Active teach-mode session, if any (owned by this service so its overlay can live here). */
    var teach: TeachSession? = null

    @Volatile private var shutDown = false

    override fun onCreate() {
        super.onCreate()
        A11yDiag.init(this)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        A11yDiag.init(this)
        // The system may deliver a second connect for the same live binding: nothing changed,
        // so neither the generation nor the overlays move (only a real unbind → rebind counts).
        if (instance === this && !shutDown) {
            BridgeHub.log("accessibility service connect repeated for the same binding (generation $generation kept)")
            A11yDiag.record(io.github.atuynee.musebridge.engine.DiagKind.CONNECT_REPEAT)
            return
        }
        shutDown = false
        // Settings, executor and overlay host belong to this instance: create them once and reuse
        // them after an unbind → rebind (shutdown already cancelled gestures and removed windows).
        if (!::settings.isInitialized) settings = BridgeSettings(this)
        settings.applyLanguage() // overlays may appear before any screen has loaded the setting
        if (!::executor.isInitialized) executor = GestureExecutor(this)
        if (!::overlays.isInitialized) overlays = OverlayHost(this)
        instance = this
        generation++
        connectedAt = System.currentTimeMillis()
        BridgeHub.log("accessibility service connected (generation $generation)")
        val s = A11yDiag.settingsSnapshot(this)
        A11yDiag.record(io.github.atuynee.musebridge.engine.DiagKind.CONNECT,
            (if (lastDisconnectedAt > 0) "gap=${connectedAt - lastDisconnectedAt}ms " else "first ") +
                "listed=${if (s.first) 1 else 0} others=${s.third} rec=${io.github.atuynee.musebridge.record.TimelineRecorder.state.wire}")
        // A reconnect always builds a fresh, collapsed handle (never a duplicate).
        HandleController.onServiceConnected(this)
        // A recording paused by a short restart resumes here if every gate still holds.
        runCatching { io.github.atuynee.musebridge.record.TimelineRecorder.onServiceBack(this) }
            .onFailure { A11yDiag.exception("rec_back", it) }
        if (io.github.atuynee.musebridge.session.SessionController.state(this).active) {
            io.github.atuynee.musebridge.session.SessionController.say(this, io.github.atuynee.musebridge.engine.tr("session.restored"))
        }
        BridgeHub.changed()
        // Daemon sees accessibility, a11y_generation and a11y_restarting change without polling
        // (once per real connect; dropped silently when the bridge is not connected).
        BridgeHub.send(io.github.atuynee.musebridge.bridge.Safety.statusMsg(this))
    }

    /**
     * Recording event types are declared statically in accessibility_service_config.xml and
     * filtered in [onAccessibilityEvent] (ignored unless recording; field contents never read).
     * Mutating serviceInfo at record start/stop made some ROMs (MIUI) unbind/rebind the whole
     * service, which churned the handle and made the UI flap between running and not running.
     */
    fun setRecordingEvents(on: Boolean) {
        // Intentionally no serviceInfo mutation: see above.
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        // An exception here would crash the whole process (and with it the binding): keep the
        // service alive and leave one rate-limited line in the diagnosis instead.
        try {
            handleEvent(event)
        } catch (e: Exception) {
            A11yDiag.exception("a11y_event", e)
        }
    }

    private fun handleEvent(event: AccessibilityEvent) {
        if (io.github.atuynee.musebridge.record.TimelineRecorder.state != io.github.atuynee.musebridge.engine.RecState.OFF) {
            runCatching { io.github.atuynee.musebridge.record.TimelineRecorder.onEvent(this, event) }
                .onFailure { A11yDiag.exception("rec_event", it) }
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
            HandleController.onWindowsChanged(this)
            return
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString() ?: return
            if (pkg == currentPackage) return
            currentPackage = pkg
            HandleController.onForeground(this, pkg)
            if (pkg != packageName && pkg != "com.android.systemui") {
                synchronized(recentPackages) {
                    recentPackages.remove(pkg)
                    recentPackages.add(pkg)
                    while (recentPackages.size > 30) recentPackages.remove(recentPackages.first())
                }
            }
            if (!settings.paused && settings.isPackageAllowed(pkg, packageName)) {
                BridgeHub.send(Msg.Event("window_changed", mapOf("package" to pkg, "class" to event.className?.toString())))
            }
        }
    }

    override fun onInterrupt() {
        if (::executor.isInitialized) executor.cancelAll()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        shutdown("unbind")
        // Ask for onRebind if the system binds again, instead of a destroy/recreate cycle.
        return true
    }

    /**
     * The system follows a rebind with its own init → [onServiceConnected]; calling it here as
     * well connected twice (double generation, overlays rebuilt over the user).
     */
    override fun onRebind(intent: android.content.Intent?) {
        super.onRebind(intent)
        BridgeHub.log("accessibility service rebind requested")
        A11yDiag.record(io.github.atuynee.musebridge.engine.DiagKind.REBIND)
    }

    override fun onDestroy() {
        val first = !shutDown
        shutdown("destroy")
        // Destroy after an unbind is the normal end of this instance; alone it is worth its own line.
        A11yDiag.record(io.github.atuynee.musebridge.engine.DiagKind.DESTROY, if (first) "without_unbind" else "after_unbind")
        super.onDestroy()
    }

    private fun shutdown(via: String) {
        if (shutDown) return // onUnbind and onDestroy both arrive; tear down exactly once
        shutDown = true
        if (instance === this) instance = null
        lastDisconnectedAt = System.currentTimeMillis()
        val cause = A11yDiag.causeNow(applicationContext)
        val s = A11yDiag.settingsSnapshot(applicationContext)
        A11yDiag.record(io.github.atuynee.musebridge.engine.DiagKind.UNBIND,
            "cause=${cause.wire} via=$via listed=${if (s.first) 1 else 0} flag=${if (s.second) 1 else 0} others=${s.third} " +
                "bound_s=${if (connectedAt > 0) (lastDisconnectedAt - connectedAt) / 1000 else -1} " +
                "rec=${io.github.atuynee.musebridge.record.TimelineRecorder.state.wire} overlays=${if (::overlays.isInitialized) overlays.count() else 0}")
        if (::executor.isInitialized) executor.cancelAll()
        teach?.stop()
        teach = null
        // Recording needs this service. A short restart while still enabled pauses it (gap
        // "accessibility_restarting") and it resumes on reconnect; turned off / kill switch stops it.
        runCatching { io.github.atuynee.musebridge.record.TimelineRecorder.onServiceGone(applicationContext, s.first && s.second) }
            .onFailure { A11yDiag.exception("rec_gone", it) }
        // An open shadow panel dies with this binding: close it without inventing a result.
        io.github.atuynee.musebridge.sandbox.ShadowMode.onServiceGone(this)
        HandleController.onServiceGone(this)
        if (::overlays.isInitialized) overlays.removeAll()
        BridgeHub.log("accessibility service disconnected (${cause.wire})")
        BridgeHub.changed()
        // accessibility=false, a11y_restarting=true for the grace period (once per shutdown).
        BridgeHub.send(io.github.atuynee.musebridge.bridge.Safety.statusMsg(applicationContext))
    }

    fun foregroundPackage(): String = rootInActiveWindow?.packageName?.toString() ?: currentPackage

    /** Real screen size in pixels (gesture and screenshot coordinate space). */
    fun screenSize(): Pair<Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        return if (Build.VERSION.SDK_INT >= 30) {
            val b = wm.maximumWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val p = Point()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealSize(p)
            p.x to p.y
        }
    }

    /**
     * Layout snapshot for the daemon. Refused (tree = null, with a note) when paused or when the
     * foreground app is not allowlisted.
     */
    fun snapshotState(id: String): Msg.State {
        A11yDiag.record(io.github.atuynee.musebridge.engine.DiagKind.ACTION, "daemon_snapshot")
        val root = rootInActiveWindow
        val pkg = root?.packageName?.toString() ?: currentPackage
        if (settings.paused) return Msg.State(id, pkg, null, true, false, "paused")
        if (!settings.isPackageAllowed(pkg, packageName)) {
            return Msg.State(id, pkg, null, false, false, "package not on allowlist")
        }
        if (root == null) return Msg.State(id, pkg, null, false, true, "no active window")
        val (w, h) = screenSize()
        val r = TreeSerializer.serialize(root, w, h)
        return Msg.State(id, pkg, r.tree, false, true, if (r.truncated) "truncated at ${TreeSerializer.MAX_NODES} nodes" else null)
    }

    /**
     * True when a password field may be on screen: in the active window or any other window the
     * service can see. Without an active window it cannot be ruled out, so that counts as true.
     */
    fun passwordFieldOnScreen(): Boolean {
        val root = rootInActiveWindow ?: return true
        if (TreeSerializer.hasPasswordField(root)) return true
        val others = try { windows } catch (e: Exception) { emptyList() }
        return others.any { w -> w.root?.let { TreeSerializer.hasPasswordField(it) } == true }
    }

    /** Local snapshot for the on-device Layout viewer (user-initiated, never sent automatically). */
    fun snapshotLocal(): TreeSerializer.Result? {
        val root = rootInActiveWindow ?: return null
        val (w, h) = screenSize()
        return TreeSerializer.serialize(root, w, h)
    }

    companion object {
        @Volatile var instance: MuseAccessibilityService? = null
            private set

        /** Connect count this process; a jump means the system rebound the service. */
        @Volatile var generation: Int = 0
            private set
        @Volatile var connectedAt: Long = 0
            private set
        @Volatile var lastDisconnectedAt: Long = 0
            private set

        /**
         * Enabled in settings, instance momentarily null, but disconnected only just now:
         * the system is almost certainly rebinding it, so the UI must not call it blocked yet.
         */
        fun restarting(now: Long = System.currentTimeMillis()): Boolean =
            instance == null && lastDisconnectedAt > 0 && now - lastDisconnectedAt < RESTART_GRACE_MS

        const val RESTART_GRACE_MS = 15_000L

        /** Packages seen in the foreground recently (for the allowlist picker). */
        val recentPackages = LinkedHashSet<String>()

        /**
         * Deliberate turn-off by the emergency stop: the following unbind is attributed to it in
         * the diagnosis ([DisconnectCause.DISABLE_SELF]) instead of looking like churn.
         */
        fun disableSelfForEmergency() {
            val svc = instance ?: return
            A11yDiag.markDisableSelf()
            svc.disableSelf()
        }

        fun isEnabledInSettings(ctx: Context): Boolean {
            val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
            val me = ComponentName(ctx, MuseAccessibilityService::class.java)
            return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
        }
    }
}
