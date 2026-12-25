package io.github.atuynee.musebridge.pkg

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.widget.LinearLayout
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
        val col = Flat.screen(this, "Packages", "declarative modes · MaaFramework pipeline importer")

        val what = Flat.panel(col, "What this is")
        what.addView(Flat.label(this,
            "Installs declarative packages: a manifest plus MaaFramework-style pipeline JSON and template images. " +
                "Recognition nodes (template match, OCR text via accessibility, direct hit) and actions (click, swipe, " +
                "long press, Back/Home keys, input text, start app) are mapped onto storyboard steps; next / interrupt / " +
                "on_error become graph edges. Anything else is kept as a clearly marked \"ask user\" step and listed in " +
                "the import report. Packages never run code.", sizeSp = 13f))
        what.addView(Flat.caption(this, "Format and compatibility: docs/PACKAGES.md in the source repository."))

        val add = Flat.panel(col, "Install")
        val url = Flat.field(this, "repo or zip URL, e.g. https://github.com/example-org/demo-pkg")
        val sha = Flat.field(this, "expected SHA-256 of the zip (optional, recommended)")
        add.addView(url)
        add.addView(sha)
        add.addView(Flat.button(this, "Install from URL", Flat.Kind.PRIMARY) {
            val u = url.text.toString().trim()
            if (u.isEmpty()) return@button
            startActivity(Intent(this, PackageImportActivity::class.java)
                .putExtra(PackageImportActivity.EXTRA_URL, u)
                .putExtra(PackageImportActivity.EXTRA_SHA, sha.text.toString()))
        })
        add.addView(Flat.row(this,
            Flat.button(this, "From zip file…") {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_FILE)
            },
            Flat.button(this, "From folder…") {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_TREE)
            }
        ))
        add.addView(Flat.caption(this, "GitHub repository URLs are fetched as their default-branch zip. Every install shows a preview with checksum status, requested capabilities and unsupported nodes first."))

        installed = Flat.panel(col, "Installed packages")
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        installed.removeAllViews()
        val all = PackageRegistry(this).list().sortedByDescending { it.installedMs }
        if (all.isEmpty()) installed.addView(Flat.caption(this, "Nothing installed yet. The repository ships a synthetic example in examples/packages/."))
        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        all.forEach { p ->
            installed.addView(Flat.label(this, "${p.name} v${p.version}", mono = true, bold = true))
            installed.addView(Flat.caption(this, "${p.kind} · ${p.license.ifBlank { "no license declared" }} · ${p.author.ifBlank { "unknown author" }}\n" +
                "source: ${p.source}\nchecksum: ${p.checksum.take(16)}… · installed ${fmt.format(Date(p.installedMs))}"))
            p.storyboards.forEach { id ->
                installed.addView(Flat.button(this, "Open mode $id") {
                    startActivity(Intent(this, PreviewSandboxActivity::class.java).putExtra(PreviewSandboxActivity.EXTRA_ID, id))
                })
            }
            installed.addView(Flat.button(this, "Uninstall ${p.name}", Flat.Kind.DANGER) {
                AlertDialog.Builder(this).setTitle("Uninstall ${p.name}?")
                    .setMessage("Removes its ${p.storyboards.size} mode(s) and their edits from this phone.")
                    .setPositiveButton("Uninstall") { _, _ -> PackageInstaller.uninstall(this, p); refresh() }
                    .setNegativeButton("Keep", null).show()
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
