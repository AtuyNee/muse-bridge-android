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
import io.github.atuynee.musebridge.engine.tr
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
        val col = Flat.screen(this, tr("title.backup"), tr("bk.subtitle"))

        val ex = Flat.panel(col, tr("bk.export_panel"))
        ex.addView(Flat.label(this, tr("bk.export_desc"), sizeSp = 13f))
        val withToken = CheckBox(this).apply { text = tr("bk.with_token") }
        val pass1 = Flat.field(this, tr("bk.pass1"), password = true)
        val pass2 = Flat.field(this, tr("bk.pass2"), password = true)
        ex.addView(withToken)
        ex.addView(pass1)
        ex.addView(pass2)
        ex.addView(Flat.caption(this, tr("bk.token_caption")))
        ex.addView(Flat.button(this, tr("bk.export_btn"), Flat.Kind.PRIMARY) {
            val inc = withToken.isChecked
            val p = pass1.text.toString()
            if (inc && (p.length < 8 || p != pass2.text.toString())) {
                Flat.toast(this, tr("bk.pass_mismatch")); return@button
            }
            setStatus(null, tr("bk.building"))
            thread(name = "mb-backup") {
                try {
                    val bytes = BackupManager.export(this, inc, if (inc) p else null)
                    main.post {
                        pendingExport = bytes
                        setStatus(null, tr("bk.ready", bytes.size / 1024))
                        @Suppress("DEPRECATION")
                        startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("application/zip").putExtra(Intent.EXTRA_TITLE, "musebridge-backup-${stamp()}.zip"), REQ_SAVE)
                    }
                } catch (e: Exception) {
                    main.post { setStatus(false, tr("common.export_failed", e.message)) }
                }
            }
        })

        val re = Flat.panel(col, tr("bk.restore_panel"))
        re.addView(Flat.label(this, tr("bk.restore_desc"), sizeSp = 13f))
        re.addView(Flat.button(this, tr("bk.choose")) {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_OPEN)
        })
        status = Flat.panel(col, tr("common.status"))
        status.addView(Flat.caption(this, tr("bk.idle")))
        preview = Flat.panel(col, tr("bk.preview_panel"))
        preview.addView(Flat.caption(this, tr("bk.no_backup")))
    }

    private fun stamp(): String = java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(Date())

    private fun setStatus(ok: Boolean?, text: String) {
        status.removeAllViews()
        status.addView(Flat.status(this, ok, text))
    }

    private fun load(uri: Uri) {
        setStatus(null, tr("bk.reading"))
        preview.removeAllViews()
        thread(name = "mb-restore-parse") {
            try {
                val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: throw IllegalArgumentException("cannot open file")
                val parsed = BackupManager.parse(bytes)
                main.post { showPreview(parsed) }
            } catch (e: Exception) {
                main.post {
                    setStatus(false, tr("bk.rejected", e.message))
                    preview.addView(Flat.caption(this, tr("bk.nothing_changed")))
                }
            }
        }
    }

    private fun showPreview(p: BackupManager.Parsed) {
        setStatus(true, tr("bk.verified", p.files.size))
        preview.removeAllViews()
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        val m = p.manifest
        preview.addView(Flat.label(this, tr("bk.manifest", m.name, m.version), bold = true))
        preview.addView(Flat.caption(this, tr("bk.created", if (m.createdMs > 0) fmt.format(Date(m.createdMs)) else tr("bk.unknown"), m.checksum?.take(16))))
        val allow = (p.settings["allowlist"] as? List<*>)?.size ?: 0
        preview.addView(Flat.label(this,
            tr("bk.summary", p.boards.size, p.packages.size, allow, p.settings["host"] ?: "—", p.settings["port"] ?: "—",
                if (p.hasToken) tr("bk.token_included") else tr("bk.token_not")), mono = true, sizeSp = 13f))
        BackupManager.warnings(this, p).forEach { preview.addView(Flat.status(this, false, it)) }
        p.boards.sortedBy { it.name }.forEach { b ->
            preview.addView(Flat.caption(this, tr("bk.board", b.name, b.source, b.steps, b.versions)))
        }
        val pass = Flat.field(this, tr("bk.token_pass"), password = true)
        if (p.hasToken) preview.addView(pass)
        preview.addView(Flat.divider(this))
        preview.addView(Flat.caption(this, tr("bk.merge_caption")))
        preview.addView(Flat.row(this,
            Flat.button(this, tr("bk.merge"), Flat.Kind.PRIMARY) { run(p, false, pass.text.toString()) },
            Flat.button(this, tr("bk.replace_btn"), Flat.Kind.DANGER) {
                AlertDialog.Builder(this).setTitle(tr("bk.replace_title"))
                    .setMessage(tr("bk.replace_msg"))
                    .setPositiveButton(tr("bk.replace")) { _, _ -> run(p, true, pass.text.toString()) }
                    .setNegativeButton(tr("common.cancel"), null).show()
            }
        ))
    }

    private fun run(p: BackupManager.Parsed, replace: Boolean, passphrase: String) {
        setStatus(null, tr("bk.restoring"))
        thread(name = "mb-restore") {
            val msg = try {
                if (p.hasToken && passphrase.isNotEmpty()) BackupManager.decryptToken(p, passphrase) // fail before writing
                true to BackupManager.restore(this, p, replace, passphrase.ifEmpty { null })
            } catch (e: IllegalArgumentException) {
                false to tr("bk.not_restored", e.message ?: tr("bk.wrong_pass"))
            } catch (e: Exception) {
                false to tr("bk.restore_failed", e.message)
            }
            main.post {
                setStatus(msg.first, msg.second)
                if (msg.first) {
                    preview.removeAllViews()
                    preview.addView(Flat.caption(this, tr("bk.done")))
                }
            }
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            if (requestCode == REQ_SAVE) { pendingExport = null; setStatus(null, tr("bk.cancelled")) }
            return
        }
        when (requestCode) {
            REQ_SAVE -> {
                val bytes = pendingExport ?: return
                pendingExport = null
                try {
                    contentResolver.openOutputStream(uri, "wt")?.use { it.write(bytes) } ?: throw IllegalStateException("cannot write")
                    setStatus(true, tr("bk.saved", bytes.size / 1024))
                } catch (e: Exception) {
                    setStatus(false, tr("common.save_failed", e.message))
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
