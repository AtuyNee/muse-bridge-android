package io.github.atuynee.musebridge.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class SimilarityEngineTest {
    private val engine = SimilarityEngine()

    /** Synthetic 120x240 "screen" with a checkered button at a known place. */
    private fun screen(seed: Long = 1, buttonX: Int = 30, buttonY: Int = 150, buttonColor: Int = 0xFFE04080.toInt()): Raster {
        val w = 120
        val h = 240
        val rnd = Random(seed)
        val px = IntArray(w * h) { 0xFF000000.toInt() or (0x30 + rnd.nextInt(16)) * 0x010101 }
        for (y in buttonY until buttonY + 24) for (x in buttonX until buttonX + 60) {
            val stripe = ((x - buttonX) / 6 + (y - buttonY) / 6) % 2 == 0
            px[y * w + x] = if (stripe) buttonColor else 0xFFFFFFFF.toInt()
        }
        return Raster(w, h, px)
    }

    private fun templateFrom(frame: Raster, text: String? = null): Template {
        val region = NRect(30.0 / 120, 150.0 / 240, 90.0 / 120, 174.0 / 240)
        val crop = frame.cropNorm(region)
        return Template(crop, Mask.full(crop.width, crop.height), region, text)
    }

    @Test
    fun identicalFrameScoresHigh() {
        val f = screen()
        val r = engine.match(templateFrom(f), f)
        assertTrue("score ${r.summary()}", r.score > 0.9)
        assertEquals(Verdict.ACT, engine.decide(r, RiskTier.NAVIGATION).verdict)
    }

    @Test
    fun shiftedRegionIsFoundWithinSearchMargin() {
        val t = templateFrom(screen())
        val moved = screen(seed = 2, buttonX = 40, buttonY = 165)
        val r = engine.match(t, moved)
        assertTrue("score ${r.summary()}", r.templateScore > 0.8)
        assertTrue(r.matchedRegion.left > t.region.left)
    }

    @Test
    fun smallVisualChangeStaysCandidate() {
        val t = templateFrom(screen())
        // Same layout, slightly different accent color (e.g. theme tweak / badge).
        val changed = screen(seed = 3, buttonColor = 0xFFD05090.toInt())
        val r = engine.match(t, changed)
        assertTrue("score ${r.summary()}", r.isCandidate)
        assertTrue(r.score >= SimilarityEngine.CANDIDATE_FLOOR)
    }

    @Test
    fun unrelatedScreenIsRejectedOrNotActed() {
        val t = templateFrom(screen())
        val blank = Raster.solid(120, 240, 0xFF101010.toInt())
        val r = engine.match(t, blank)
        assertFalse("score ${r.summary()}", engine.decide(r, RiskTier.NAVIGATION).verdict == Verdict.ACT)
    }

    @Test
    fun polygonMaskIgnoresOutsidePixels() {
        val f = screen()
        val region = NRect(30.0 / 120, 150.0 / 240, 90.0 / 120, 174.0 / 240)
        val crop = f.cropNorm(region)
        val tri = listOf(NPoint(region.left, region.top), NPoint(region.right, region.top), NPoint(region.left, region.bottom))
        val mask = Mask.fromPolygon(tri, region, crop.width, crop.height)
        assertTrue(mask.count in 1 until crop.width * crop.height)
        val r = engine.match(Template(crop, mask, region), f)
        assertTrue(r.score > 0.9)
    }

    @Test
    fun searchAreaFindsTemplateAnywhereInside() {
        val t = templateFrom(screen())
        // Button moved far beyond the normal ±0.15 margin, but inside the declared search area.
        val far = screen(seed = 4, buttonX = 50, buttonY = 20)
        val normal = engine.match(t, far)
        val withArea = engine.match(t.copy(searchArea = NRect.FULL), far)
        assertTrue("area ${withArea.summary()} vs ${normal.summary()}", withArea.templateScore > 0.8)
        assertTrue(withArea.score > normal.score)
        assertEquals(1.0, withArea.positionScore, 1e-9)
    }

    @Test
    fun riskyTierNeedsMatchingText() {
        val f = screen()
        val texts = listOf(TextNode("Pay now", NRect(0.25, 0.62, 0.75, 0.72)))
        val withText = engine.match(templateFrom(f, "Pay now"), f, texts)
        assertTrue(withText.textMatched)
        assertEquals(Verdict.ACT, engine.decide(withText, RiskTier.RISKY).verdict)

        val wrongText = engine.match(templateFrom(f, "Cancel subscription"), f, texts)
        assertFalse(wrongText.textMatched)
        assertEquals(Verdict.CANDIDATE, engine.decide(wrongText, RiskTier.RISKY).verdict)
    }

    @Test
    fun tierThresholdsAndUserThreshold() {
        val r = MatchResult(0.70, 0.7, null, 0.7, 0.7, NRect.FULL, false)
        assertEquals(Verdict.ACT, engine.decide(r, RiskTier.NAVIGATION).verdict)
        assertEquals(Verdict.CANDIDATE, engine.decide(r, RiskTier.NAVIGATION, userThreshold = 0.8).verdict)
        assertEquals(Verdict.CANDIDATE, engine.decide(r, RiskTier.RISKY).verdict)
        val low = r.copy(score = 0.39)
        assertEquals(Verdict.REJECT, engine.decide(low, RiskTier.NAVIGATION).verdict)
        // User cannot loosen below the tier threshold.
        assertEquals(0.65, engine.decide(r, RiskTier.NAVIGATION, userThreshold = 0.5).threshold, 1e-9)
    }

    @Test
    fun textSimilarity() {
        assertEquals(1.0, SimilarityEngine.textSimilarity("OK", "ok"), 1e-9)
        assertTrue(SimilarityEngine.textSimilarity("Settings", "Open Settings") >= 0.9)
        assertTrue(SimilarityEngine.textSimilarity("Continue", "Contnue") > 0.6)
        assertTrue(SimilarityEngine.textSimilarity("Continue", "Delete") < 0.3)
        assertEquals(0.0, SimilarityEngine.textSimilarity("", "x"), 1e-9)
    }

    @Test
    fun frameDifference() {
        val a = screen()
        assertEquals(0.0, Raster.difference(a, a), 1e-9)
        assertTrue(Raster.difference(a, Raster.solid(120, 240, 0xFFFFFFFF.toInt())) > 0.3)
    }
}
