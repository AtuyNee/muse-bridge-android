package io.github.atuynee.musebridge.record

import android.content.Context
import android.os.Handler
import android.os.Looper
import io.github.atuynee.musebridge.bridge.BridgeHub
import io.github.atuynee.musebridge.engine.BatchQueueLogic
import io.github.atuynee.musebridge.engine.BatchStatus
import io.github.atuynee.musebridge.engine.Json
import io.github.atuynee.musebridge.engine.Msg
import io.github.atuynee.musebridge.engine.TimelineConvert
import io.github.atuynee.musebridge.engine.TlBatch
import io.github.atuynee.musebridge.engine.TlKind
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Outbound timeline batches (phone → daemon). Persisted with commit() so the queue survives a
 * process kill; sent in order whenever the bridge authenticates; a batch is marked done only on
 * the daemon's `timeline_ack` (the daemon dedupes by batch id, so resending is safe). Building
 * and sending is local work: no Muse tokens are used until Muse reads the stored batch.
 */
object TimelineQueue {
    private const val PREFS = "timeline_queue"
    private const val KEY = "q"
    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var app: Context? = null
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(l: () -> Unit) { if (l !in listeners) listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    fun attach(ctx: Context) {
        if (app != null) return
        app = ctx.applicationContext
        BridgeHub.onConnected { app?.let { c -> TimelineStore.io.execute { flush(c, afterReconnect = true) } } }
    }

    fun load(ctx: Context): List<TlBatch> = synchronized(lock) {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null) ?: return emptyList()
        runCatching { Json.parseObject(raw)["batches"].let { l -> (l as? List<*>)?.mapNotNull { io.github.atuynee.musebridge.engine.asObj(it) }?.map { TlBatch.fromMap(it) } } }
            .getOrNull() ?: emptyList()
    }

    private fun mutate(ctx: Context, f: (List<TlBatch>) -> List<TlBatch>): List<TlBatch> {
        val n = synchronized(lock) {
            val next = BatchQueueLogic.prune(f(load(ctx)))
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY, Json.stringify(mapOf("v" to 1, "batches" to next.map { it.toMap() }))).commit()
            next
        }
        main.post { listeners.forEach { runCatching { it() } } }
        return n
    }

    fun counts(ctx: Context): Map<BatchStatus, Int> = BatchQueueLogic.counts(load(ctx))

    /** Queues the selected range ([from]..[to]) of a recording. Returns the number of new batches. */
    fun enqueue(ctx: Context, recordingId: String, from: Int, to: Int, includeFrames: Boolean): Int {
        attach(ctx)
        val events = TimelineConvert.range(TimelineStore(ctx).events(recordingId), from, to)
        if (events.isEmpty()) return 0
        val add = BatchQueueLogic.split(recordingId, events, includeFrames, System.currentTimeMillis())
        val before = load(ctx).size
        val after = mutate(ctx) { BatchQueueLogic.enqueue(it, add) }.size
        BridgeHub.log("timeline: queued ${add.size} batch(es) of $recordingId (#$from–#$to${if (includeFrames) ", with frames" else ", no images"})")
        TimelineStore.io.execute { flush(ctx, afterReconnect = false) }
        return (after - before).coerceAtLeast(0)
    }

    /** Daemon stored the batch: only now is it done. */
    fun acked(ctx: Context, batchId: String) {
        mutate(ctx) { BatchQueueLogic.ack(it, batchId) }
        BridgeHub.log("timeline batch $batchId acknowledged by the daemon")
    }

    /** Sends every unacknowledged batch in order. Runs on the timeline IO thread. */
    fun flush(ctx: Context, afterReconnect: Boolean) {
        if (BridgeHub.conn != BridgeHub.Conn.CONNECTED) return
        if (afterReconnect) mutate(ctx) { BatchQueueLogic.onDisconnect(it) }
        val store = TimelineStore(ctx)
        var sent = 0
        for (b in BatchQueueLogic.toSend(load(ctx))) {
            val rec = store.load(b.recordingId) ?: run { mutate(ctx) { q -> BatchQueueLogic.ack(q, b.id) }; null } ?: continue
            val all = store.events(b.recordingId)
            val events = TimelineConvert.range(all, b.fromSeq, b.toSeq)
            val frames = if (!b.includeFrames) emptyMap() else events.filter { it.kind == TlKind.FRAME && it.file != null }
                .take(BatchQueueLogic.MAX_FRAMES_PER_BATCH)
                .mapNotNull { e ->
                    val f = store.frameFile(b.recordingId, e.file!!)
                    if (!f.isFile || f.length() > MAX_FRAME_BYTES) null
                    else e.seq to java.util.Base64.getEncoder().encodeToString(f.readBytes())
                }.toMap()
            // The per-recording summary rides on the first batch so Muse reads one summary, not every event.
            val summary = if (b.fromSeq == all.firstOrNull()?.seq) TimelineConvert.summary(rec, all) else null
            if (!BridgeHub.send(Msg.Event("timeline_batch", BatchQueueLogic.payload(b, rec, events, frames, summary)))) break
            mutate(ctx) { BatchQueueLogic.markSent(it, b.id) }
            sent++
        }
        if (sent > 0) BridgeHub.log("timeline: sent $sent batch(es); waiting for daemon ack")
    }

    /** A recording was deleted: drop its pending batches (nothing left to send). */
    fun forget(ctx: Context, recordingId: String) {
        mutate(ctx) { q -> q.filterNot { it.recordingId == recordingId } }
    }

    private const val MAX_FRAME_BYTES = 400 * 1024L
}
