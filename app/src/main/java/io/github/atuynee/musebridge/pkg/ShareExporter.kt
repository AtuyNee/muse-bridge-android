package io.github.atuynee.musebridge.pkg

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import io.github.atuynee.musebridge.engine.Action
import io.github.atuynee.musebridge.engine.Json
import io.github.atuynee.musebridge.engine.PackageArchive
import io.github.atuynee.musebridge.engine.PackageManifest
import io.github.atuynee.musebridge.engine.PackageSafety
import io.github.atuynee.musebridge.engine.Step
import io.github.atuynee.musebridge.engine.StoryboardGraph
import io.github.atuynee.musebridge.engine.WaitCondition
import io.github.atuynee.musebridge.storyboard.StoryboardStore
import java.io.File
import java.io.FileNotFoundException

/**
 * Builds a share package (.musebridge) for one storyboard. What goes in: the current graph
 * (no history, no full-screen frames, no before/after screenshots, no scores) and the masked
 * template crops. What never goes in: tokens, settings, allowlist, daemon host, logs.
 */
object ShareExporter {
    class Draft(val graph: StoryboardGraph, val texts: List<String>, val crops: Int)

    /** What the user reviews before exporting. */
    fun draft(ctx: Context, graphId: String, stripTexts: Boolean): Draft {
        val g = StoryboardStore(ctx).load(graphId)?.graph ?: throw IllegalArgumentException("storyboard not found")
        val clean = sanitize(g, stripTexts)
        return Draft(clean, clean.steps.mapNotNull { it.text }, clean.steps.count { it.cropFile != null })
    }

    fun sanitize(g: StoryboardGraph, stripTexts: Boolean): StoryboardGraph = g.copy(
        source = "share",
        packageId = null,
        // Install notes can name local files/URLs; keep only importer findings.
        report = g.report.filterNot { it.startsWith("INFO: installed from") || it.startsWith("WARN: downloaded over") },
        steps = g.steps.map { s ->
            val keepText = !stripTexts
            s.copy(
                frameFile = null, afterFile = null, lastScore = null,
                text = if (keepText) s.text else null,
                pre = if (keepText) s.pre else s.pre.filterNot { it.isTextCondition() },
                post = if (keepText) s.post else s.post.filterNot { it.isTextCondition() },
                gesture = if (!keepText && s.gesture is Action.SetText) null else s.gesture
            )
        }
    )

    private fun WaitCondition.isTextCondition() = this is WaitCondition.TextVisible || this is WaitCondition.TextGone

    fun build(ctx: Context, graphId: String, author: String, license: String, version: String, stripTexts: Boolean): Pair<ByteArray, PackageManifest> {
        val store = StoryboardStore(ctx)
        val g = draft(ctx, graphId, stripTexts).graph
        val files = LinkedHashMap<String, ByteArray>()
        val graphJson = Json.stringify(g.toJson())
        val sensitive = PackageSafety.sensitiveKeys(Json.parse(graphJson))
        require(sensitive.isEmpty()) { "refusing to export credential-like fields: ${sensitive.joinToString()}" }
        files["graph.json"] = graphJson.toByteArray(Charsets.UTF_8)
        for (s in g.steps) {
            val crop = s.cropFile ?: continue
            store.readFile(graphId, crop)?.let { files["templates/$crop"] = it }
        }
        val manifest = PackageManifest(
            kind = PackageManifest.KIND_SHARE,
            name = g.name,
            version = version.ifBlank { "1.0.0" },
            author = author.ifBlank { "anonymous" },
            license = license.ifBlank { "CC0-1.0" },
            description = "Muse Bridge mode with ${g.steps.size} step(s)",
            capabilities = capabilities(g.steps),
            apps = g.steps.mapNotNull { (it.gesture as? Action.LaunchApp)?.pkg }.distinct(),
            createdMs = System.currentTimeMillis()
        ).sealed(files)
        files[PackageArchive.MANIFEST] = Json.stringify(manifest.toJson()).toByteArray(Charsets.UTF_8)
        return PackageArchive.write(files) to manifest
    }

    private fun capabilities(steps: List<Step>): List<String> = buildList {
        if (steps.any { it.plannedAction() != null }) add("gestures")
        if (steps.any { it.cropFile != null }) add("screenshot")
        if (steps.any { it.plannedAction() is Action.SetText }) add("text_input")
        if (steps.any { it.plannedAction() is Action.LaunchApp }) add("launch_app")
    }

    fun fileName(name: String): String =
        name.replace(Regex("[^A-Za-z0-9._-]+"), "-").trim('-').ifEmpty { "mode" }.take(60) + ".musebridge"

    /** Writes to the share cache and returns a share-sheet intent for it. */
    fun shareIntent(ctx: Context, bytes: ByteArray, fileName: String): Intent {
        val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        File(dir, fileName).writeBytes(bytes)
        val uri = Uri.parse("content://${ctx.packageName}.share/$fileName")
        val send = Intent(Intent.ACTION_SEND)
            .setType("application/zip")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, fileName)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, "Share Muse Bridge package").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

/**
 * Minimal read-only provider for files in cache/share (no androidx FileProvider needed).
 * Not exported; access is granted per share intent via FLAG_GRANT_READ_URI_PERMISSION.
 */
class ShareProvider : ContentProvider() {
    override fun onCreate() = true

    private fun file(uri: Uri): File {
        val name = uri.lastPathSegment ?: throw FileNotFoundException()
        if (name.contains('/') || name.startsWith(".")) throw FileNotFoundException()
        val f = File(File(context!!.cacheDir, "share"), name)
        if (!f.isFile) throw FileNotFoundException()
        return f
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read-only")
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor {
        val f = file(uri)
        return MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply { addRow(arrayOf<Any>(f.name, f.length())) }
    }

    override fun getType(uri: Uri) = "application/zip"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
