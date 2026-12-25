package io.github.atuynee.musebridge.pkg

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.CheckBox
import android.widget.LinearLayout
import io.github.atuynee.musebridge.engine.ChecksumStatus
import io.github.atuynee.musebridge.engine.PackageArchive
import io.github.atuynee.musebridge.engine.PackageManifest
import io.github.atuynee.musebridge.engine.PackageUrls
import io.github.atuynee.musebridge.engine.ReportLevel
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.engine.uiLabel
import io.github.atuynee.musebridge.sandbox.PreviewSandboxActivity
import io.github.atuynee.musebridge.ui.Flat

/**
 * Package preview + approval. Reads a share package or an implementation (MaaFramework) package
 * from a file, folder or URL, validates it, shows everything it contains and requests, and
 * installs only after the user presses "Approve & install".
 */
class PackageImportActivity : Activity() {
    private lateinit var col: LinearLayout
    private lateinit var status: LinearLayout
    private val main = Handler(Looper.getMainLooper())
    private var parsed: ParsedPackage? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        col = Flat.screen(this, tr("title.pkg_preview"), tr("imp.subtitle"))
        status = Flat.panel(col, tr("common.status"))
        status.addView(Flat.label(this, tr("imp.reading"), mono = true))
        val uri = intent.getStringExtra(EXTRA_URI)?.let { Uri.parse(it) }
        val tree = intent.getStringExtra(EXTRA_TREE)?.let { Uri.parse(it) }
        val url = intent.getStringExtra(EXTRA_URL)
        val sha = intent.getStringExtra(EXTRA_SHA)?.trim()?.lowercase()?.ifEmpty { null }
        val app = applicationContext
        Thread {
            val result = runCatching {
                when {
                    tree != null -> {
                        val files = PackageInstaller.readTree(app, tree)
                        PackageInstaller.parse(files, "local folder", PackageArchive.aggregate(PackageArchive.fileHashes(files)),
                            fallbackName = tree.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/') ?: "Folder package")
                    }
                    uri != null -> {
                        val bytes = PackageInstaller.readUri(app, uri)
                        PackageInstaller.parse(PackageArchive.read(bytes), "local file", PackageArchive.sha256(bytes), expectedSha = sha,
                            fallbackName = displayName(app, uri))
                    }
                    url != null -> {
                        val resolved = PackageUrls.resolve(url)
                        val bytes = PackageInstaller.download(resolved)
                        PackageInstaller.parse(PackageArchive.read(bytes), PackageUrls.host(resolved), PackageArchive.sha256(bytes),
                            insecure = PackageUrls.isInsecure(resolved), expectedSha = sha,
                            fallbackName = resolved.substringAfterLast('/').substringBefore('?').removeSuffix(".zip"))
                    }
                    else -> throw IllegalArgumentException("no package source given")
                }
            }
            main.post { if (!isDestroyed) render(result) }
        }.start()
    }

    private fun render(result: Result<ParsedPackage>) {
        status.removeAllViews()
        val p = result.getOrElse {
            status.addView(Flat.status(this, false, tr("imp.cannot_use", it.message ?: it.javaClass.simpleName)))
            status.addView(Flat.button(this, tr("common.close"), Flat.Kind.QUIET) { finish() })
            return
        }
        parsed = p
        val m = p.manifest
        // Blocking reasons, verifier problems and report lines are engine diagnostics (English).
        status.addView(Flat.status(this, p.blocking.isEmpty(), if (p.blocking.isEmpty()) tr("imp.ready") else tr("imp.blocked", p.blocking.joinToString("; "))))

        val info = Flat.panel(col, tr("imp.package_panel"))
        info.addView(Flat.label(this, "${m.name}  v${m.version}", mono = true, bold = true, sizeSp = 16f))
        info.addView(Flat.label(this, buildString {
            append(tr("imp.kind", if (m.kind == PackageManifest.KIND_SHARE) tr("imp.kind_share") else tr("imp.kind_impl")) + "\n")
            append(tr("imp.author", m.author.ifBlank { "-" }) + "\n" + tr("imp.license", m.license.ifBlank { tr("imp.not_declared") }) + "\n")
            append(tr("imp.source", m.source ?: "-") + "\n" + tr("imp.read_from", p.sourceLabel) + "\n")
            append(tr("imp.manifest", if (p.declared) "musebridge.json" else tr("imp.manifest_none")))
            if (m.description.isNotBlank()) append("\n\n${m.description}")
        }, mono = true, sizeSp = 12f))

        val integ = Flat.panel(col, tr("imp.integrity_panel"))
        integ.addView(Flat.status(this, when (p.verify.status) { ChecksumStatus.VERIFIED -> true; ChecksumStatus.UNVERIFIED -> null; ChecksumStatus.MISMATCH -> false },
            tr("checksum.${p.verify.status.name}")))
        p.verify.problems.take(10).forEach { integ.addView(Flat.caption(this, "• $it")) }
        integ.addView(Flat.caption(this, tr("imp.archive_sha", p.archiveSha)))
        p.expectedShaOk?.let { integ.addView(Flat.status(this, it, if (it) tr("imp.sha_ok") else tr("imp.sha_bad"))) }
        if (p.insecureSource) integ.addView(Flat.status(this, false, tr("imp.insecure")))
        if (p.verify.undeclared.isNotEmpty()) integ.addView(Flat.caption(this, tr("imp.undeclared", p.verify.undeclared.size)))
        if (p.verify.codeFiles.isNotEmpty()) integ.addView(Flat.status(this, null, tr("imp.code_files", p.verify.codeFiles.take(5).joinToString())))
        integ.addView(Flat.caption(this, tr("imp.declarative")))

        val req = Flat.panel(col, tr("imp.caps_panel"))
        req.addView(Flat.label(this, if (m.capabilities.isEmpty()) tr("imp.none_declared") else m.capabilities.joinToString("\n") { "• ${describeCap(it)}" }, sizeSp = 13f))
        val allowBox = CheckBox(this).apply {
            text = tr("imp.allow_apps", m.apps.joinToString())
            setTextColor(Flat.INK)
            isChecked = false
        }
        if (m.apps.isNotEmpty()) req.addView(allowBox)
        else req.addView(Flat.caption(this, tr("imp.no_apps")))

        val modes = Flat.panel(col, tr("imp.modes_panel", p.modes.size))
        p.modes.forEach { mode ->
            val g = mode.graph
            val unsupported = g.report.count { it.startsWith("UNSUPPORTED") }
            modes.addView(Flat.label(this, tr("imp.mode_line", g.name, g.steps.size, g.edges.size, mode.templates.size) +
                if (unsupported > 0) tr("imp.mode_unsupported", unsupported) else "", mono = true, sizeSp = 12f))
            g.steps.take(8).forEach { s ->
                modes.addView(Flat.caption(this, "   ${s.name} — ${s.instruction.uiLabel}${s.note?.let { "  ⚠ $it" } ?: ""}"))
            }
            if (g.steps.size > 8) modes.addView(Flat.caption(this, "   " + tr("common.more", g.steps.size - 8)))
        }

        val notes = p.notes.filter { it.level != ReportLevel.INFO }
        if (notes.isNotEmpty()) {
            val rep = Flat.panel(col, tr("imp.report_panel", notes.size))
            rep.addView(Flat.label(this, notes.take(60).joinToString("\n") { it.line() } + if (notes.size > 60) "\n…" else "", mono = true, sizeSp = 11f))
        }

        val act = Flat.panel(col, tr("imp.decision_panel"))
        val install = Flat.button(this, tr("imp.approve"), Flat.Kind.PRIMARY) { install(allowBox.isChecked) }
        install.isEnabled = p.blocking.isEmpty()
        act.addView(install)
        act.addView(Flat.button(this, tr("imp.cancel"), Flat.Kind.QUIET) { finish() })
    }

    private fun install(allowApps: Boolean) {
        val p = parsed ?: return
        try {
            val out = PackageInstaller.install(this, p, allowApps)
            status.removeAllViews()
            status.addView(Flat.status(this, true, tr("imp.installed", out.storyboards.size)))
            out.storyboards.forEach { g ->
                status.addView(Flat.button(this, tr("imp.open_sandbox", g.name)) {
                    startActivity(Intent(this, PreviewSandboxActivity::class.java).putExtra(PreviewSandboxActivity.EXTRA_ID, g.id))
                })
                // Continue in the same session: adopt the installed mode and go back to the target app with the dock.
                status.addView(Flat.button(this, tr("session.use_in_session", g.name), Flat.Kind.PRIMARY) {
                    val err = io.github.atuynee.musebridge.session.SessionController.adopt(this, g.id, "package_installed")
                    if (err != null) Flat.toast(this, err) else {
                        io.github.atuynee.musebridge.session.SessionController.returnToTarget(this)
                        finish()
                    }
                })
            }
            status.addView(Flat.button(this, tr("common.done"), Flat.Kind.QUIET) { finish() })
            parsed = null
            (col.parent as? android.widget.ScrollView)?.smoothScrollTo(0, 0)
        } catch (e: Exception) {
            Flat.toast(this, tr("imp.install_failed", e.message))
        }
    }

    companion object {
        const val EXTRA_URI = "uri"
        const val EXTRA_TREE = "tree"
        const val EXTRA_URL = "url"
        const val EXTRA_SHA = "sha256"

        private val KNOWN_CAPS = setOf("gestures", "screenshot", "text_input", "launch_app", "layout", "affirm")

        fun describeCap(c: String) = if (c in KNOWN_CAPS) tr("capab.$c") else tr("capab.unknown", c)

        fun displayName(ctx: Context, uri: Uri): String = runCatching {
            ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.substringBeforeLast('.') ?: "Imported package"
    }
}
