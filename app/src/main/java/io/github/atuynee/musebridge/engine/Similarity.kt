package io.github.atuynee.musebridge.engine

/**
 * Risk tiers decide how sure the engine must be before an action may run.
 * Navigation (open a menu, scroll) is cheap to undo; risky (buy, send, delete) is not and also
 * requires the expected text to match.
 */
enum class RiskTier(val wire: String, val threshold: Double, val requiresText: Boolean) {
    NAVIGATION("navigation", 0.65, false),
    NORMAL("normal", 0.75, false),
    RISKY("risky", 0.90, true);

    companion object {
        fun fromWire(s: String?): RiskTier = entries.firstOrNull { it.wire == s } ?: NAVIGATION
    }
}

data class TextNode(val text: String, val bounds: NRect)

/**
 * A user-marked keyframe region. [image] is the crop of the polygon bounds, [mask] marks the
 * polygon pixels inside it, [region] is where the crop sat on the original frame.
 */
data class Template(
    val image: Raster,
    val mask: Mask,
    val region: NRect,
    val text: String? = null,
    /**
     * When set, the template may appear anywhere inside this area (e.g. a MaaFramework `roi`);
     * position then scores 1.0 inside the area. When null, search is [region] ± the engine margin.
     */
    val searchArea: NRect? = null,
    /**
     * Further templates of the same step (MaaFramework TemplateMatch with a template list).
     * [SimilarityEngine.match] scores each and returns the best, so every consumer (conditions,
     * runner, sandbox, shadow, daemon waits) sees one score per step. Alternates have none of their own.
     */
    val alternates: List<Template> = emptyList()
)

data class SimilarityWeights(
    val template: Double = 0.55,
    val text: Double = 0.20,
    val color: Double = 0.15,
    val position: Double = 0.10
)

data class MatchResult(
    val score: Double,
    val templateScore: Double,
    val textScore: Double?,
    val colorScore: Double,
    val positionScore: Double,
    val matchedRegion: NRect,
    val textMatched: Boolean
) {
    val isCandidate: Boolean get() = score >= SimilarityEngine.CANDIDATE_FLOOR

    fun summary(): String = "score %.2f (tpl %.2f, text %s, color %.2f, pos %.2f)".format(
        score, templateScore, textScore?.let { "%.2f".format(it) } ?: "n/a", colorScore, positionScore
    )

    fun toJson(): Map<String, Any?> = linkedMapOf(
        "score" to r4(score), "template" to r4(templateScore), "text" to textScore?.let { r4(it) },
        "color" to r4(colorScore), "position" to r4(positionScore),
        "region" to matchedRegion.toJson(), "text_matched" to textMatched
    )
}

enum class Verdict { ACT, CANDIDATE, REJECT }

data class Decision(val verdict: Verdict, val threshold: Double, val reason: String)

/**
 * Weighted similarity: masked visual template + text + color + position.
 *
 * Everything that scores at least [CANDIDATE_FLOOR] stays a candidate so small visual changes
 * (a badge, a different number, a slight theme shift) are not thrown away; whether an action may
 * run is decided separately by [decide] using the risk tier.
 */
class SimilarityEngine(
    private val weights: SimilarityWeights = SimilarityWeights(),
    /** How far (in normalized units) the region may drift from where it was marked. */
    private val searchMargin: Double = 0.15,
    /** Frames are downscaled to this width before matching. */
    private val workWidth: Int = 96
) {
    companion object {
        const val CANDIDATE_FLOOR = 0.40
        const val TEXT_MATCH = 0.80

        fun normalizeText(s: String): String =
            s.lowercase().replace(Regex("[^\\p{L}\\p{N} ]+"), " ").replace(Regex("\\s+"), " ").trim()

        /** 1.0 for equal/contained text, otherwise Dice coefficient over character bigrams. */
        fun textSimilarity(a: String, b: String): Double {
            val na = normalizeText(a)
            val nb = normalizeText(b)
            if (na.isEmpty() || nb.isEmpty()) return 0.0
            if (na == nb) return 1.0
            if (na.length >= 2 && nb.contains(na)) return 0.95
            if (nb.length >= 2 && na.contains(nb)) return 0.85
            val ba = bigrams(na)
            val bb = bigrams(nb)
            if (ba.isEmpty() || bb.isEmpty()) return 0.0
            val common = ba.toMutableList()
            var hits = 0
            for (g in bb) if (common.remove(g)) hits++
            return 2.0 * hits / (ba.size + bb.size)
        }

        private fun bigrams(s: String): List<String> = (0 until s.length - 1).map { s.substring(it, it + 2) }

        /**
         * Best result across a step's templates: highest score; ties keep the earlier template
         * (the first template wins over alternates that score the same).
         */
        fun best(results: List<MatchResult>): MatchResult {
            require(results.isNotEmpty()) { "no match results" }
            var b = results[0]
            for (r in results) if (r.score > b.score) b = r
            return b
        }
    }

    /**
     * Scores [t] and each of its [Template.alternates] and returns the best. [MatchResult.matchedRegion]
     * is where the winning template was found (its own size), so taps on the recognition box
     * land on the centre of whichever template matched. Cost grows linearly with the template count.
     */
    fun match(t: Template, frame: Raster, texts: List<TextNode> = emptyList()): MatchResult {
        val f = frame.scaledToWidth(workWidth)
        if (t.alternates.isEmpty()) return matchOne(t, f, texts)
        return best((listOf(t) + t.alternates).map { matchOne(it, f, texts) })
    }

    /** [f] is the frame already scaled to the work width. */
    private fun matchOne(t: Template, f: Raster, texts: List<TextNode>): MatchResult {
        val fw = f.width
        val fh = f.height
        val tw = Math.round(t.region.width * fw).toInt().coerceIn(3, fw)
        val th = Math.round(t.region.height * fh).toInt().coerceIn(3, fh)
        val timg = t.image.scaled(tw, th)
        var tmask = t.mask.scaled(tw, th)
        if (tmask.count < 3) tmask = Mask.full(tw, th)

        val idx = IntArray(tmask.count)
        run {
            var k = 0
            for (i in tmask.bits.indices) if (tmask.bits[i]) idx[k++] = i
        }
        val n = idx.size
        val tg = DoubleArray(n)
        var tMean = 0.0
        var tr = 0.0; var tgSum = 0.0; var tb = 0.0
        for (k in 0 until n) {
            val p = timg.argb[idx[k]]
            tg[k] = Raster.luminance(p).toDouble()
            tMean += tg[k]
            tr += (p shr 16) and 0xFF; tgSum += (p shr 8) and 0xFF; tb += p and 0xFF
        }
        tMean /= n
        tr /= n; tgSum /= n; tb /= n
        var tVar = 0.0
        for (k in 0 until n) tVar += (tg[k] - tMean) * (tg[k] - tMean)
        val tStd = Math.sqrt(tVar / n)

        val area = t.searchArea
        val x0: Int
        val x1: Int
        val y0: Int
        val y1: Int
        if (area != null) {
            x0 = (area.left * fw).toInt().coerceIn(0, fw - tw)
            x1 = maxOf(x0, (area.right * fw).toInt() - tw).coerceIn(x0, fw - tw)
            y0 = (area.top * fh).toInt().coerceIn(0, fh - th)
            y1 = maxOf(y0, (area.bottom * fh).toInt() - th).coerceIn(y0, fh - th)
        } else {
            x0 = ((t.region.left - searchMargin) * fw).toInt().coerceIn(0, fw - tw)
            x1 = ((t.region.left + searchMargin) * fw).toInt().coerceIn(x0, fw - tw)
            y0 = ((t.region.top - searchMargin) * fh).toInt().coerceIn(0, fh - th)
            y1 = ((t.region.top + searchMargin) * fh).toInt().coerceIn(y0, fh - th)
        }

        var bestScore = -1.0
        var bestX = x0
        var bestY = y0
        val wg = DoubleArray(n)
        for (y in y0..y1) for (x in x0..x1) {
            var wMean = 0.0
            for (k in 0 until n) {
                val ti = idx[k]
                val px = x + ti % tw
                val py = y + ti / tw
                wg[k] = Raster.luminance(f.argb[py * fw + px]).toDouble()
                wMean += wg[k]
            }
            wMean /= n
            var cov = 0.0; var wVar = 0.0; var absDiff = 0.0
            for (k in 0 until n) {
                val dt = tg[k] - tMean
                val dw = wg[k] - wMean
                cov += dt * dw
                wVar += dw * dw
                absDiff += Math.abs(tg[k] - wg[k])
            }
            val wStd = Math.sqrt(wVar / n)
            val absScore = 1.0 - absDiff / n / 255.0
            val s = if (tStd < 4.0 || wStd < 4.0) {
                // Flat regions: NCC is undefined, fall back to absolute agreement, penalize
                // texture mismatch (flat template vs busy window or vice versa).
                val textureGap = Math.abs(tStd - wStd) / 64.0
                (absScore - textureGap).coerceIn(0.0, 1.0)
            } else {
                val ncc = cov / n / (tStd * wStd)
                0.8 * ncc.coerceAtLeast(0.0) + 0.2 * absScore
            }
            if (s > bestScore) { bestScore = s; bestX = x; bestY = y }
        }

        // Color of the best window vs template.
        var wr = 0.0; var wgc = 0.0; var wb = 0.0
        for (k in 0 until n) {
            val ti = idx[k]
            val p = f.argb[(bestY + ti / tw) * fw + bestX + ti % tw]
            wr += (p shr 16) and 0xFF; wgc += (p shr 8) and 0xFF; wb += p and 0xFF
        }
        wr /= n; wgc /= n; wb /= n
        val colorDist = Math.sqrt((wr - tr) * (wr - tr) + (wgc - tgSum) * (wgc - tgSum) + (wb - tb) * (wb - tb))
        val colorScore = (1.0 - colorDist / 441.7).coerceIn(0.0, 1.0)

        val matched = NRect(
            bestX.toDouble() / fw, bestY.toDouble() / fh,
            (bestX + tw).toDouble() / fw, (bestY + th).toDouble() / fh
        )
        val dx = matched.centerX - t.region.centerX
        val dy = matched.centerY - t.region.centerY
        val positionScore = if (area != null) {
            if (area.contains(matched.centerX, matched.centerY)) 1.0 else 0.5
        } else {
            (1.0 - Math.sqrt(dx * dx + dy * dy) / 0.25).coerceIn(0.0, 1.0)
        }

        val expected = t.text?.takeIf { it.isNotBlank() }
        var textScore: Double? = null
        if (expected != null) {
            var best = 0.0
            for (node in texts) {
                // Prefer text near the matched region, but accept anywhere with a small penalty.
                val near = node.bounds.distanceTo(matched.centerX, matched.centerY) < 0.15
                val sim = textSimilarity(expected, node.text) * (if (near) 1.0 else 0.9)
                if (sim > best) best = sim
            }
            textScore = best
        }

        val tplScore = bestScore.coerceIn(0.0, 1.0)
        var wSum = weights.template + weights.color + weights.position
        var total = weights.template * tplScore + weights.color * colorScore + weights.position * positionScore
        if (textScore != null) {
            wSum += weights.text
            total += weights.text * textScore
        }
        val score = if (wSum > 0) total / wSum else 0.0

        return MatchResult(
            score = score,
            templateScore = tplScore,
            textScore = textScore,
            colorScore = colorScore,
            positionScore = positionScore,
            matchedRegion = matched,
            textMatched = textScore != null && textScore >= TEXT_MATCH
        )
    }

    /**
     * Action gate. The effective threshold is the stricter of the tier threshold and the
     * user's per-step threshold; users can make a step stricter, never looser than its tier.
     */
    fun decide(result: MatchResult, tier: RiskTier, userThreshold: Double? = null): Decision {
        val threshold = maxOf(tier.threshold, userThreshold ?: 0.0, CANDIDATE_FLOOR)
        if (result.score < CANDIDATE_FLOOR) {
            return Decision(Verdict.REJECT, threshold, "below candidate floor %.2f".format(CANDIDATE_FLOOR))
        }
        if (result.score < threshold) {
            return Decision(Verdict.CANDIDATE, threshold, "candidate only: %.2f < %.2f".format(result.score, threshold))
        }
        if (tier.requiresText && !result.textMatched) {
            return Decision(Verdict.CANDIDATE, threshold, "risky step needs matching text")
        }
        return Decision(Verdict.ACT, threshold, "ok %.2f >= %.2f".format(result.score, threshold))
    }
}
