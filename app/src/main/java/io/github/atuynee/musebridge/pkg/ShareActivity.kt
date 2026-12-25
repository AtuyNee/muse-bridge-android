package io.github.atuynee.musebridge.pkg

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.CheckBox
import android.widget.LinearLayout
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.storyboard.StoryboardStore
import io.github.atuynee.musebridge.ui.Flat

/** Share / Import: export one storyboard as a .musebridge share package, import packages. */
class ShareActivity : Activity() {
    private lateinit var listBody: LinearLayout
    private var pendingSave: ByteArray? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = Flat.screen(this, tr("title.share"), tr("share.subtitle"))

        val imp = Flat.panel(col, tr("share.import_panel"))
        imp.addView(Flat.caption(this, tr("share.import_caption")))
        imp.addView(Flat.button(this, tr("share.import_file"), Flat.Kind.PRIMARY) {
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_OPEN)
        })
        val url = Flat.field(this, "https://example.com/mode.musebridge")
        imp.addView(url)
        imp.addView(Flat.button(this, tr("share.import_url")) {
            val u = url.text.toString().trim()
            if (u.isEmpty()) return@button
            startActivity(Intent(this, PackageImportActivity::class.java).putExtra(PackageImportActivity.EXTRA_URL, u))
        })

        val exp = Flat.panel(col, tr("share.share_panel"))
        exp.addView(Flat.caption(this, tr("share.share_caption")))
        listBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        exp.addView(listBody)
    }

    override fun onResume() {
        super.onResume()
        listBody.removeAllViews()
        val all = StoryboardStore(this).list()
        if (all.isEmpty()) listBody.addView(Flat.caption(this, tr("common.no_storyboards")))
        all.forEach { g -> listBody.addView(Flat.button(this, tr("share.item", g.name, g.steps.size)) { exportDialog(g.id, g.name) }) }
    }

    private fun exportDialog(id: String, name: String) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = Flat.dp(this@ShareActivity, 12)
            setPadding(p, p, p, p)
        }
        // Field values (author, license, version) are package metadata, not UI text.
        val author = Flat.field(this, tr("share.hint_author"), "anonymous")
        val license = Flat.field(this, tr("share.hint_license"), "CC0-1.0")
        val version = Flat.field(this, tr("share.hint_version"), "1.0.0")
        val strip = CheckBox(this).apply { text = tr("share.strip"); setTextColor(Flat.INK) }
        val preview = Flat.caption(this, "")
        fun refresh() {
            val d = ShareExporter.draft(this, id, strip.isChecked)
            preview.text = tr("share.contains", d.graph.steps.size, d.crops,
                if (d.texts.isEmpty()) tr("common.none") else d.texts.joinToString(" · ") { "\"${it.take(30)}\"" })
        }
        strip.setOnCheckedChangeListener { _, _ -> refresh() }
        refresh()
        listOf(author, license, version, strip, preview).forEach { box.addView(it) }
        AlertDialog.Builder(this)
            .setTitle(tr("share.title", name))
            .setView(android.widget.ScrollView(this).apply { addView(box) })
            .setPositiveButton(tr("share.share_btn")) { _, _ ->
                build(id, author.text.toString(), license.text.toString(), version.text.toString(), strip.isChecked)?.let { (bytes, fname) ->
                    startActivity(ShareExporter.shareIntent(this, bytes, fname))
                }
            }
            .setNeutralButton(tr("share.save_file")) { _, _ ->
                build(id, author.text.toString(), license.text.toString(), version.text.toString(), strip.isChecked)?.let { (bytes, fname) ->
                    pendingSave = bytes
                    @Suppress("DEPRECATION")
                    startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/zip").putExtra(Intent.EXTRA_TITLE, fname), REQ_SAVE)
                }
            }
            .setNegativeButton(tr("common.cancel"), null)
            .show()
    }

    private fun build(id: String, author: String, license: String, version: String, strip: Boolean): Pair<ByteArray, String>? = try {
        val (bytes, m) = ShareExporter.build(this, id, author, license, version, strip)
        bytes to ShareExporter.fileName(m.name)
    } catch (e: Exception) {
        Flat.toast(this, tr("common.export_failed", e.message))
        null
    }

    @Deprecated("framework callback used on purpose (no androidx.activity)")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQ_OPEN -> startActivity(Intent(this, PackageImportActivity::class.java).putExtra(PackageImportActivity.EXTRA_URI, uri.toString()))
            REQ_SAVE -> {
                val bytes = pendingSave ?: return
                pendingSave = null
                try {
                    contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    Flat.toast(this, tr("share.saved_kb", bytes.size / 1024))
                } catch (e: Exception) {
                    Flat.toast(this, tr("common.save_failed", e.message))
                }
            }
        }
    }

    companion object {
        private const val REQ_OPEN = 21
        private const val REQ_SAVE = 22
    }
}
