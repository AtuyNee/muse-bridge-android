package io.github.atuynee.musebridge.storyboard

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.github.atuynee.musebridge.engine.GraphHistory
import io.github.atuynee.musebridge.engine.Json
import io.github.atuynee.musebridge.engine.PatchOp
import io.github.atuynee.musebridge.engine.Step
import io.github.atuynee.musebridge.engine.StoryboardGraph
import io.github.atuynee.musebridge.engine.Template
import java.io.File
import java.io.FileOutputStream

/**
 * Storyboards live in app-private storage:
 *   files/storyboards/<id>/graph.json      current graph + version history (GraphHistory JSON)
 *   files/storyboards/<id>/<step>_crop.png  masked crop (transparent outside the polygon)
 *   files/storyboards/<id>/<step>_altN.png  extra templates of installed multi-template steps
 *   files/storyboards/<id>/<step>_frame.jpg full frame at capture time (downscaled)
 *   files/storyboards/<id>/<step>_after.jpg frame after the action (teach mode)
 * Writes go to a temp file first and are renamed, so a crash never leaves half a graph.
 */
class StoryboardStore(ctx: Context) {
    private val root = File(ctx.applicationContext.filesDir, "storyboards").apply { mkdirs() }

    /** Directory holding every storyboard (used by backup/restore). */
    val rootDir: File get() = root

    fun dir(id: String): File = File(root, safe(id)).apply { mkdirs() }

    fun list(): List<StoryboardGraph> =
        (root.listFiles() ?: emptyArray())
            .filter { it.isDirectory }
            .mapNotNull { load(it.name)?.graph }
            .sortedByDescending { it.updatedAtMs }

    fun load(id: String): GraphHistory? {
        return synchronized(LOCK) {
            val f = File(File(root, safe(id)), "graph.json")
            if (!f.exists()) return null
            return try {
                GraphHistory.fromJson(Json.parseObject(f.readText()))
            } catch (e: Exception) {
                null
            }
        }
    }

    fun save(h: GraphHistory) {
        return synchronized(LOCK) {
            val d = dir(h.graph.id)
            val tmp = File(d, "graph.json.tmp")
            tmp.writeText(Json.stringify(h.toJson()))
            if (!tmp.renameTo(File(d, "graph.json"))) {
                File(d, "graph.json").writeText(tmp.readText())
                tmp.delete()
            }
        }
    }

    fun create(name: String, source: String): GraphHistory {
        val now = System.currentTimeMillis()
        val id = "sb" + java.lang.Long.toString(now, 36)
        val h = GraphHistory.create(StoryboardGraph(id, name.ifBlank { "Storyboard" }, source, createdAtMs = now, updatedAtMs = now), now)
        save(h)
        return h
    }

    /** Saves a complete graph (e.g. from an installed package) as a new storyboard with fresh history. */
    fun saveNew(graph: StoryboardGraph, note: String): GraphHistory {
        return synchronized(LOCK) {
            val now = System.currentTimeMillis()
            val h = GraphHistory(io.github.atuynee.musebridge.engine.GraphVersion(1, note, now, graph.copy(updatedAtMs = now)))
            save(h)
            return h
        }
    }

    fun writeFile(id: String, name: String, bytes: ByteArray): String {
        File(dir(id), safe(name)).writeBytes(bytes)
        return safe(name)
    }

    fun readFile(id: String, name: String?): ByteArray? {
        if (name == null) return null
        val f = File(File(root, safe(id)), safe(name))
        return if (f.isFile) f.readBytes() else null
    }

    fun delete(id: String) {
        File(root, safe(id)).deleteRecursively()
    }

    fun addStep(id: String, step: Step, note: String): GraphHistory? {
        return synchronized(LOCK) {
            val h = load(id) ?: return null
            h.commit(h.graph.copy(steps = h.graph.steps + step), note, System.currentTimeMillis())
            save(h)
            return h
        }
    }

    fun replaceStep(id: String, step: Step, note: String): GraphHistory? {
        return synchronized(LOCK) {
            val h = load(id) ?: return null
            h.commit(h.graph.copy(steps = h.graph.steps.map { if (it.id == step.id) step else it }), note, System.currentTimeMillis())
            save(h)
            return h
        }
    }

    /** Applies a patch as a new version; returns (history, null) or (null, error). */
    fun applyPatch(id: String, ops: List<PatchOp>, note: String): Pair<GraphHistory?, String?> {
        return synchronized(LOCK) {
            val h = load(id) ?: return null to "no storyboard '$id'"
            return try {
                h.applyPatch(ops, note, System.currentTimeMillis())
                save(h)
                h to null
            } catch (e: IllegalArgumentException) {
                null to (e.message ?: "invalid patch")
            }
        }
    }

    fun undo(id: String): GraphHistory? {
        return synchronized(LOCK) {
            val h = load(id) ?: return null
            if (!h.undo(System.currentTimeMillis())) return null
            save(h)
            return h
        }
    }

    fun recordTiming(id: String, stepId: String, durationMs: Long) {
        return synchronized(LOCK) {
            val h = load(id) ?: return
            // Timing samples are measurements, not edits: update in place without a new version.
            val updated = GraphHistory(h.current.copy(graph = h.graph.withTiming(stepId, durationMs)), h.versions.dropLast(1))
            save(updated)
        }
    }

    /** Stores the latest replay/live scores per step (measurement, no new version). */
    fun recordScores(id: String, scores: Map<String, Double>) {
        return synchronized(LOCK) {
            val h = load(id) ?: return
            val g = h.graph.copy(steps = h.graph.steps.map { s -> scores[s.id]?.let { s.copy(lastScore = it) } ?: s })
            save(GraphHistory(h.current.copy(graph = g), h.versions.dropLast(1)))
        }
    }

    /** Restores an older version as a new version (history stays linear and undoable). */
    fun restore(id: String, version: Int): GraphHistory? {
        return synchronized(LOCK) {
            val h = load(id) ?: return null
            val v = h.versions.firstOrNull { it.version == version } ?: return null
            h.commit(v.graph, "restore v$version", System.currentTimeMillis())
            save(h)
            return h
        }
    }

    fun saveBitmap(id: String, name: String, bmp: Bitmap, png: Boolean): String {
        val f = File(dir(id), name)
        FileOutputStream(f).use { bmp.compress(if (png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG, if (png) 100 else 80, it) }
        return name
    }

    fun loadBitmap(id: String, name: String?): Bitmap? {
        if (name == null) return null
        val f = File(dir(id), safe(name))
        if (!f.exists()) return null
        return BitmapFactory.decodeFile(f.absolutePath)
    }

    /**
     * The step's matching template; extra templates ([Step.altTemplates]) become
     * [Template.alternates] so matching scores the best of them. Missing image files are skipped;
     * if only alternates are readable the first of them stands in. Null when no image is readable.
     */
    fun template(graphId: String, step: Step): Template? {
        val all = buildList {
            loadBitmap(graphId, step.cropFile)?.let { add(BitmapUtil.templateFrom(it, step.region, step.text, step.roi)) }
            for (alt in step.altTemplates) {
                loadBitmap(graphId, alt.cropFile)?.let { add(BitmapUtil.templateFrom(it, alt.region, step.text, step.roi)) }
            }
        }
        if (all.isEmpty()) return null
        return all[0].copy(alternates = all.drop(1))
    }

    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9_.-]"), "_")

    companion object {
        /**
         * One lock for every StoryboardStore instance (activities, runner, teach mode and the
         * daemon router each create their own), so read-modify-write updates never overwrite
         * each other. Backup restore takes it while swapping the folder.
         */
        val LOCK = Any()

        fun newStepId(): String = "s" + java.lang.Long.toString(System.nanoTime() and 0xFFFFFFFFFL, 36)
    }
}
