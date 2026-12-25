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
        col = Flat.screen(this, "Package preview", "review before anything is installed")
        status = Flat.panel(col, "Status")
        status.addView(Flat.label(this, "Reading package…", mono = true))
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
            status.addView(Flat.status(this, false, "Cannot use this package: ${it.message ?: it.javaClass.simpleName}"))
            status.addView(Flat.button(this, "Close", Flat.Kind.QUIET) { finish() })
            return
        }
        parsed = p
        val m = p.manifest
        status.addView(Flat.status(this, p.blocking.isEmpty(), if (p.blocking.isEmpty()) "Ready to install after your approval" else "Blocked: ${p.blocking.joinToString("; ")}"))

        val info = Flat.panel(col, "Package")
        info.addView(Flat.label(this, "${m.name}  v${m.version}", mono = true, bold = true, sizeSp = 16f))
        info.addView(Flat.label(this, buildString {
            append("kind: ${if (m.kind == PackageManifest.KIND_SHARE) "shared mode" else "implementation package (MaaFramework pipeline)"}\n")
            append("author: ${m.author.ifBlank { "-" }}\nlicense: ${m.license.ifBlank { "not declared" }}\n")
            append("source: ${m.source ?: "-"}\nread from: ${p.sourceLabel}\n")
            append("manifest: ${if (p.declared) "musebridge.json" else "none (plain MaaFramework resource)"}")
            if (m.description.isNotBlank()) append("\n\n${m.description}")
        }, mono = true, sizeSp = 12f))

        val integ = Flat.panel(col, "Integrity")
        integ.addView(Flat.status(this, when (p.verify.status) { ChecksumStatus.VERIFIED -> true; ChecksumStatus.UNVERIFIED -> null; ChecksumStatus.MISMATCH -> false }, p.verify.status.label))
        p.verify.problems.take(10).forEach { integ.addView(Flat.caption(this, "• $it")) }
        integ.addView(Flat.caption(this, "archive SHA-256: ${p.archiveSha}"))
        p.expectedShaOk?.let { integ.addView(Flat.status(this, it, if (it) "matches the expected SHA-256" else "does NOT match the expected SHA-256")) }
        if (p.insecureSource) integ.addView(Flat.status(this, false, "downloaded over unencrypted http — only trust this on your own network"))
        if (p.verify.undeclared.isNotEmpty()) integ.addView(Flat.caption(this, "${p.verify.undeclared.size} undeclared file(s) present (not covered by the checksum)"))
        if (p.verify.codeFiles.isNotEmpty()) integ.addView(Flat.status(this, null, "code-like files are ignored and never executed: ${p.verify.codeFiles.take(5).joinToString()}"))
        integ.addView(Flat.caption(this, "Packages are declarative: only JSON and images are read. Nothing in a package is ever executed."))

        val req = Flat.panel(col, "Requested permissions / capabilities")
        req.addView(Flat.label(this, if (m.capabilities.isEmpty()) "(none declared)" else m.capabilities.joinToString("\n") { "• ${describeCap(it)}" }, sizeSp = 13f))
        val allowBox = CheckBox(this).apply {
            text = "Also add these apps to the allowlist: ${m.apps.joinToString()}"
            setTextColor(Flat.INK)
            isChecked = false
        }
        if (m.apps.isNotEmpty()) req.addView(allowBox)
        else req.addView(Flat.caption(this, "No target apps declared. Modes only act on apps you have allowlisted yourself."))

        val modes = Flat.panel(col, "Modes to install (${p.modes.size})")
        p.modes.forEach { mode ->
            val g = mode.graph
            val unsupported = g.report.count { it.startsWith("UNSUPPORTED") }
            modes.addView(Flat.label(this, "▸ ${g.name}: ${g.steps.size} steps, ${g.edges.size} edges, ${mode.templates.size} templates" +
                if (unsupported > 0) ", $unsupported unsupported" else "", mono = true, sizeSp = 12f))
            g.steps.take(8).forEach { s ->
                modes.addView(Flat.caption(this, "   ${s.name} — ${s.instruction.label}${s.note?.let { "  ⚠ $it" } ?: ""}"))
            }
            if (g.steps.size > 8) modes.addView(Flat.caption(this, "   … ${g.steps.size - 8} more"))
        }

        val notes = p.notes.filter { it.level != ReportLevel.INFO }
        if (notes.isNotEmpty()) {
            val rep = Flat.panel(col, "Import report (${notes.size})")
            rep.addView(Flat.label(this, notes.take(60).joinToString("\n") { it.line() } + if (notes.size > 60) "\n…" else "", mono = true, sizeSp = 11f))
        }

        val act = Flat.panel(col, "Decision")
        val install = Flat.button(this, "Approve & install", Flat.Kind.PRIMARY) { install(allowBox.isChecked) }
        install.isEnabled = p.blocking.isEmpty()
        act.addView(install)
        act.addView(Flat.button(this, "Cancel (install nothing)", Flat.Kind.QUIET) { finish() })
    }

    private fun install(allowApps: Boolean) {
        val p = parsed ?: return
        try {
            val out = PackageInstaller.install(this, p, allowApps)
            status.removeAllViews()
            status.addView(Flat.status(this, true, "Installed ${out.storyboards.size} mode(s)."))
            out.storyboards.forEach { g ->
                status.addView(Flat.button(this, "Open ${g.name} in sandbox") {
                    startActivity(Intent(this, PreviewSandboxActivity::class.java).putExtra(PreviewSandboxActivity.EXTRA_ID, g.id))
                })
            }
            status.addView(Flat.button(this, "Done", Flat.Kind.QUIET) { finish() })
            parsed = null
            (col.parent as? android.widget.ScrollView)?.smoothScrollTo(0, 0)
        } catch (e: Exception) {
            Flat.toast(this, "Install failed: ${e.message}")
        }
    }

    companion object {
        const val EXTRA_URI = "uri"
        const val EXTRA_TREE = "tree"
        const val EXTRA_URL = "url"
        const val EXTRA_SHA = "sha256"

        fun describeCap(c: String) = when (c) {
            "gestures" -> "gestures — tap/swipe/hold in allowlisted apps"
            "screenshot" -> "screenshot — keyframe matching on the live screen"
            "text_input" -> "text_input — type text into fields"
            "launch_app" -> "launch_app — start allowlisted apps"
            "layout" -> "layout — read the accessibility tree of allowlisted apps"
            "affirm" -> "affirm — ask you questions in the overlay"
            else -> "$c — unknown, ignored"
        }

        fun displayName(ctx: Context, uri: Uri): String = runCatching {
            ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()?.substringBeforeLast('.') ?: "Imported package"
    }
}
