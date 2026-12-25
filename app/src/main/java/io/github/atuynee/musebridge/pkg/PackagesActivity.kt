package io.github.atuynee.musebridge.pkg

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
import io.github.atuynee.musebridge.engine.tr
import io.github.atuynee.musebridge.sandbox.PreviewSandboxActivity
import io.github.atuynee.musebridge.ui.Flat
import java.text.DateFormat
import java.util.Date

/**
 * Implementation packages (MaaFramework-style pipelines and Muse Bridge packages): install from a
 * repository / release zip URL, a local zip or a folder; list and uninstall installed packages.
 */
class PackagesActivity : Activity() {
    private lateinit var installed: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = Flat.screen(this, tr("title.packages"), tr("pkgs.subtitle"))

        val what = Flat.panel(col, tr("pkgs.what_panel"))
        what.addView(Flat.label(this, tr("pkgs.what"), sizeSp = 13f))
        what.addView(Flat.caption(this, tr("pkgs.docs")))

        val add = Flat.panel(col, tr("pkgs.install_panel"))
        val url = Flat.field(this, tr("pkgs.hint_url"))
        val sha = Flat.field(this, tr("pkgs.hint_sha"))
        add.addView(url)
        add.addView(sha)
        add.addView(Flat.button(this, tr("pkgs.install_url"), Flat.Kind.PRIMARY) {
            val u = url.text.toString().trim()
            if (u.isEmpty()) return@button
            startActivity(Intent(this, PackageImportActivity::class.java)
                .putExtra(PackageImportActivity.EXTRA_URL, u)
                .putExtra(PackageImportActivity.EXTRA_SHA, sha.text.toString()))
        })
        add.addView(Flat.row(this,
            Flat.button(this, tr("pkgs.from_zip")) {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_FILE)
            },
            Flat.button(this, tr("pkgs.from_folder")) {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_TREE)
            }
        ))
        add.addView(Flat.caption(this, tr("pkgs.install_caption")))

        installed = Flat.panel(col, tr("pkgs.installed_panel"))
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        installed.removeAllViews()
        val all = PackageRegistry(this).list().sortedByDescending { it.installedMs }
        if (all.isEmpty()) installed.addView(Flat.caption(this, tr("pkgs.empty")))
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        all.forEach { p ->
            installed.addView(Flat.label(this, "${p.name} v${p.version}", mono = true, bold = true))
            installed.addView(Flat.caption(this, tr("pkgs.meta", p.kind, p.license.ifBlank { tr("pkgs.no_license") },
                p.author.ifBlank { tr("pkgs.unknown_author") }, p.source, p.checksum.take(16), fmt.format(Date(p.installedMs)))))
            p.storyboards.forEach { id ->
                installed.addView(Flat.button(this, tr("pkgs.open_mode", id)) {
                    startActivity(Intent(this, PreviewSandboxActivity::class.java).putExtra(PreviewSandboxActivity.EXTRA_ID, id))
                })
            }
            installed.addView(Flat.button(this, tr("pkgs.uninstall_btn", p.name), Flat.Kind.DANGER) {
                AlertDialog.Builder(this).setTitle(tr("pkgs.uninstall_title", p.name))
                    .setMessage(tr("pkgs.uninstall_msg", p.storyboards.size))
                    .setPositiveButton(tr("pkgs.uninstall")) { _, _ -> PackageInstaller.uninstall(this, p); refresh() }
                    .setNegativeButton(tr("common.keep"), null).show()
            })
            installed.addView(Flat.divider(this))
        }
    }

    @Deprecated("framework callback used on purpose (no androidx.activity)")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        val extra = if (requestCode == REQ_TREE) PackageImportActivity.EXTRA_TREE else PackageImportActivity.EXTRA_URI
        startActivity(Intent(this, PackageImportActivity::class.java).putExtra(extra, uri.toString()))
    }

    companion object {
        private const val REQ_FILE = 31
        private const val REQ_TREE = 32
    }
}
