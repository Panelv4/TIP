package dev.tip.core.input

import dev.tip.core.math.Vec2

/**
 * Image-space thumb/index pinch gate for a single monocular camera. The ratio is normalized by palm width;
 * it is deliberately not reported as a metric distance or depth estimate.
 */
class PinchGestureGate(
    private val closeRatio: Double = 0.30,
    private val openRatio: Double = 0.44,
    private val minimumPalmWidth: Double = 18.0,
) {
    var isPinching: Boolean = false
        private set

    init {
        require(closeRatio.isFinite() && openRatio.isFinite())
        require(closeRatio > 0.0 && openRatio > closeRatio)
        require(minimumPalmWidth.isFinite() && minimumPalmWidth > 0.0)
    }

    /** Returns null if the points are missing or too small/invalid to classify confidently. */
    fun update(thumbTip: Vec2, indexTip: Vec2, indexMcp: Vec2, pinkyMcp: Vec2): Boolean? {
        if (!thumbTip.isFinite() || !indexTip.isFinite() || !indexMcp.isFinite() || !pinkyMcp.isFinite()) return null
        val palmWidth = indexMcp.distanceTo(pinkyMcp)
        if (!palmWidth.isFinite() || palmWidth < minimumPalmWidth) return null
        val ratio = thumbTip.distanceTo(indexTip) / palmWidth
        if (!ratio.isFinite()) return null
        isPinching = if (isPinching) ratio < openRatio else ratio <= closeRatio
        return isPinching
    }

    fun reset() {
        isPinching = false
    }
}
