package io.github.atuynee.musebridge.bridge

import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.ScreenGrabber
import io.github.atuynee.musebridge.affirm.AffirmationOverlay
import io.github.atuynee.musebridge.engine.Msg

/** Pause, kill switch and the bridge start/stop helpers. */
object Safety {
    fun startBridge(ctx: Context): String? {
        val s = BridgeSettings(ctx)
        if (!s.isConfigured) return when (s.tokenState()) {
            io.github.atuynee.musebridge.engine.TokenState.NEEDS_REENTRY,
            io.github.atuynee.musebridge.engine.TokenState.KEYSTORE_UNAVAILABLE ->
                io.github.atuynee.musebridge.engine.tr("safety.token_unreadable")
            else -> io.github.atuynee.musebridge.engine.tr("safety.need_config")
        }
        s.bridgeEnabled = true
        val i = Intent(ctx, BridgeService::class.java)
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        return null
    }

    fun stopBridge(ctx: Context) {
        BridgeSettings(ctx).bridgeEnabled = false
        ctx.stopService(Intent(ctx, BridgeService::class.java))
    }

    /**
     * [byUser]: only a resume on the phone itself clears the (persisted) kill switch flag set by
     * the emergency stop, never a daemon `resume`. The flag gates daemon screenshots.
     */
    fun setPaused(ctx: Context, paused: Boolean, reason: String, byUser: Boolean = true) {
        val s = BridgeSettings(ctx)
        s.paused = paused
        if (!paused && byUser) s.killSwitch = false
        if (paused) {
            MuseAccessibilityService.instance?.executor?.cancelAll()
            io.github.atuynee.musebridge.run.AutoRunner.stopCurrent("paused")
        }
        io.github.atuynee.musebridge.record.TimelineRecorder.envChanged()
        io.github.atuynee.musebridge.a11y.HandleController.refresh()
        BridgeHub.log(if (paused) "automation PAUSED ($reason)" else "automation resumed ($reason)")
        BridgeHub.send(statusMsg(ctx))
    }

    /**
     * Emergency stop / kill switch: pause, cancel every pending gesture and plan, remove all
     * overlays, stop the bridge service and turn the accessibility service off. The user has to
     * re-enable the accessibility service manually afterwards — that is deliberate.
     */
    fun emergencyStop(ctx: Context, reason: String) {
        val s = BridgeSettings(ctx)
        s.killSwitch = true
        s.paused = true
        s.daemonScreenshots = false
        AffirmationOverlay.dismiss()
        io.github.atuynee.musebridge.session.OptionCenter.dismissAll()
        io.github.atuynee.musebridge.record.TimelineRecorder.stop(ctx, "emergency stop")
        io.github.atuynee.musebridge.run.AutoRunner.stopCurrent("emergency stop")
        io.github.atuynee.musebridge.a11y.HandleController.destroy()
        MuseAccessibilityService.instance?.let { svc ->
            svc.executor.cancelAll()
            svc.overlays.removeAll()
        }
        BridgeHub.send(Msg.Event("emergency_stop", mapOf("reason" to reason)))
        stopBridge(ctx)
        BridgeHub.log("EMERGENCY STOP ($reason)")
        MuseAccessibilityService.disableSelfForEmergency()
    }

    /** Daemon-requested stop: pause and disconnect, but leave the accessibility service on. */
    fun remoteStop(ctx: Context, reason: String) {
        BridgeSettings(ctx).paused = true
        AffirmationOverlay.dismiss()
        io.github.atuynee.musebridge.run.AutoRunner.stopCurrent("stopped by daemon")
        MuseAccessibilityService.instance?.executor?.cancelAll()
        io.github.atuynee.musebridge.record.TimelineRecorder.envChanged()
        io.github.atuynee.musebridge.a11y.HandleController.refresh()
        BridgeHub.log("stopped by daemon ($reason)")
        stopBridge(ctx)
    }

    fun statusMsg(ctx: Context): Msg.Status {
        val s = BridgeSettings(ctx)
        return Msg.Status(
            paused = s.paused,
            accessibility = MuseAccessibilityService.instance != null,
            overlay = Settings.canDrawOverlays(ctx),
            allowlist = if (s.allowAll) -1 else s.allowlist.size,
            screenshots = ScreenGrabber.supported && MuseAccessibilityService.instance != null,
            daemonScreenshots = s.daemonScreenshots,
            a11yGeneration = MuseAccessibilityService.generation,
            // Same rule as the home screen: only "restarting" while still enabled in settings.
            a11yRestarting = MuseAccessibilityService.restarting() && MuseAccessibilityService.isEnabledInSettings(ctx),
            // Churn diagnosis: transitions, causes, counters; no screen data, no other packages.
            a11yDiag = runCatching { io.github.atuynee.musebridge.a11y.A11yDiag.summary(ctx) }.getOrNull(),
            recording = io.github.atuynee.musebridge.record.TimelineRecorder.state.wire,
            recordingReason = io.github.atuynee.musebridge.record.TimelineRecorder.display(ctx).wireReason
        )
    }

    /** Dashboard toggle "Allow daemon screenshots" (user only; the daemon cannot change it). */
    fun setDaemonScreenshots(ctx: Context, allowed: Boolean) {
        BridgeSettings(ctx).daemonScreenshots = allowed
        BridgeHub.log(if (allowed) "daemon screenshots ALLOWED by the user" else "daemon screenshots off")
        BridgeHub.send(statusMsg(ctx))
    }
}
