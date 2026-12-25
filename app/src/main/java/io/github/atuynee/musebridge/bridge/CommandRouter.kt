package io.github.atuynee.musebridge.bridge

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import io.github.atuynee.musebridge.a11y.MuseAccessibilityService
import io.github.atuynee.musebridge.a11y.ScreenGrabber
import io.github.atuynee.musebridge.affirm.AffirmationOverlay
import io.github.atuynee.musebridge.engine.DaemonScreenshot
import io.github.atuynee.musebridge.engine.Msg
import io.github.atuynee.musebridge.engine.RateLimiter
import io.github.atuynee.musebridge.engine.PackageArchive
import io.github.atuynee.musebridge.engine.PackageUrls
import io.github.atuynee.musebridge.pkg.PackageInstaller
import io.github.atuynee.musebridge.pkg.PackageRegistry
import io.github.atuynee.musebridge.run.AutoRunner
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.storyboard.StoryboardStore
import kotlin.concurrent.thread

/** Handles daemon → phone messages. Called on the client's reader thread. */
class CommandRouter(ctx: Context) {
    private val app = ctx.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val settings = BridgeSettings(app)

    init {
        io.github.atuynee.musebridge.session.MessageCenter.attach(app)
        io.github.atuynee.musebridge.record.TimelineQueue.attach(app)
    }

    fun handle(msg: Msg) {
        when (msg) {
            is Msg.Ping -> BridgeHub.send(Msg.Pong(msg.id))
            is Msg.RequestState -> main.post { BridgeHub.send(stateFor(msg.id)) }
            is Msg.ActionCmd -> main.post { runPlan(msg) }
            is Msg.Affirm -> main.post { showAffirm(msg) }
            is Msg.Chat -> {
                BridgeHub.addChat(BridgeHub.ChatEntry("agent", msg.text, System.currentTimeMillis(), msg.context?.toString()))
            }
            is Msg.GraphPatch -> {
                val store = StoryboardStore(app)
                val (history, error) = store.applyPatch(msg.storyboard, msg.ops, msg.note)
                if (history != null) {
                    BridgeHub.log("graph patch applied to ${msg.storyboard}: v${history.current.version} (${msg.note})")
                    BridgeHub.send(Msg.GraphPatchResult(msg.id, "applied", history.current.version, ""))
                } else {
                    BridgeHub.log("graph patch rejected: $error")
                    BridgeHub.send(Msg.GraphPatchResult(msg.id, "rejected", 0, error ?: "unknown"))
                }
                BridgeHub.changed()
            }
            is Msg.InstallPackage -> thread(name = "mb-daemon-install") { installPackage(msg) }
            is Msg.ListModes -> BridgeHub.send(Msg.Modes(msg.id, listModes()))
            is Msg.RunMode -> main.post { runMode(msg) }
            is Msg.StopMode -> {
                val had = AutoRunner.current != null
                AutoRunner.stopCurrent("daemon stop_mode")
                BridgeHub.send(Msg.RunResult(msg.id, "", if (had) "stopping" else "idle", 0, if (had) "stop requested" else "no mode running"))
            }
            is Msg.Screenshot -> main.post { daemonScreenshot(msg) }
            is Msg.MsgSend -> io.github.atuynee.musebridge.session.MessageCenter.incoming(app, msg)
            is Msg.MsgAck -> io.github.atuynee.musebridge.session.MessageCenter.acked(app, msg.id, msg.read)
            is Msg.TimelineAck -> io.github.atuynee.musebridge.record.TimelineQueue.acked(app, msg.batchId)
            is Msg.SessionCmd -> main.post { io.github.atuynee.musebridge.session.SessionController.command(app, msg.command, msg.target, msg.storyboard) }
            is Msg.Pause -> main.post { Safety.setPaused(app, true, "daemon: ${msg.reason}", byUser = false) }
            is Msg.Resume -> main.post { Safety.setPaused(app, false, "daemon", byUser = false) }
            is Msg.Stop -> main.post { Safety.remoteStop(app, msg.reason) }
            is Msg.Challenge, is Msg.HelloOk, is Msg.AuthError -> BridgeHub.log("unexpected ${msg.type} after auth")
            else -> BridgeHub.send(Msg.Error("unsupported", "phone does not accept '${msg.type}'"))
        }
    }

    private fun stateFor(id: String): Msg {
        val svc = MuseAccessibilityService.instance
            ?: return Msg.State(id, "", null, settings.paused, false, "accessibility service is off")
        return svc.snapshotState(id)
    }

    private fun runPlan(cmd: Msg.ActionCmd) {
        val svc = MuseAccessibilityService.instance
        if (svc == null) {
            BridgeHub.send(Msg.ActionResult(cmd.plan.id, "failed", "accessibility service is off", 0))
            return
        }
        BridgeHub.log("plan ${cmd.plan.id}: ${cmd.plan.describe()}")
        svc.executor.runPlan(cmd.plan) { status, detail, executed ->
            BridgeHub.log("plan ${cmd.plan.id} → $status $detail")
            BridgeHub.send(Msg.ActionResult(cmd.plan.id, status, detail, executed))
        }
    }

    /**
     * `affirm`: with the accessibility service on it becomes a ready option on the edge handle
     * (badge/pulse only; one tap re-checks and runs the plan locally). Without it, the explicit
     * overlay panel is the fallback (needs the overlay permission).
     */
    private fun showAffirm(a: Msg.Affirm) {
        val onResult: (Int?, String?, String, String) -> Unit = { choice, label, status, detail ->
            BridgeHub.log("affirm ${a.id} → $status ${label ?: ""}")
            BridgeHub.send(Msg.AffirmResult(a.id, choice, label, status, detail))
            io.github.atuynee.musebridge.session.SessionController.note(app, "affirm_$status", tr("session.affirmed", label ?: status))
        }
        if (MuseAccessibilityService.instance != null && !settings.killSwitch) {
            io.github.atuynee.musebridge.session.OptionCenter.addAffirm(app, a, onResult)
            return
        }
        val shown = AffirmationOverlay.show(app, a, onResult)
        if (!shown) {
            BridgeHub.send(Msg.AffirmResult(a.id, null, null, "failed", "no overlay available (enable accessibility or overlay permission)"))
        }
    }

    /**
     * Daemon-requested install: fetch/decode, fully validate, then ask the user in the overlay.
     * Nothing is installed without an explicit "Install" tap; apps are never auto-allowlisted.
     */
    private fun installPackage(m: Msg.InstallPackage) {
        fun reply(status: String, detail: String, p: io.github.atuynee.musebridge.pkg.ParsedPackage? = null,
                  boards: List<Map<String, Any?>> = emptyList()) {
            BridgeHub.log("install ${m.id} → $status $detail")
            BridgeHub.send(Msg.InstallResult(m.id, status, p?.manifest?.name, p?.manifest?.version, boards,
                p?.notes?.map { it.line() }?.take(200) ?: emptyList(), detail))
        }
        val parsed = try {
            if (m.url != null) {
                val resolved = PackageUrls.resolve(m.url)
                val bytes = PackageInstaller.download(resolved)
                PackageInstaller.parse(PackageArchive.read(bytes), "daemon: " + PackageUrls.host(resolved), PackageArchive.sha256(bytes),
                    insecure = PackageUrls.isInsecure(resolved), expectedSha = m.sha256,
                    fallbackName = resolved.substringAfterLast('/').substringBefore('?').removeSuffix(".zip"))
            } else {
                val bytes = java.util.Base64.getDecoder().decode(m.dataB64 ?: "")
                PackageInstaller.parse(PackageArchive.read(bytes), "daemon: inline data", PackageArchive.sha256(bytes),
                    expectedSha = m.sha256, fallbackName = "Daemon package")
            }
        } catch (e: Exception) {
            reply("failed", "could not read package: ${e.message}")
            return
        }
        if (parsed.blocking.isNotEmpty()) {
            reply("rejected", parsed.blocking.joinToString("; "), parsed)
            return
        }
        // Approval overlay in the UI language; the package summary itself is engine output (English).
        val question = tr("router.install_q") + "\n" +
            (if (m.note.isNotBlank()) tr("router.agent_note", m.note.take(200)) + "\n" else "") +
            PackageInstaller.summary(parsed) +
            "\n" + tr("router.install_tail")
        main.post {
            val shown = AffirmationOverlay.showLocal(app, question, listOf(tr("router.install"), tr("common.cancel")), 60_000) { choice, how ->
                when (choice) {
                    0 -> thread(name = "mb-daemon-install2") {
                        try {
                            val out = PackageInstaller.install(app, parsed, allowApps = false)
                            BridgeHub.changed()
                            reply("installed", "package ${out.packageId}", parsed,
                                out.storyboards.map { mapOf("id" to it.id, "name" to it.name, "steps" to it.steps.size) })
                        } catch (e: Exception) {
                            reply("failed", "install error: ${e.message}", parsed)
                        }
                    }
                    null -> noAnswer(how).let { (st, why) -> reply(st, why, parsed) }
                    else -> reply("declined", "user declined", parsed)
                }
            }
            if (!shown) reply("failed", "no overlay available to ask the user (enable accessibility or overlay permission)", parsed)
        }
    }

    /** Result status when the approval overlay got no "yes": never treated as consent. */
    private fun noAnswer(how: String): Pair<String, String> = when (how) {
        "timeout" -> "timeout" to "no answer from the user"
        "superseded" -> "superseded" to "another question replaced this approval"
        else -> "declined" to "user ignored the question"
    }

    private fun listModes(): List<Map<String, Any?>> {
        val reg = PackageRegistry(app)
        return StoryboardStore(app).list().map { g ->
            mapOf("id" to g.id, "name" to g.name, "source" to g.source, "steps" to g.steps.size,
                "package" to reg.findByStoryboard(g.id)?.name,
                "unsupported" to g.steps.count { it.note?.startsWith("UNSUPPORTED") == true })
        }
    }

    private fun screenshotGates(svc: MuseAccessibilityService?): DaemonScreenshot.Gates = DaemonScreenshot.Gates(
        userAllowed = settings.daemonScreenshots,
        killSwitch = settings.killSwitch,
        paused = settings.paused,
        accessibility = svc != null,
        supported = ScreenGrabber.supported,
        foregroundAllowed = svc != null && settings.isPackageAllowed(svc.foregroundPackage(), app.packageName),
        passwordOnScreen = svc == null || svc.passwordFieldOnScreen()
    )

    /**
     * Daemon `screenshot`: one downscaled JPEG, only when every gate holds (user toggle, no kill
     * switch, not paused, accessibility on, Android 11+, allowlisted foreground app, no password
     * field) and at most once per second. Gates are checked again after the capture, so a screen
     * that changed in between (other app, password field appeared) is discarded, not sent.
     */
    private fun daemonScreenshot(m: Msg.Screenshot) {
        val svc = MuseAccessibilityService.instance
        val pkg = svc?.foregroundPackage() ?: ""
        fun reply(status: String, detail: String) {
            BridgeHub.log("daemon screenshot ${m.id} → $status $detail")
            BridgeHub.send(Msg.ScreenshotResult(m.id, status, detail, pkg))
        }
        DaemonScreenshot.refusal(screenshotGates(svc), ScreenGrabber.FALLBACK_MESSAGE)?.let { (code, why) ->
            return reply("refused", "$code: $why")
        }
        val now = System.currentTimeMillis()
        if (!shotLimiter.tryAcquire(now)) {
            return reply("refused", "rate_limited: at most one daemon screenshot per second (retry in ${shotLimiter.waitMs(now)}ms)")
        }
        ScreenGrabber.capture(svc!!) { bmp, err ->
            if (bmp == null) return@capture reply("failed", err ?: "screenshot failed")
            val now2 = MuseAccessibilityService.instance
            val pkg2 = now2?.foregroundPackage() ?: ""
            val again = DaemonScreenshot.refusal(screenshotGates(now2), ScreenGrabber.FALLBACK_MESSAGE)
                ?: if (pkg2 != pkg) "changed" to "foreground app changed during capture" else null
            if (again != null) {
                bmp.recycle()
                return@capture reply("refused", "${again.first}: ${again.second} (captured frame discarded)")
            }
            thread(name = "mb-daemon-shot") {
                try {
                    val (w, h) = DaemonScreenshot.scaledSize(bmp.width, bmp.height, m.maxWidth)
                    val scaled = if (w == bmp.width) bmp else Bitmap.createScaledBitmap(bmp, w, h, true)
                    val out = java.io.ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, DaemonScreenshot.JPEG_QUALITY, out)
                    if (scaled !== bmp) scaled.recycle()
                    bmp.recycle()
                    val b64 = java.util.Base64.getEncoder().encodeToString(out.toByteArray())
                    BridgeHub.log("daemon screenshot ${m.id} sent: ${w}x$h, ${out.size() / 1024} KB of $pkg")
                    BridgeHub.send(Msg.ScreenshotResult(m.id, "ok", "", pkg, "jpeg", w, h, b64))
                } catch (e: Exception) {
                    reply("failed", "encode error: ${e.message}")
                }
            }
        }
    }

    /** Daemon-requested run: always confirmed by the user in the overlay first. */
    private fun runMode(m: Msg.RunMode) {
        val svc = MuseAccessibilityService.instance
        if (svc == null) {
            BridgeHub.send(Msg.RunResult(m.id, m.storyboard, "failed", 0, "accessibility service is off")); return
        }
        val g = StoryboardStore(app).load(m.storyboard)?.graph
        if (g == null) {
            BridgeHub.send(Msg.RunResult(m.id, m.storyboard, "failed", 0, "no such mode")); return
        }
        if (settings.paused) {
            BridgeHub.send(Msg.RunResult(m.id, m.storyboard, "paused", 0, "automation is paused")); return
        }
        val unsupported = g.steps.count { it.note?.startsWith("UNSUPPORTED") == true }
        // Approval overlay: user-facing, so in the UI language (replies to the daemon stay English).
        val q = tr("router.run_q", g.name, g.steps.size, m.maxSteps) +
            (if (unsupported > 0) "\n" + tr("sbx.auto_unsupported", unsupported) else "") +
            "\n" + tr("router.run_tail")
        val shown = AffirmationOverlay.showLocal(app, q, listOf(tr("sbx.run"), tr("common.cancel")), 45_000) { choice, how ->
            if (choice != 0) {
                val (st, why) = if (choice == null) noAnswer(how) else "declined" to "user declined"
                BridgeHub.send(Msg.RunResult(m.id, m.storyboard, st, 0, "$why; nothing ran"))
                return@showLocal
            }
            AutoRunner(svc, m.storyboard, m.maxSteps, onProgress = { BridgeHub.log("mode ${g.name}: $it") }) { status, steps, detail, _ ->
                BridgeHub.send(Msg.RunResult(m.id, m.storyboard, status, steps, detail))
            }.start()
        }
        if (!shown) BridgeHub.send(Msg.RunResult(m.id, m.storyboard, "failed", 0, "no overlay available to ask the user"))
    }

    companion object {
        /** Shared across router instances (one per bridge service start). */
        private val shotLimiter = RateLimiter(DaemonScreenshot.MIN_INTERVAL_MS)
    }
}
