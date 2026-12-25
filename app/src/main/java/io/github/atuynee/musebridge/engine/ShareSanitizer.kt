package io.github.atuynee.musebridge.engine

/**
 * What leaves the phone in a share package (pure, unit tested). Always removed: recorded full
 * frames, "after" frames, recorded screen texts (teach mode), scores, package/install
 * provenance. Backups keep all of these. With [stripTexts]: captured
 * on-screen text, text conditions, input-text values, and step names that quote captured text
 * (teach mode names steps like `Taught tap #1 "…"`).
 */
object ShareSanitizer {
    fun sanitize(g: StoryboardGraph, stripTexts: Boolean): StoryboardGraph = g.copy(
        source = "share",
        packageId = null,
        // Install notes can name local files/URLs; keep only importer findings.
        report = g.report.filterNot { it.startsWith("INFO: installed from") || it.startsWith("WARN: downloaded over") },
        steps = g.steps.mapIndexed { i, s ->
            if (!stripTexts) {
                s.copy(frameFile = null, afterFile = null, lastScore = null, recordedTexts = null)
            } else {
                val captured = listOfNotNull(s.text) + (s.pre + s.post).mapNotNull {
                    (it as? WaitCondition.TextVisible)?.text ?: (it as? WaitCondition.TextGone)?.text
                }
                val leaks = s.name.contains('"') || captured.any { it.isNotBlank() && s.name.contains(it, ignoreCase = true) }
                s.copy(
                    name = if (leaks) "Step ${i + 1} (${s.instruction.label.lowercase()})" else s.name,
                    frameFile = null, afterFile = null, lastScore = null, recordedTexts = null,
                    text = null,
                    pre = s.pre.filterNot { it.isText() },
                    post = s.post.filterNot { it.isText() },
                    gesture = if (s.gesture is Action.SetText) null else s.gesture
                )
            }
        }
    )

    private fun WaitCondition.isText() = this is WaitCondition.TextVisible || this is WaitCondition.TextGone
}
