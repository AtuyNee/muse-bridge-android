package io.github.atuynee.musebridge.storyboard

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Bundle
import android.widget.LinearLayout
import io.github.atuynee.musebridge.a11y.ScreenGrabber
import io.github.atuynee.musebridge.engine.StoryboardGraph
import io.github.atuynee.musebridge.sandbox.PreviewSandboxActivity
import io.github.atuynee.musebridge.ui.Flat
import java.text.DateFormat
import java.util.Date

/** List, create, delete storyboards and add keyframes to them. */
class StoryboardListActivity : Activity() {
    private lateinit var store: StoryboardStore
    private lateinit var listBody: LinearLayout
    private var pendingImportFor: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = StoryboardStore(this)
        pendingImportFor = savedInstanceState?.getString("import_for")
        val col = Flat.screen(this, "Storyboards", "keyframes for canvas / game / video screens")

        val create = Flat.panel(col, "New storyboard")
        val name = Flat.field(this, "Name, e.g. Daily check-in flow")
        create.addView(name)
        create.addView(Flat.button(this, "Create storyboard", Flat.Kind.PRIMARY) {
            val h = store.create(name.text.toString(), "keyframe")
            name.setText("")
            Flat.toast(this, "Created ${h.graph.name}. Add keyframes below.")
            refresh()
        })
        create.addView(Flat.caption(this,
            "Capture uses a floating CAPTURE button over the target app (Android 11+). " +
                "\"Import screenshot image\" works on any version." +
                if (!ScreenGrabber.supported) "\n" + ScreenGrabber.FALLBACK_MESSAGE else ""))

        listBody = Flat.panel(col, "Saved storyboards")
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("import_for", pendingImportFor)
    }

    private fun refresh() {
        listBody.removeAllViews()
        val all = store.list()
        if (all.isEmpty()) {
            listBody.addView(Flat.caption(this, "No storyboards yet."))
            return
        }
        for (g in all) listBody.addView(card(g))
    }

    private fun card(g: StoryboardGraph): LinearLayout {
        val c = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Flat.box(this@StoryboardListActivity, Flat.WHITE, Flat.INK, 1)
            val p = Flat.dp(this@StoryboardListActivity, 8)
            setPadding(p, p, p, p)
            layoutParams = Flat.blockParams(this@StoryboardListActivity, 8)
        }
        c.addView(Flat.label(this, "${g.name}", mono = true, bold = true))
        c.addView(Flat.caption(this, "id ${g.id} · ${g.source} · ${g.steps.size} steps · updated " +
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(g.updatedAtMs))))
        g.steps.take(6).forEachIndexed { i, s ->
            c.addView(Flat.label(this, "  ${i + 1}. ${s.name} — ${s.instruction.label} · ${s.region.describe()}", mono = true, sizeSp = 12f))
        }
        if (g.steps.size > 6) c.addView(Flat.caption(this, "  … ${g.steps.size - 6} more"))
        c.addView(Flat.row(this,
            Flat.button(this, "Capture keyframe") { CaptureFlow.startKeyframeCapture(this, g.id) },
            Flat.button(this, "Import image") { importImage(g.id) }
        ))
        c.addView(Flat.row(this,
            Flat.button(this, "Open in sandbox", Flat.Kind.PRIMARY) {
                startActivity(Intent(this, PreviewSandboxActivity::class.java).putExtra(PreviewSandboxActivity.EXTRA_ID, g.id))
            },
            Flat.button(this, "Delete", Flat.Kind.DANGER) {
                AlertDialog.Builder(this)
                    .setTitle("Delete ${g.name}?")
                    .setMessage("All steps, crops and history of this storyboard are removed from this phone.")
                    .setPositiveButton("Delete") { _, _ -> store.delete(g.id); refresh() }
                    .setNegativeButton("Keep", null)
                    .show()
            }
        ))
        return c
    }

    private fun importImage(id: String) {
        pendingImportFor = id
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
        @Suppress("DEPRECATION")
        startActivityForResult(i, REQ_IMPORT)
    }

    @Deprecated("Activity result API needs androidx.activity; plain framework callback is used on purpose")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val id = pendingImportFor ?: return
        val bmp = try {
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        } catch (e: Exception) {
            null
        }
        if (bmp == null) {
            Flat.toast(this, "Could not read that image.")
            return
        }
        CaptureFlow.saveImported(this, BitmapUtil.scaledForDisplay(bmp, 1440))
        startActivity(
            Intent(this, KeyframeEditorActivity::class.java)
                .putExtra(KeyframeEditorActivity.EXTRA_STORYBOARD, id)
                .putExtra(KeyframeEditorActivity.EXTRA_MODE, KeyframeEditorActivity.MODE_CAPTURE)
        )
    }

    companion object {
        private const val REQ_IMPORT = 7
    }
}
