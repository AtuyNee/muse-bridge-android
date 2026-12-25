package io.github.atuynee.musebridge.engine

enum class ReportLevel { INFO, WARN, UNSUPPORTED, ERROR }

data class ImportNote(val level: ReportLevel, val node: String?, val message: String) {
    fun line(): String = level.name + (node?.let { " [$it]" } ?: "") + ": " + message
}

/** One imported mode: a storyboard graph plus, per step id, the template image path (relative to `image/`). */
data class ImportedMode(val graph: StoryboardGraph, val templates: Map<String, String>)

data class MaaImportResult(val modes: List<ImportedMode>, val notes: List<ImportNote>) {
    val unsupported: Int get() = notes.count { it.level == ReportLevel.UNSUPPORTED }
    val errors: Int get() = notes.count { it.level == ReportLevel.ERROR }
}

/**
 * Imports MaaFramework pipeline JSON (both the flat v1 style and the v2 `{"type","param"}` style)
 * into Muse Bridge storyboard graphs. This is a declarative *mapping*, not an embedded
 * MaaFramework: supported recognitions/actions become storyboard steps, `next` / `interrupt` /
 * `on_error` become graph links, and everything else becomes a clearly marked placeholder step
 * (instruction "ask user", note "UNSUPPORTED …") plus a report line — nothing is skipped silently.
 *
 * Coordinates (`roi`, `target`, `begin`, `end`) are pixels in the package's reference resolution
 * (MaaFramework default 1280×720) and are normalized to 0..1.
 */
object MaaImporter {
    const val MAX_NODES_PER_MODE = 500

    private val LIST_KINDS = listOf(
        "next" to GraphLink.KIND_NEXT,
        "interrupt" to GraphLink.KIND_INTERRUPT,
        "on_error" to GraphLink.KIND_ERROR
    )

    /**
     * Merges pipeline files (path → JSON text) in path order. A node defined again later has its
     * fields overridden (MaaFramework resource-bundle override semantics, field level).
     */
    fun parsePipelines(files: Map<String, String>, notes: MutableList<ImportNote>): Map<String, JObj> {
        val nodes = LinkedHashMap<String, JObj>()
        for ((path, text) in files.toSortedMap()) {
            val obj = try {
                Json.parseObject(stripJsonComments(text))
            } catch (e: IllegalArgumentException) {
                notes.add(ImportNote(ReportLevel.ERROR, null, "$path: ${e.message}"))
                continue
            }
            for ((name, def) in obj) {
                if (name.startsWith("$")) continue
                val d = asObj(def)
                if (d == null) {
                    notes.add(ImportNote(ReportLevel.WARN, name, "$path: node is not an object; ignored"))
                    continue
                }
                nodes[name] = (nodes[name] ?: emptyMap()) + d
            }
        }
        return nodes
    }

    /** Entries from a MaaFramework `interface.json` (`"task": [{"name", "entry"}]`). */
    fun entriesFromInterface(o: JObj): List<PackageEntry> =
        o.objList("task").mapNotNull { t ->
            val entry = t.str("entry")
            if (entry.isEmpty()) null else PackageEntry(t.str("name", entry), entry)
        }

    /** Nodes nobody links to — used as entries when a package declares none. */
    fun roots(nodes: Map<String, JObj>): List<String> {
        val referenced = nodes.values.flatMap { d -> LIST_KINDS.flatMap { (k, _) -> names(d[k]).map { cleanName(it).first } } }.toSet()
        return nodes.keys.filter { it !in referenced && nodes[it]?.get("enabled") != false }
    }

    fun import(
        nodes: Map<String, JObj>,
        entries: List<PackageEntry>,
        resolution: Pair<Int, Int>,
        templateSize: (String) -> Pair<Int, Int>?,
        nowMs: Long,
        idPrefix: String = "maa"
    ): MaaImportResult {
        val globalNotes = mutableListOf<ImportNote>()
        var useEntries = entries
        if (useEntries.isEmpty()) {
            val r = roots(nodes).sorted().take(20)
            useEntries = r.map { PackageEntry(it, it) }
            globalNotes.add(ImportNote(ReportLevel.WARN, null, "package declares no entries; using ${r.size} root node(s) as modes"))
        }
        val modes = mutableListOf<ImportedMode>()
        useEntries.forEachIndexed { index, entry ->
            val notes = mutableListOf<ImportNote>()
            if (nodes[entry.entry] == null) {
                globalNotes.add(ImportNote(ReportLevel.ERROR, entry.entry, "entry node of '${entry.name}' does not exist"))
                return@forEachIndexed
            }
            val order = reachable(entry.entry, nodes, notes)
            val ids = order.mapIndexed { i, n -> n to "n$i" }.toMap()
            val steps = mutableListOf<Step>()
            val templates = mutableMapOf<String, String>()
            val links = mutableListOf<GraphLink>()
            for (name in order) {
                val def = nodes.getValue(name)
                val id = ids.getValue(name)
                val (step, tpl) = convert(name, def, id, resolution, templateSize, notes, nowMs)
                steps.add(step)
                if (tpl != null) templates[id] = tpl
                if (step.note?.startsWith("StopTask") == true) continue
                for ((key, kind) in LIST_KINDS) {
                    for (raw in names(def[key])) {
                        val target = cleanName(raw).first
                        ids[target]?.let { links.add(GraphLink(id, it, kind)) }
                    }
                }
            }
            if (nodes.values.any { it.containsKey("pre_delay") || it.containsKey("post_delay") }) {
                notes.add(ImportNote(ReportLevel.INFO, null, "pre_delay/post_delay are replaced by condition-based waits (frame stable, learned bounds)"))
            }
            val graph = StoryboardGraph(
                id = "$idPrefix$index",
                name = entry.name,
                source = "maa",
                steps = steps,
                links = links,
                report = (globalNotes + notes).map { it.line() },
                createdAtMs = nowMs,
                updatedAtMs = nowMs
            )
            modes.add(ImportedMode(graph, templates))
            globalNotes.addAll(notes.filter { it.level != ReportLevel.INFO })
        }
        return MaaImportResult(modes, globalNotes.distinct())
    }

    private fun reachable(entry: String, nodes: Map<String, JObj>, notes: MutableList<ImportNote>): List<String> {
        val order = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        val queue = ArrayDeque<String>()
        queue.addLast(entry)
        seen.add(entry)
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (order.size >= MAX_NODES_PER_MODE) {
                notes.add(ImportNote(ReportLevel.WARN, null, "mode truncated at $MAX_NODES_PER_MODE nodes"))
                break
            }
            order.add(n)
            val def = nodes.getValue(n)
            for ((key, _) in LIST_KINDS) {
                for (raw in names(def[key])) {
                    val (target, prefixNote) = cleanName(raw)
                    if (prefixNote != null) notes.add(ImportNote(ReportLevel.WARN, n, prefixNote))
                    val td = nodes[target]
                    when {
                        td == null -> notes.add(ImportNote(ReportLevel.ERROR, n, "$key references missing node '$target'"))
                        td["enabled"] == false -> notes.add(ImportNote(ReportLevel.INFO, target, "disabled node; skipped like MaaFramework does"))
                        seen.add(target) -> queue.addLast(target)
                    }
                }
            }
        }
        return order
    }

    /** next/on_error entries can be a string, a list of strings, or (newer) objects with "name". */
    private fun names(v: Any?): List<String> = when (v) {
        is String -> listOf(v)
        is List<*> -> v.mapNotNull { (it as? String) ?: asObj(it)?.strOrNull("name") }
        else -> emptyList()
    }

    /** Strips node attribute prefixes like "[JumpBack]Name" (approximated as a normal link). */
    private fun cleanName(raw: String): Pair<String, String?> {
        val m = Regex("^\\[([A-Za-z]+)\\](.*)$").find(raw) ?: return raw to null
        return m.groupValues[2] to "link attribute [${m.groupValues[1]}] not supported; treated as a normal link"
    }

    private fun typeOf(v: Any?, default: String): String = when (v) {
        is String -> v
        is Map<*, *> -> (v["type"] as? String) ?: default
        else -> default
    }

    private fun param(def: JObj, block: String, key: String): Any? {
        val b = def[block]
        if (b is Map<*, *>) {
            val p = b["param"] as? Map<*, *>
            if (p != null && p.containsKey(key)) return p[key]
        }
        return def[key]
    }

    private fun first(v: Any?): Any? = if (v is List<*>) v.firstOrNull() else v

    private fun rect(v: Any?, res: Pair<Int, Int>): NRect? {
        val l = (v as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() } ?: return null
        val (w, h) = res.first.toDouble() to res.second.toDouble()
        return when (l.size) {
            4 -> if (l[2] <= 0 && l[3] <= 0) null else NRect(l[0] / w, l[1] / h, (l[0] + l[2]) / w, (l[1] + l[3]) / h).clamped()
            2 -> NRect(l[0] / w, l[1] / h, l[0] / w, l[1] / h).clamped()
            else -> null
        }
    }

    private fun offset(r: NRect, v: Any?, res: Pair<Int, Int>): NRect {
        val l = (v as? List<*>)?.mapNotNull { (it as? Number)?.toDouble() } ?: return r
        if (l.size != 4) return r
        val (w, h) = res.first.toDouble() to res.second.toDouble()
        return NRect(r.left + l[0] / w, r.top + l[1] / h, r.right + (l[0] + l[2]) / w, r.bottom + (l[1] + l[3]) / h).clamped()
    }

    private sealed class Target {
        data object Self : Target()
        data class Fixed(val r: NRect) : Target()
    }

    private fun target(v: Any?, def: JObj, name: String, res: Pair<Int, Int>, notes: MutableList<ImportNote>, what: String): Target {
        if (v == null || v == true) return Target.Self
        if (v is String) {
            notes.add(ImportNote(ReportLevel.WARN, name, "$what references node '$v'; using this node's own recognition box"))
            return Target.Self
        }
        val r = rect(v, res) ?: return Target.Self
        return Target.Fixed(offset(r, param(def, "action", "target_offset"), res))
    }

    /** `[r,g,b]` or `[[r,g,b], …]` → list of triples; null when the shape is anything else. */
    private fun colorBounds(v: Any?): List<List<Int>>? {
        fun triple(x: Any?): List<Int>? {
            val l = x as? List<*> ?: return null
            if (l.size != 3 || l.any { it !is Number }) return null
            return l.map { (it as Number).toInt() }
        }
        val l = v as? List<*> ?: return null
        if (l.isEmpty()) return null
        if (l.all { it is Number }) return triple(l)?.let { listOf(it) }
        return l.map { triple(it) ?: return null }
    }

    /**
     * MaaFramework ColorMatch → [WaitCondition.ColorMatch]. Only `method` 4 (RGB, the default) is
     * supported; `lower`/`upper` pair up into ranges (a pixel in any range counts); `count` pixels
     * at the reference resolution become a fraction of the frame. Returns the condition, or null
     * and the reason the definition cannot be imported.
     */
    private fun colorMatch(
        def: JObj, name: String, area: NRect, res: Pair<Int, Int>, inverse: Boolean, notes: MutableList<ImportNote>
    ): Pair<WaitCondition.ColorMatch?, String?> {
        val method = param(def, "recognition", "method")
        if (method != null && (method as? Number)?.toDouble() != 4.0) {
            return null to "ColorMatch method $method (only 4 = RGB is supported)"
        }
        val lower = colorBounds(param(def, "recognition", "lower"))
            ?: return null to "ColorMatch lower must be [r,g,b] or a list of [r,g,b]"
        val upper = colorBounds(param(def, "recognition", "upper"))
            ?: return null to "ColorMatch upper must be [r,g,b] or a list of [r,g,b]"
        if (lower.size != upper.size) return null to "ColorMatch has ${lower.size} lower but ${upper.size} upper bound(s)"
        val ranges = try {
            lower.indices.map { ColorRange(lower[it], upper[it]) }
        } catch (e: IllegalArgumentException) {
            return null to "ColorMatch range: ${e.message}"
        }
        val countRaw = param(def, "recognition", "count")
        val count = if (countRaw == null) 1.0 else (countRaw as? Number)?.toDouble()
            ?: return null to "ColorMatch count must be a number"
        if (count < 1) return null to "ColorMatch count must be at least 1"
        val refPixels = res.first.toDouble() * res.second
        if (count > refPixels) return null to "ColorMatch count exceeds the reference resolution"
        val roiPixels = maxOf(1.0, area.width * res.first) * maxOf(1.0, area.height * res.second)
        if (count > roiPixels + 1e-6) {
            notes.add(ImportNote(ReportLevel.WARN, name, "ColorMatch count is larger than the roi; it can never match"))
        }
        if (param(def, "recognition", "connected") == true) {
            notes.add(ImportNote(ReportLevel.WARN, name, "ColorMatch connected: true approximated by the total pixel count (looser)"))
        }
        return WaitCondition.ColorMatch(area, ranges, count / refPixels, inverse) to null
    }

    private fun convert(
        name: String, def: JObj, id: String, res: Pair<Int, Int>,
        templateSize: (String) -> Pair<Int, Int>?, notes: MutableList<ImportNote>, nowMs: Long
    ): Pair<Step, String?> {
        val rec = typeOf(def["recognition"], "DirectHit")
        val act = typeOf(def["action"], "DoNothing")
        val inverse = def["inverse"] == true
        var roi = rect(param(def, "recognition", "roi"), res)
        if (param(def, "recognition", "roi") is String) {
            notes.add(ImportNote(ReportLevel.WARN, name, "roi references another node; searching the whole screen"))
        }
        val area = roi ?: NRect.FULL
        var polygon = Polygon.rect(area)
        var searchRoi: NRect? = null
        var text: String? = null
        var threshold = RiskTier.NAVIGATION.threshold
        var template: String? = null
        val pre = mutableListOf<WaitCondition>()
        val problems = mutableListOf<String>()

        when (rec) {
            "TemplateMatch", "FeatureMatch" -> {
                if (rec == "FeatureMatch") notes.add(ImportNote(ReportLevel.WARN, name, "FeatureMatch approximated with masked template match"))
                val tpls = param(def, "recognition", "template")
                val t = first(tpls) as? String
                if (tpls is List<*> && tpls.size > 1) notes.add(ImportNote(ReportLevel.WARN, name, "${tpls.size} templates; only the first is used"))
                val size = t?.let(templateSize)
                if (t == null || size == null) {
                    problems.add("template image ${t ?: "(none)"} missing")
                } else {
                    template = t
                    val nw = size.first.toDouble() / res.first
                    val nh = size.second.toDouble() / res.second
                    polygon = Polygon.rect(NRect(area.left, area.top, minOf(1.0, area.left + nw), minOf(1.0, area.top + nh)))
                    searchRoi = area
                    val mt = (first(param(def, "recognition", "threshold")) as? Number)?.toDouble() ?: 0.7
                    threshold = mt.coerceIn(RiskTier.NAVIGATION.threshold, 0.95)
                    pre.add(if (inverse) WaitCondition.KeyframeGone(id) else WaitCondition.KeyframeVisible(id, threshold))
                }
            }
            "OCR" -> {
                val expected = first(param(def, "recognition", "expected")) as? String
                if (expected.isNullOrBlank()) {
                    notes.add(ImportNote(ReportLevel.WARN, name, "OCR without expected text: any screen counts as recognized"))
                } else {
                    text = expected
                    pre.add(if (inverse) WaitCondition.TextGone(expected) else WaitCondition.TextVisible(expected))
                    notes.add(ImportNote(ReportLevel.INFO, name, "OCR mapped to accessibility text (works only where the app exposes text; no on-device OCR)"))
                }
            }
            "ColorMatch" -> {
                val (cond, problem) = colorMatch(def, name, area, res, inverse, notes)
                if (cond == null) {
                    problems.add(problem ?: "ColorMatch definition")
                } else {
                    pre.add(cond)
                    notes.add(ImportNote(ReportLevel.INFO, name, "ColorMatch checked on a downscaled screenshot (needs Android 11+)"))
                }
            }
            "DirectHit" -> if (inverse) problems.add("inverse DirectHit never matches")
            else -> problems.add("recognition $rec")
        }

        var instruction = Instruction.WAIT_APPEAR
        var gesture: Action? = null
        var note: String? = null
        fun point(t: Target): Pair<Double, Double>? = when (t) {
            is Target.Fixed -> t.r.centerX to t.r.centerY
            Target.Self -> null
        }
        // MaaFramework acts on the box of the matched pixels; Muse Bridge only knows the roi.
        fun colorSelf(t: Target, what: String) {
            if (rec == "ColorMatch" && t == Target.Self && pre.isNotEmpty()) {
                notes.add(ImportNote(ReportLevel.WARN, name, "ColorMatch $what uses the roi centre (whole screen without roi), not the matched pixels"))
            }
        }
        when (act) {
            "DoNothing" -> instruction = Instruction.WAIT_APPEAR
            "Click" -> {
                instruction = Instruction.TAP_CENTER
                val t = target(param(def, "action", "target"), def, name, res, notes, "click target")
                point(t)?.let { gesture = Action.Tap(it.first, it.second) }
                colorSelf(t, "click")
                if (t == Target.Self && param(def, "action", "target_offset") != null) {
                    notes.add(ImportNote(ReportLevel.WARN, name, "target_offset on the recognition box is ignored"))
                }
            }
            "LongPress" -> {
                instruction = Instruction.HOLD
                val t = target(param(def, "action", "target"), def, name, res, notes, "long-press target")
                colorSelf(t, "long press")
                val p = point(t) ?: (Polygon.bounds(polygon).centerX to Polygon.bounds(polygon).centerY)
                gesture = Action.Hold(p.first, p.second, ((param(def, "action", "duration") as? Number)?.toLong() ?: 1000L).coerceIn(1, 10_000))
            }
            "Swipe" -> {
                instruction = Instruction.SWIPE
                val bt = target(param(def, "action", "begin"), def, name, res, notes, "swipe begin")
                colorSelf(bt, "swipe begin")
                val b = point(bt) ?: (Polygon.bounds(polygon).centerX to Polygon.bounds(polygon).centerY)
                val e = point(target(param(def, "action", "end"), def, name, res, notes, "swipe end"))
                if (e == null) problems.add("swipe without a fixed end point") else {
                    gesture = Action.Swipe(b.first, b.second, e.first, e.second,
                        ((param(def, "action", "duration") as? Number)?.toLong() ?: 200L).coerceIn(1, 10_000))
                }
            }
            "Key", "ClickKey" -> {
                val keys = param(def, "action", "key")
                val k = (first(keys) as? Number)?.toInt()
                when (k) {
                    4 -> instruction = Instruction.BACK
                    3 -> instruction = Instruction.HOME
                    else -> problems.add("key code $k (only 3 HOME and 4 BACK are supported)")
                }
            }
            "InputText" -> {
                val s = param(def, "action", "input_text") as? String
                if (s == null) problems.add("InputText without input_text") else {
                    instruction = Instruction.INPUT_TEXT
                    gesture = Action.SetText(s)
                }
            }
            "StartApp" -> {
                val pkg = (param(def, "action", "package") as? String)?.substringBefore('/')
                if (pkg == null || !Action.PACKAGE_RE.matches(pkg)) problems.add("StartApp without a valid package") else {
                    instruction = Instruction.START_APP
                    gesture = Action.LaunchApp(pkg)
                }
            }
            "StopTask" -> {
                instruction = Instruction.WAIT_APPEAR
                note = "StopTask: the run ends here"
            }
            "StopApp" -> problems.add("action StopApp (apps cannot be force-stopped without root)")
            else -> problems.add("action $act")
        }

        if (problems.isNotEmpty()) {
            instruction = Instruction.ASK_USER
            gesture = null
            note = "UNSUPPORTED: " + problems.joinToString("; ") + " — runner asks the user instead"
            problems.forEach { notes.add(ImportNote(ReportLevel.UNSUPPORTED, name, it)) }
            if (pre.isEmpty() && template == null) searchRoi = null
        }
        val acts = instruction != Instruction.WAIT_APPEAR && instruction != Instruction.ASK_USER
        val step = Step(
            id = id,
            name = name,
            instruction = instruction,
            polygon = polygon,
            threshold = threshold,
            risk = RiskTier.NAVIGATION,
            text = text,
            pre = pre,
            post = if (acts) listOf(WaitCondition.FrameStable()) else emptyList(),
            gesture = gesture,
            createdAtMs = nowMs,
            roi = searchRoi,
            note = note
        )
        return step to template
    }

    /** MaaFramework allows // comments in pipeline JSON; strip them outside strings. */
    fun stripJsonComments(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        var inStr = false
        while (i < s.length) {
            val c = s[i]
            if (inStr) {
                sb.append(c)
                if (c == '\\' && i + 1 < s.length) { sb.append(s[i + 1]); i += 2; continue }
                if (c == '"') inStr = false
                i++
                continue
            }
            if (c == '"') { inStr = true; sb.append(c); i++; continue }
            if (c == '/' && i + 1 < s.length && s[i + 1] == '/') {
                while (i < s.length && s[i] != '\n') i++
                continue
            }
            if (c == '/' && i + 1 < s.length && s[i + 1] == '*') {
                i += 2
                while (i + 1 < s.length && !(s[i] == '*' && s[i + 1] == '/')) i++
                i += 2
                continue
            }
            sb.append(c)
            i++
        }
        return sb.toString()
    }
}
