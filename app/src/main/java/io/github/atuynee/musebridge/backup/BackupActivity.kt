package io.github.atuynee.musebridge.backup

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.CheckBox
import android.widget.LinearLayout
import io.github.atuynee.musebridge.ui.Flat
import java.text.DateFormat
import java.util.Date
import kotlin.concurrent.thread

/**
 * Backup / Restore. Export writes one versioned zip through the storage access framework; restore
 * reads it, validates format + every checksum in memory, shows a preview, and only then asks Merge
 * or Replace. The pairing token is excluded unless the user ticks the box and sets a passphrase.
 */
class BackupActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private var pendingExport: ByteArray? = null
    private lateinit var preview: LinearLayout
    private lateinit var status: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = Flat.screen(this, "Backup / Restore", "one file · checksummed · token excluded by default")

        val ex = Flat.panel(col, "Export backup")
        ex.addView(Flat.label(this, "Saves settings, allowlist, every storyboard (keyframe, teach and installed modes) with templates, frames and version history, plus the installed-package list.", sizeSp = 13f))
        val withToken = CheckBox(this).apply { text = "Include pairing token (encrypted with a passphrase)" }
        val pass1 = Flat.field(this, "passphrase (min 8 chars)", password = true)
        val pass2 = Flat.field(this, "repeat passphrase", password = true)
        ex.addView(withToken)
        ex.addView(pass1)
        ex.addView(pass2)
        ex.addView(Flat.caption(this, "Without the box ticked the token is never written. With it, the token is sealed with AES-256-GCM using a key derived from your passphrase (PBKDF2, 120k rounds). Lose the passphrase and the token cannot be recovered — just pair again."))
        ex.addView(Flat.button(this, "Export backup…", Flat.Kind.PRIMARY) {
            val inc = withToken.isChecked
            val p = pass1.text.toString()
            if (inc && (p.length < 8 || p != pass2.text.toString())) {
                Flat.toast(this, "Passphrases must match and be at least 8 characters"); return@button
            }
            setStatus(null, "Building backup…")
            thread(name = "mb-backup") {
                try {
                    val bytes = BackupManager.export(this, inc, if (inc) p else null)
                    main.post {
                        pendingExport = bytes
                        setStatus(null, "Backup ready (${bytes.size / 1024} KB). Choose where to save it.")
                        @Suppress("DEPRECATION")
                        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("application/zip").putExtra(Intent.EXTRA_TITLE, "musebridge-backup-${stamp()}.zip"), REQ_SAVE)
                    }
                } catch (e: Exception) {
                    main.post { setStatus(false, "Export failed: ${e.message}") }
                }
            }
        })

        val re = Flat.panel(col, "Restore backup")
        re.addView(Flat.label(this, "Pick a backup file. Nothing is changed until you have seen the preview and chosen Merge or Replace.", sizeSp = 13f))
        re.addView(Flat.button(this, "Choose backup file…") {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_OPEN)
        })
        status = Flat.panel(col, "Status")
        status.addView(Flat.caption(this, "Idle."))
        preview = Flat.panel(col, "Restore preview")
        preview.addView(Flat.caption(this, "No backup loaded."))
    }

    private fun stamp(): String = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(Date())

    private fun setStatus(ok: Boolean?, text: String) {
        status.removeAllViews()
        status.addView(Flat.status(this, ok, text))
    }

    private fun load(uri: Uri) {
        setStatus(null, "Reading and validating…")
        preview.removeAllViews()
        thread(name = "mb-restore-parse") {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalArgumentException("cannot open file")
                val parsed = BackupManager.parse(bytes)
                main.post { showPreview(parsed) }
            } catch (e: Exception) {
                main.post {
                    setStatus(false, "Rejected: ${e.message}")
                    preview.addView(Flat.caption(this, "Nothing was changed."))
                }
            }
        }
    }

    private fun showPreview(p: BackupManager.Parsed) {
        setStatus(true, "Format and all checksums verified (${p.files.size} files).")
        preview.removeAllViews()
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        val m = p.manifest
        preview.addView(Flat.label(this, "${m.name} · app ${m.version}", bold = true))
        preview.addView(Flat.caption(this, "created ${if (m.createdMs > 0) fmt.format(Date(m.createdMs)) else "unknown"} · checksum ${m.checksum?.take(16)}…"))
        val allow = (p.settings["allowlist"] as? List<*>)?.size ?: 0
        preview.addView(Flat.label(this,
            "Storyboards: ${p.boards.size}\nInstalled packages: ${p.packages.size}\nAllowlist entries: $allow\n" +
                "Daemon host: ${p.settings["host"] ?: "—"}:${p.settings["port"] ?: "—"}\n" +
                "Pairing token: ${if (p.hasToken) "included (encrypted)" else "not included"}", mono = true, sizeSp = 13f))
        BackupManager.warnings(this, p).forEach { preview.addView(Flat.status(this, false, it)) }
        p.boards.sortedBy { it.name }.forEach { b ->
            preview.addView(Flat.caption(this, "• ${b.name} [${b.source}] — ${b.steps} steps, ${b.versions} versions"))
        }
        val pass = Flat.field(this, "token passphrase (leave empty to skip the token)", password = true)
        if (p.hasToken) preview.addView(pass)
        preview.addView(Flat.divider(this))
        preview.addView(Flat.caption(this, "Merge keeps your current data, adds storyboards from the backup (newer copy wins on the same id) and unions the allowlist. Replace makes storyboards, settings and package list exactly the backup's."))
        preview.addView(Flat.row(this,
            Flat.button(this, "Merge", Flat.Kind.PRIMARY) { run(p, false, pass.text.toString()) },
            Flat.button(this, "Replace…", Flat.Kind.DANGER) {
                AlertDialog.Builder(this).setTitle("Replace all data?")
                    .setMessage("Every current storyboard, its history and your settings will be replaced by the backup's contents. This cannot be undone (export a backup first if unsure).")
                    .setPositiveButton("Replace") { _, _ -> run(p, true, pass.text.toString()) }
                    .setNegativeButton("Cancel", null).show()
            }
        ))
    }

    private fun run(p: BackupManager.Parsed, replace: Boolean, passphrase: String) {
        setStatus(null, "Restoring…")
        thread(name = "mb-restore") {
            val msg = try {
                if (p.hasToken && passphrase.isNotEmpty()) BackupManager.decryptToken(p, passphrase) // fail before writing
                true to BackupManager.restore(this, p, replace, passphrase.ifEmpty { null })
            } catch (e: IllegalArgumentException) {
                false to "Not restored: ${e.message ?: "wrong passphrase"}. Nothing was changed."
            } catch (e: Exception) {
                false to "Restore failed: ${e.message}"
            }
            main.post {
                setStatus(msg.first, msg.second)
                if (msg.first) {
                    preview.removeAllViews()
                    preview.addView(Flat.caption(this, "Done. Restart the bridge service if host/port changed."))
                }
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            if (requestCode == REQ_SAVE) { pendingExport = null; setStatus(null, "Export cancelled.") }
            return
        }
        when (requestCode) {
            REQ_SAVE -> {
                val bytes = pendingExport ?: return
                pendingExport = null
                try {
                    contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw IllegalStateException("cannot write")
                    setStatus(true, "Backup saved (${bytes.size / 1024} KB).")
                } catch (e: Exception) {
                    setStatus(false, "Save failed: ${e.message}")
                }
            }
            REQ_OPEN -> load(uri)
        }
    }

    companion object {
        private const val REQ_SAVE = 31
        private const val REQ_OPEN = 32
    }
}
