package io.github.atuynee.musebridge.engine

/** What a storyboard step does once its keyframe is recognized. */
enum class Instruction(val wire: String, val label: String) {
    TAP_CENTER("tap_center", "Tap center"),
    WAIT_APPEAR("wait_appear", "Wait until appears"),
    WAIT_DISAPPEAR("wait_disappear", "Wait until gone"),
    NEVER_TAP("never_tap", "Never tap (guard)"),
    BACK("back", "Press Back"),
    ASK_USER("ask_user", "Ask user"),
    SWIPE("swipe", "Swipe (taught)"),
    HOLD("hold", "Hold (taught)"),
    HOME("home", "Press Home"),
    INPUT_TEXT("input_text", "Input text"),
    START_APP("start_app", "Start app"),
    RECENTS("recents", "Open recents"),
    NOTIFICATIONS("notifications", "Open notifications");

    companion object {
        fun fromWire(s: String?): Instruction =
            entries.firstOrNull { it.wire == s } ?: throw IllegalArgumentException("unknown instruction '$s'")

        /** Instructions a user can pick for a manually marked keyframe. */
        val MARKABLE = listOf(TAP_CENTER, WAIT_APPEAR, WAIT_DISAPPEAR, NEVER_TAP, BACK, ASK_USER)
    }
}

/**
 * An extra template image of a step (MaaFramework TemplateMatch with several templates).
 * [cropFile] is the stored image in the storyboard folder, [region] where it sits on the
 * reference frame (its own size; the step polygon describes the first template).
 */
data class AltTemplate(val cropFile: String, val region: NRect) {
    fun toJson(): Map<String, Any?> = linkedMapOf("crop" to cropFile, "region" to region.toJson())

    companion object {
        fun fromJson(any: Any?): AltTemplate? {
            val o = asObj(any) ?: return null
            val crop = o.strOrNull("crop")?.takeIf { it.isNotBlank() } ?: return null
            val region = NRect.fromJson(o["region"]) ?: return null
            return AltTemplate(crop, region)
        }
    }
}

data class Step(
    val id: String,
    val name: String,
    val instruction: Instruction,
    /** Freeform polygon in full-frame normalized coordinates. */
    val polygon: List<NPoint>,
    val threshold: Double = 0.65,
    val risk: RiskTier = RiskTier.NAVIGATION,
    /** Expected text near the region (from accessibility or typed by the user). */
    val text: String? = null,
    val pre: List<WaitCondition> = emptyList(),
    val post: List<WaitCondition> = emptyList(),
    /** Gesture recorded in teach mode (Tap/Swipe/Hold); overrides the default for the instruction. */
    val gesture: Action? = null,
    val cropFile: String? = null,
    val frameFile: String? = null,
    val afterFile: String? = null,
    val lastScore: Double? = null,
    val createdAtMs: Long = 0,
    /** Optional search area (normalized): the keyframe may be found anywhere inside it (imported packages). */
    val roi: NRect? = null,
    /** Free note shown in the sandbox, e.g. "UNSUPPORTED: recognition Custom" for imported nodes. */
    val note: String? = null,
    /** Accessibility texts teach mode saw before/after the step (null: not recorded, e.g. older storyboards). */
    val recordedTexts: RecordedTexts? = null,
    /** Further templates besides [cropFile]; the step is recognized by the best-scoring one. */
    val altTemplates: List<AltTemplate> = emptyList()
) {
    val region: NRect get() = Polygon.bounds(polygon)

    /** The action this step would perform, or null for observe-only steps. */
    fun plannedAction(): Action? = when (instruction) {
        Instruction.TAP_CENTER -> gesture as? Action.Tap ?: Action.Tap(region.centerX, region.centerY)
        Instruction.BACK -> Action.Back
        Instruction.SWIPE -> gesture?.takeIf { it is Action.Swipe || it is Action.MultiSwipe }
        Instruction.HOLD -> gesture as? Action.Hold
        Instruction.HOME -> Action.Home
        Instruction.INPUT_TEXT -> gesture as? Action.SetText
        Instruction.START_APP -> gesture as? Action.LaunchApp
        Instruction.RECENTS -> Action.Recents
        Instruction.NOTIFICATIONS -> Action.Notifications
        Instruction.WAIT_APPEAR, Instruction.WAIT_DISAPPEAR, Instruction.NEVER_TAP, Instruction.ASK_USER -> null
    }

    /**
     * True for actions whose target depends on where things are on the current screen
     * (coordinates or a focused field): tap, hold, swipe, input text. Back/Home/Recents/
     * Notifications and Start app do the same thing on any screen.
     */
    val screenDependent: Boolean get() = instruction in SCREEN_DEPENDENT

    /**
     * Auto-run gate for a step *without* a keyframe template: a screen-dependent action needs a
     * strong observable precondition (text / colour / keyframe), otherwise it would tap blind
     * on an unrecognized screen. Observe-only, ask-user and screen-independent steps pass.
     */
    fun blindActBlocked(): Boolean =
        plannedAction() != null && screenDependent && pre.none { it.isStrongEvidence() }

    /**
     * `recorded_texts` and `alt_templates` are written only when present, so older steps
     * serialize exactly as before (and older app versions simply ignore the extra templates).
     */
    fun toJson(): Map<String, Any?> = linkedMapOf<String, Any?>(
        "id" to id,
        "name" to name,
        "instruction" to instruction.wire,
        "polygon" to Polygon.toJson(polygon),
        "threshold" to r4(threshold),
        "risk" to risk.wire,
        "text" to text,
        "pre" to pre.map { it.toJson() },
        "post" to post.map { it.toJson() },
        "gesture" to gesture?.toJson(),
        "crop" to cropFile,
        "frame" to frameFile,
        "after" to afterFile,
        "last_score" to lastScore?.let { r4(it) },
        "created_ms" to createdAtMs,
        "roi" to roi?.toJson(),
        "note" to note
    ).also { m ->
        recordedTexts?.let { m["recorded_texts"] = it.toJson() }
        if (altTemplates.isNotEmpty()) m["alt_templates"] = altTemplates.map { it.toJson() }
    }

    companion object {
        /** See [screenDependent] (checked against the instruction enum, exhaustively in tests). */
        val SCREEN_DEPENDENT = setOf(Instruction.TAP_CENTER, Instruction.HOLD, Instruction.SWIPE, Instruction.INPUT_TEXT)

        /** Preconditions that actually identify the screen (not just time, stability or package). */
        private fun WaitCondition.isStrongEvidence(): Boolean =
            this is WaitCondition.TextVisible || this is WaitCondition.ColorMatch || this is WaitCondition.KeyframeVisible

        fun fromJson(o: JObj): Step = Step(
            id = o.str("id").also { require(it.isNotEmpty()) { "step needs id" } },
            name = o.str("name", "step"),
            instruction = Instruction.fromWire(o.strOrNull("instruction")),
            polygon = Polygon.fromJson(o.list("polygon")),
            threshold = o.num("threshold", 0.65),
            risk = RiskTier.fromWire(o.strOrNull("risk")),
            text = o.strOrNull("text"),
            pre = o.objList("pre").map { WaitCondition.fromJson(it) },
            post = o.objList("post").map { WaitCondition.fromJson(it) },
            gesture = o.obj("gesture")?.let { Action.fromJson(it) },
            cropFile = o.strOrNull("crop"),
            frameFile = o.strOrNull("frame"),
            afterFile = o.strOrNull("after"),
            lastScore = o.numOrNull("last_score"),
            createdAtMs = o.long("created_ms", 0),
            roi = NRect.fromJson(o["roi"]),
            note = o.strOrNull("note"),
            recordedTexts = RecordedTexts.fromJson(o["recorded_texts"]),
            altTemplates = o.list("alt_templates").mapNotNull { AltTemplate.fromJson(it) }
        )

        /** Sensible default pre/post conditions for an instruction. */
        fun defaultConditions(id: String, instruction: Instruction, threshold: Double, text: String?): Pair<List<WaitCondition>, List<WaitCondition>> {
            val visible = WaitCondition.KeyframeVisible(id, threshold)
            val textCond = text?.takeIf { it.isNotBlank() }?.let { WaitCondition.TextVisible(it) }
            val stable = WaitCondition.FrameStable()
            return when (instruction) {
                Instruction.TAP_CENTER, Instruction.BACK, Instruction.SWIPE, Instruction.HOLD,
                Instruction.HOME, Instruction.INPUT_TEXT, Instruction.START_APP,
                Instruction.RECENTS, Instruction.NOTIFICATIONS ->
                    listOfNotNull(visible, textCond) to listOf(stable)
                Instruction.WAIT_APPEAR -> listOf(visible) to emptyList()
                Instruction.WAIT_DISAPPEAR -> listOf(WaitCondition.KeyframeGone(id)) to emptyList()
                Instruction.NEVER_TAP -> emptyList<WaitCondition>() to emptyList()
                Instruction.ASK_USER -> listOf(visible) to emptyList()
            }
        }
    }
}

/** An explicit edge. [kind] is "next", "interrupt" or "on_error" (MaaFramework semantics). */
data class GraphLink(val from: String, val to: String, val kind: String = KIND_NEXT) {
    fun toJson(): List<String> = listOf(from, to, kind)

    companion object {
        const val KIND_NEXT = "next"
        const val KIND_INTERRUPT = "interrupt"
        const val KIND_ERROR = "on_error"

        fun fromJson(any: Any?): GraphLink? {
            val l = any as? List<*> ?: return null
            if (l.size < 2) return null
            return GraphLink(l[0] as? String ?: return null, l[1] as? String ?: return null, (l.getOrNull(2) as? String) ?: KIND_NEXT)
        }
    }
}

/**
 * A storyboard: steps plus edges. Without explicit [links] the edges are the linear chain
 * step[i] → step[i+1]; imported packages carry explicit links (next / interrupt / on_error), and
 * the first step is the entry. A step's postconditions plus the next step's preconditions define
 * the transition. [timings] holds observed transition durations per step id (learned wait bounds);
 * [report] holds importer notes (unsupported nodes etc.) shown in the sandbox.
 */
data class StoryboardGraph(
    val id: String,
    val name: String,
    val source: String = "keyframe",
    val steps: List<Step> = emptyList(),
    val timings: Map<String, List<Long>> = emptyMap(),
    val createdAtMs: Long = 0,
    val updatedAtMs: Long = 0,
    val links: List<GraphLink> = emptyList(),
    val report: List<String> = emptyList(),
    /** Installed package this mode came from (null for local storyboards). */
    val packageId: String? = null
) {
    val edges: List<Pair<String, String>>
        get() = if (links.isNotEmpty()) links.map { it.from to it.to } else steps.zipWithNext { a, b -> a.id to b.id }

    val isBranching: Boolean get() = links.isNotEmpty()

    fun step(id: String): Step? = steps.firstOrNull { it.id == id }

    /** Ordered successors of [id] for an edge kind; linear graphs have one implicit "next". */
    fun successors(id: String, kind: String = GraphLink.KIND_NEXT): List<String> {
        if (links.isEmpty()) {
            if (kind != GraphLink.KIND_NEXT) return emptyList()
            val i = steps.indexOfFirst { it.id == id }
            return if (i >= 0 && i + 1 < steps.size) listOf(steps[i + 1].id) else emptyList()
        }
        return links.filter { it.from == id && it.kind == kind }.map { it.to }
    }

    fun waitBounds(): WaitBounds = WaitBounds().also { wb ->
        for ((k, v) in timings) v.forEach { wb.record(k, it) }
    }

    fun withTiming(stepId: String, durationMs: Long): StoryboardGraph {
        val l = (timings[stepId] ?: emptyList()) + durationMs
        return copy(timings = timings + (stepId to l.takeLast(20)))
    }

    fun toJson(): Map<String, Any?> = linkedMapOf(
        "id" to id,
        "name" to name,
        "source" to source,
        "steps" to steps.map { it.toJson() },
        "edges" to edges.map { listOf(it.first, it.second) },
        "timings" to timings,
        "created_ms" to createdAtMs,
        "updated_ms" to updatedAtMs,
        "links" to links.map { it.toJson() },
        "report" to report,
        "package" to packageId
    )

    companion object {
        fun fromJson(o: JObj): StoryboardGraph = StoryboardGraph(
            id = o.str("id"),
            name = o.str("name", "storyboard"),
            source = o.str("source", "keyframe"),
            steps = o.objList("steps").map { Step.fromJson(it) },
            timings = (o.obj("timings") ?: emptyMap()).mapValues { e ->
                (e.value as? List<*>)?.mapNotNull { (it as? Number)?.toLong() } ?: emptyList()
            },
            createdAtMs = o.long("created_ms", 0),
            updatedAtMs = o.long("updated_ms", 0),
            links = o.list("links").mapNotNull { GraphLink.fromJson(it) },
            report = o.strList("report"),
            packageId = o.strOrNull("package")
        )
    }
}

/** A graph edit, coming from the manual editor or from an agent correction via chat. */
sealed class PatchOp {
    abstract fun toJson(): Map<String, Any?>

    data class SetThreshold(val step: String, val value: Double) : PatchOp() {
        override fun toJson() = mapOf("op" to "set_threshold", "step" to step, "value" to value)
    }
    data class SetInstruction(val step: String, val value: Instruction) : PatchOp() {
        override fun toJson() = mapOf("op" to "set_instruction", "step" to step, "value" to value.wire)
    }
    data class SetText(val step: String, val value: String?) : PatchOp() {
        override fun toJson() = mapOf("op" to "set_text", "step" to step, "value" to value)
    }
    data class SetRisk(val step: String, val value: RiskTier) : PatchOp() {
        override fun toJson() = mapOf("op" to "set_risk", "step" to step, "value" to value.wire)
    }
    data class Rename(val step: String, val value: String) : PatchOp() {
        override fun toJson() = mapOf("op" to "rename", "step" to step, "value" to value)
    }
    data class Move(val step: String, val index: Int) : PatchOp() {
        override fun toJson() = mapOf("op" to "move", "step" to step, "index" to index)
    }
    data class Delete(val step: String) : PatchOp() {
        override fun toJson() = mapOf("op" to "delete", "step" to step)
    }
    data class SetRegion(val step: String, val polygon: List<NPoint>) : PatchOp() {
        override fun toJson() = mapOf("op" to "set_region", "step" to step, "polygon" to Polygon.toJson(polygon))
    }
    data class SetConditions(val step: String, val pre: List<WaitCondition>?, val post: List<WaitCondition>?) : PatchOp() {
        override fun toJson() = mapOf(
            "op" to "set_conditions", "step" to step,
            "pre" to pre?.map { it.toJson() }, "post" to post?.map { it.toJson() }
        )
    }

    companion object {
        fun fromJson(o: JObj): PatchOp {
            val step = o.str("step")
            require(step.isNotEmpty()) { "patch op needs 'step'" }
            return when (val op = o.str("op")) {
                "set_threshold" -> SetThreshold(step, o.num("value", Double.NaN).also {
                    require(it in SimilarityEngine.CANDIDATE_FLOOR..1.0) { "threshold must be within 0.40..1.0" }
                })
                "set_instruction" -> SetInstruction(step, Instruction.fromWire(o.strOrNull("value")))
                "set_text" -> SetText(step, o.strOrNull("value"))
                "set_risk" -> SetRisk(step, RiskTier.fromWire(o.strOrNull("value")))
                "rename" -> Rename(step, o.str("value", step))
                "move" -> Move(step, o.int("index", -1))
                "delete" -> Delete(step)
                "set_region" -> SetRegion(step, Polygon.fromJson(o.list("polygon")).also {
                    require(it.size >= 3) { "polygon needs at least 3 points" }
                })
                "set_conditions" -> SetConditions(
                    step,
                    if (o.containsKey("pre")) o.objList("pre").map { WaitCondition.fromJson(it) } else null,
                    if (o.containsKey("post")) o.objList("post").map { WaitCondition.fromJson(it) } else null
                )
                else -> throw IllegalArgumentException("unknown patch op '$op'")
            }
        }
    }
}

object GraphPatcher {
    /** Applies all ops or throws IllegalArgumentException (the graph is left untouched). */
    fun apply(graph: StoryboardGraph, ops: List<PatchOp>, nowMs: Long): StoryboardGraph {
        var steps = graph.steps.toMutableList()
        val deleted = mutableSetOf<String>()
        for (op in ops) {
            val stepId = when (op) {
                is PatchOp.SetThreshold -> op.step
                is PatchOp.SetInstruction -> op.step
                is PatchOp.SetText -> op.step
                is PatchOp.SetRisk -> op.step
                is PatchOp.Rename -> op.step
                is PatchOp.Move -> op.step
                is PatchOp.Delete -> op.step
                is PatchOp.SetRegion -> op.step
                is PatchOp.SetConditions -> op.step
            }
            val i = steps.indexOfFirst { it.id == stepId }
            require(i >= 0) { "no step '$stepId'" }
            val s = steps[i]
            when (op) {
                is PatchOp.SetThreshold -> steps[i] = s.copy(
                    threshold = op.value,
                    pre = s.pre.map { if (it is WaitCondition.KeyframeVisible && it.stepId == s.id) it.copy(minScore = op.value) else it }
                )
                is PatchOp.SetInstruction -> {
                    var (pre, post) = Step.defaultConditions(s.id, op.value, s.threshold, s.text)
                    if (s.cropFile == null) {
                        // No keyframe image (imported OCR/text steps, no-screenshot devices): a
                        // keyframe condition could never be met, so keep only observable ones.
                        pre = pre.filterNot { it is WaitCondition.KeyframeVisible || it is WaitCondition.KeyframeGone }
                        post = post.filterNot { it is WaitCondition.KeyframeVisible || it is WaitCondition.KeyframeGone }
                    }
                    // Colour conditions (imported ColorMatch) are the step's recognition; keep them
                    // so a changed instruction never acts without it.
                    if (op.value != Instruction.NEVER_TAP) pre = s.pre.filterIsInstance<WaitCondition.ColorMatch>() + pre
                    steps[i] = s.copy(instruction = op.value, pre = pre, post = post)
                }
                is PatchOp.SetText -> {
                    // Text conditions follow the text: the old expected text must not stay required.
                    val newText = op.value?.trim()?.takeIf { it.isNotEmpty() }
                    val old = s.text
                    fun swap(l: List<WaitCondition>) = l.mapNotNull { c ->
                        when {
                            c is WaitCondition.TextVisible && c.text == old -> newText?.let { WaitCondition.TextVisible(it) }
                            c is WaitCondition.TextGone && c.text == old -> newText?.let { WaitCondition.TextGone(it) }
                            else -> c
                        }
                    }.distinct()
                    var pre = swap(s.pre)
                    val acts = s.plannedAction() != null
                    if (newText != null && acts && pre.none { it is WaitCondition.TextVisible && it.text == newText }) {
                        pre = pre + WaitCondition.TextVisible(newText)
                    }
                    steps[i] = s.copy(text = newText, pre = pre, post = swap(s.post))
                }
                is PatchOp.SetRisk -> steps[i] = s.copy(risk = op.value)
                is PatchOp.Rename -> steps[i] = s.copy(name = op.value)
                is PatchOp.Move -> {
                    require(op.index in steps.indices) { "index ${op.index} out of range" }
                    steps.removeAt(i)
                    steps.add(op.index, s)
                }
                is PatchOp.Delete -> { steps.removeAt(i); deleted.add(s.id) }
                is PatchOp.SetRegion -> steps[i] = s.copy(polygon = op.polygon)
                is PatchOp.SetConditions -> steps[i] = s.copy(pre = op.pre ?: s.pre, post = op.post ?: s.post)
            }
            steps = steps.toMutableList()
        }
        val links = graph.links.filter { it.from !in deleted && it.to !in deleted }
        return graph.copy(steps = steps, links = links, updatedAtMs = nowMs)
    }
}

data class GraphVersion(val version: Int, val note: String, val timeMs: Long, val graph: StoryboardGraph) {
    fun toJson(): Map<String, Any?> = linkedMapOf("version" to version, "note" to note, "time_ms" to timeMs, "graph" to graph.toJson())

    companion object {
        fun fromJson(o: JObj) = GraphVersion(
            o.int("version", 1), o.str("note"), o.long("time_ms", 0),
            StoryboardGraph.fromJson(o.obj("graph") ?: throw IllegalArgumentException("version needs graph"))
        )
    }
}

/** Current graph + linear version history with undo. */
class GraphHistory(current: GraphVersion, previous: List<GraphVersion> = emptyList(), private val cap: Int = 50) {
    var current: GraphVersion = current
        private set
    private val previous = previous.toMutableList()

    val graph: StoryboardGraph get() = current.graph
    val versions: List<GraphVersion> get() = previous + current

    fun commit(graph: StoryboardGraph, note: String, nowMs: Long): GraphVersion {
        previous.add(current)
        while (previous.size > cap) previous.removeAt(0)
        current = GraphVersion(current.version + 1, note, nowMs, graph.copy(updatedAtMs = nowMs))
        return current
    }

    fun applyPatch(ops: List<PatchOp>, note: String, nowMs: Long): GraphVersion =
        commit(GraphPatcher.apply(graph, ops, nowMs), note, nowMs)

    /** Restores the previous graph as a new version (history stays linear). Returns false if none. */
    fun undo(nowMs: Long): Boolean {
        val prev = previous.removeLastOrNull() ?: return false
        // updatedAt moves forward so "newer wins" (backup merge) sees the undo as the latest edit.
        current = GraphVersion(current.version + 1, "undo → v${prev.version}", nowMs, prev.graph.copy(updatedAtMs = nowMs))
        return true
    }

    fun toJson(): Map<String, Any?> = linkedMapOf(
        "format" to 1,
        "current" to current.toJson(),
        "history" to previous.map { it.toJson() }
    )

    companion object {
        fun create(graph: StoryboardGraph, nowMs: Long) = GraphHistory(GraphVersion(1, "created", nowMs, graph))

        fun fromJson(o: JObj): GraphHistory = GraphHistory(
            GraphVersion.fromJson(o.obj("current") ?: throw IllegalArgumentException("missing current")),
            o.objList("history").map { GraphVersion.fromJson(it) }
        )
    }
}
