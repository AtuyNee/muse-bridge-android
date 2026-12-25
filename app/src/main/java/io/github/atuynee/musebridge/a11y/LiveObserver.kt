package io.github.atuynee.musebridge.a11y

import android.graphics.Bitmap
import io.github.atuynee.musebridge.engine.MatchResult
import io.github.atuynee.musebridge.engine.Observation
import io.github.atuynee.musebridge.engine.Raster
import io.github.atuynee.musebridge.engine.SimilarityEngine
import io.github.atuynee.musebridge.engine.Template
import io.github.atuynee.musebridge.engine.TextNode
import io.github.atuynee.musebridge.storyboard.BitmapUtil

/** What one live look at the screen produced, beyond the engine-level [Observation]. */
class LiveSnapshot(
    val texts: List<TextNode>,
    val matches: Map<String, MatchResult>,
    val bitmap: Bitmap?,
    val error: String?
)

/**
 * Builds engine [Observation]s from the live screen: accessibility texts/classes always, plus
 * (when asked and supported) a screenshot for frame-stability and keyframe matching.
 * Keeps the previous frame to compute frame differences.
 */
class LiveObserver(
    private val svc: MuseAccessibilityService,
    private val engine: SimilarityEngine = SimilarityEngine(),
    /** Width frames are downscaled to before matching (higher = small templates match better, slower). */
    private val rasterWidth: Int = 192
) {
    private var prev: Raster? = null

    fun observe(withFrame: Boolean, templates: Map<String, Template>, cb: (Observation, LiveSnapshot) -> Unit) {
        val (w, h) = svc.screenSize()
        val root = svc.rootInActiveWindow
        val texts = root?.let { TreeSerializer.textNodes(it, w, h) } ?: emptyList()
        val classes = root?.let { TreeSerializer.classNames(it) } ?: emptyList()
        if (!withFrame || !ScreenGrabber.supported) {
            val obs = Observation(System.currentTimeMillis(), texts.map { it.text }, classes, knownState = root != null)
            cb(obs, LiveSnapshot(texts, emptyMap(), null, if (withFrame) ScreenGrabber.FALLBACK_MESSAGE else null))
            return
        }
        ScreenGrabber.capture(svc) { bmp, err ->
            if (bmp == null) {
                val obs = Observation(System.currentTimeMillis(), texts.map { it.text }, classes, knownState = root != null)
                cb(obs, LiveSnapshot(texts, emptyMap(), null, err))
                return@capture
            }
            val raster = BitmapUtil.toRaster(bmp, rasterWidth)
            val diff = prev?.let { Raster.difference(it, raster) }
            prev = raster
            val matches = templates.mapValues { (_, t) -> engine.match(t, raster, texts) }
            val known = if (templates.isEmpty()) root != null else matches.values.any { it.isCandidate }
            val obs = Observation(
                timeMs = System.currentTimeMillis(),
                texts = texts.map { it.text },
                classNames = classes,
                keyframeScores = matches.mapValues { it.value.score },
                frameDiff = diff,
                knownState = known,
                frame = raster
            )
            cb(obs, LiveSnapshot(texts, matches, bmp, null))
        }
    }
}
