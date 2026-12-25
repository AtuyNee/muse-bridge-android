package io.github.atuynee.musebridge.record

import android.content.Context
import io.github.atuynee.musebridge.engine.Json
import io.github.atuynee.musebridge.engine.RecCaps
import io.github.atuynee.musebridge.engine.Recording
import io.github.atuynee.musebridge.engine.TlEvent
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * App-private storage for timeline recordings (files/timeline/<id>/): `meta.json`, an append-only
 * `events.jsonl` and keyframe JPEGs. Excluded from backups (data_extraction_rules). Writes go
 * through one background thread so the accessibility service never blocks on disk.
 */
class TimelineStore(ctx: Context) {
    private val root = File(ctx.applicationContext.filesDir, "timeline").apply { mkdirs() }

    fun dir(id: String): File = File(root, safe(id)).apply { mkdirs() }

    fun list(): List<Recording> = (root.listFiles() ?: emptyArray())
        .filter { it.isDirectory }
        .mapNotNull { load(it.name) }
        .sortedByDescending { it.startedAt }

    fun load(id: String): Recording? {
        val f = File(File(root, safe(id)), "meta.json")
        if (!f.isFile) return null
        return runCatching { Recording.fromMap(Json.parseObject(f.readText())) }.getOrNull()
    }

    fun save(r: Recording) {
        val d = dir(r.id)
        io.execute {
            val tmp = File(d, "meta.json.tmp")
            tmp.writeText(Json.stringify(r.toMap()))
            tmp.renameTo(File(d, "meta.json"))
        }
    }

    /** Save and wait (queued behind earlier writes, so an older pending save cannot overwrite it). */
    fun saveNow(r: Recording) {
        save(r)
        runCatching { io.submit(Runnable { }).get(2, java.util.concurrent.TimeUnit.SECONDS) }
    }

    fun append(id: String, events: List<TlEvent>) {
        if (events.isEmpty()) return
        val f = File(dir(id), "events.jsonl")
        val lines = events.joinToString("") { Json.stringify(it.toMap()) + "\n" }
        io.execute { f.appendText(lines) }
    }

    /** All events of a recording in sequence order (bounded by the recorder caps). */
    fun events(id: String): List<TlEvent> {
        val f = File(File(root, safe(id)), "events.jsonl")
        if (!f.isFile) return emptyList()
        return f.readLines().asSequence().filter { it.isNotBlank() }
            .mapNotNull { runCatching { TlEvent.fromMap(Json.parseObject(it)) }.getOrNull() }
            .take(RecCaps().maxEvents + 50).sortedBy { it.seq }.toList()
    }

    fun frameFile(id: String, name: String): File = File(File(dir(id), "frames").apply { mkdirs() }, safe(name))

    fun delete(id: String) {
        File(root, safe(id)).deleteRecursively()
    }

    /** Retention: recordings not turned into a task are deleted after [RecCaps.retentionMs]. */
    fun purge(now: Long, retentionMs: Long = RecCaps().retentionMs): Int {
        var n = 0
        for (r in list()) {
            val end = r.endedAt ?: r.startedAt
            if (!r.converted && now - end > retentionMs) { delete(r.id); n++ }
        }
        return n
    }

    private fun safe(s: String) = s.replace(Regex("[^A-Za-z0-9_.-]"), "_")

    companion object {
        /** Single writer thread shared by all store instances (keeps append order). */
        val io: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "mb-timeline-io").apply { isDaemon = true } }

        fun newId(now: Long): String = "rec_" + java.lang.Long.toString(now, 36) + java.lang.Long.toString(System.nanoTime() and 0xFFFL, 36)
    }
}
