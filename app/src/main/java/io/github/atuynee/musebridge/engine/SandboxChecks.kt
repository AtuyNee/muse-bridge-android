package io.github.atuynee.musebridge.engine

/**
 * Accessibility texts seen around a taught step, so the preview sandbox can check text
 * conditions offline. [before] is the screen when the gesture happened, [after] the screen once
 * it settled (null when it could not be observed, e.g. the app left the allowlist).
 *
 * Bounded on purpose: at most [MAX_COUNT] distinct texts per side, each cut to [MAX_LEN]
 * characters. Password fields are never read (the caller passes
 * `TreeSerializer.textNodes`, which skips them), and share packages always drop this field.
 */
data class RecordedTexts(val before: List<TextNode>, val after: List<TextNode>?) {
    fun toJson(): Map<String, Any?> = linkedMapOf(
        "before" to before.map { nodeJson(it) },
        "after" to after?.map { nodeJson(it) }
    )

    companion object {
        const val MAX_COUNT = 40
        const val MAX_LEN = 80

        /** Dedupes, trims and caps raw texts (first [MAX_COUNT] distinct ones, screen order). */
        fun bound(nodes: List<TextNode>): List<TextNode> {
            val seen = HashSet<String>()
            val out = ArrayList<TextNode>()
            for (n in nodes) {
                val t = n.text.trim().take(MAX_LEN)
                if (t.isEmpty() || !seen.add(t)) continue
                out.add(TextNode(t, n.bounds))
                if (out.size >= MAX_COUNT) break
            }
            return out
        }

        fun capture(before: List<TextNode>, after: List<TextNode>?) = RecordedTexts(bound(before), after?.let { bound(it) })

        private fun nodeJson(n: TextNode): Map<String, Any?> = linkedMapOf("t" to n.text, "b" to n.bounds.toJson())

        private fun nodesFrom(l: List<Any?>): List<TextNode> = bound(l.mapNotNull { asObj(it) }.mapNotNull { o ->
            val t = o.strOrNull("t") ?: return@mapNotNull null
            TextNode(t, NRect.fromJson(o["b"]) ?: NRect.FULL)
        })

        /** Null when absent (storyboards recorded before this field existed). */
        fun fromJson(any: Any?): RecordedTexts? {
            val o = asObj(any) ?: return null
            return RecordedTexts(nodesFrom(o.list("before")), if (o["after"] is List<*>) nodesFrom(o.list("after")) else null)
        }
    }
}

/**
 * Replay-time text checks: a step's text conditions (pre on the "before" texts, post on the
 * "after" texts) and the risky-tier text requirement, evaluated against what teach mode
 * recorded. Steps without recorded texts report [Report.recorded] = false and nothing is judged.
 */
object ReplayTextCheck {
    /** [ok] null: cannot be judged from the recording (e.g. no "after" texts). */
    data class Item(val label: String, val ok: Boolean?)

    data class Report(val recorded: Boolean, val items: List<Item>) {
        /** null = nothing to judge (or no recording); false if any item failed. */
        val passed: Boolean?
            get() = when {
                !recorded || items.isEmpty() -> null
                items.any { it.ok == false } -> false
                items.all { it.ok == true } -> true
                else -> null
            }

        fun verdict(): String = when {
            !recorded -> "NOT CHECKED (old recording without texts; text is checked only live)"
            items.isEmpty() -> "no text conditions"
            else -> when (passed) {
                true -> "PASS"
                false -> "FAIL"
                null -> "PARTIAL (some checks need data the recording lacks)"
            }
        }
    }

    private fun mark(ok: Boolean?) = when (ok) { true -> "✓"; false -> "✗"; null -> "?" }

    fun describe(item: Item) = "${mark(item.ok)} ${item.label}"

    /**
     * [match] is the replay match of the step's keyframe scored with the recorded "before" texts
     * (null for steps without an image); the risky check then uses its `textMatched` exactly like
     * a live run. Without a match the expected text must appear among the recorded texts.
     */
    fun evaluate(step: Step, match: MatchResult? = null): Report {
        val rec = step.recordedTexts ?: return Report(false, emptyList())
        val tracker = ConditionTracker(emptyList(), 0, 0)
        val items = mutableListOf<Item>()
        fun check(phase: String, c: WaitCondition, texts: List<TextNode>?) {
            if (c !is WaitCondition.TextVisible && c !is WaitCondition.TextGone) return
            val ok = texts?.let { tracker.isSatisfied(c, Observation(0, it.map { n -> n.text })) }
            items.add(Item("$phase: ${c.describe()}" + if (texts == null) " (no after texts recorded)" else "", ok))
        }
        step.pre.forEach { check("pre", it, rec.before) }
        step.post.forEach { check("post", it, rec.after) }
        if (step.risk.requiresText) {
            val expected = step.text?.takeIf { it.isNotBlank() }
            val ok = when {
                expected == null -> false
                match != null -> match.textMatched
                else -> rec.before.any { SimilarityEngine.textSimilarity(expected, it.text) >= SimilarityEngine.TEXT_MATCH }
            }
            items.add(Item("risky: expected text " + (expected?.let { "\"$it\"" } ?: "(none set)") + " on screen", ok))
        }
        return Report(true, items)
    }
}

/** Which steps shadow mode can evaluate on a live frame, and the colour check it shows. */
object ShadowPlan {
    enum class Kind { KEYFRAME, COLOR, KEYFRAME_AND_COLOR }

    data class Entry(val step: Step, val kind: Kind) {
        val colors: List<WaitCondition.ColorMatch> get() = colorConditions(step)
    }

    fun colorConditions(s: Step): List<WaitCondition.ColorMatch> = s.pre.filterIsInstance<WaitCondition.ColorMatch>()

    /** Steps with a keyframe image ([keyframeIds]) and/or a colour precondition, in graph order. */
    fun entries(g: StoryboardGraph, keyframeIds: Set<String>): List<Entry> = g.steps.mapNotNull { s ->
        val kf = s.id in keyframeIds
        val col = colorConditions(s).isNotEmpty()
        when {
            kf && col -> Entry(s, Kind.KEYFRAME_AND_COLOR)
            kf -> Entry(s, Kind.KEYFRAME)
            col -> Entry(s, Kind.COLOR)
            else -> null
        }
    }

    data class ColorCheck(val condition: WaitCondition.ColorMatch, val pixels: Int, val required: Int, val fraction: Double, val matched: Boolean) {
        fun describe(): String = (if (matched) "matched" else "NOT matched") +
            " · %.4f%% of frame (need %s %.4f%%)".format(fraction * 100, if (condition.inverse) "<" else "≥", condition.minFraction * 100)
    }

    fun evaluate(c: WaitCondition.ColorMatch, frame: Raster): ColorCheck {
        val n = frame.countInRanges(c.roi, c.ranges)
        val req = c.required(frame.width, frame.height)
        return ColorCheck(c, n, req, n.toDouble() / (frame.width.toLong() * frame.height), (n >= req) != c.inverse)
    }

    /**
     * One step's shadow verdict. [colors] is null when a colour step had no frame to check.
     * [acting]: the keyframe decision is ACT (when the step has one) and every colour check
     * matched (when it has any). [rank] orders candidates: keyframe score, else 1/0 for colour.
     */
    data class Judgement(
        val entry: Entry,
        val match: MatchResult?,
        val colors: List<ColorCheck>?,
        val acting: Boolean,
        val rank: Double,
        val reason: String
    )

    fun judge(e: Entry, match: MatchResult?, decision: Decision?, frame: Raster?): Judgement {
        val wantColor = e.colors.isNotEmpty()
        val colors = if (!wantColor) emptyList() else frame?.let { f -> e.colors.map { evaluate(it, f) } }
        val colorOk = colors?.all { it.matched }
        val keyframeOk = e.kind == Kind.COLOR || decision?.verdict == Verdict.ACT
        val reason = when {
            !keyframeOk -> decision?.reason ?: "keyframe not scored"
            colors == null -> "no screenshot for the colour check"
            colorOk == false -> "colour not matched"
            else -> "ok"
        }
        val acting = keyframeOk && colorOk == true
        val rank = match?.score ?: if (colorOk == true) 1.0 else 0.0
        return Judgement(e, match, colors, acting, rank, reason)
    }

    /** The step shadow mode marks: actionable steps only, acting ones first, then by [Judgement.rank]. */
    fun best(judgements: List<Judgement>): Judgement? =
        judgements.filter { it.entry.step.plannedAction() != null }
            .maxWithOrNull(compareBy<Judgement>({ it.acting }, { it.rank }))
}
