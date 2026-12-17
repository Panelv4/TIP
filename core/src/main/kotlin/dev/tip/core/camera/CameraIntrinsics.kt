package dev.tip.core.camera

import dev.tip.core.math.Vec2
import dev.tip.core.math.Vec3
import kotlin.math.abs

/**
 * Pinhole intrinsics for the unrotated Camera2 analysis image. OpenCV camera convention:
 * +X right, +Y down, +Z forward; pixel origin top-left. Distortion uses OpenCV order
 * k1,k2,p1,p2,k3 (optional; unmodelled higher coefficients remain zero).
 */
data class CameraIntrinsics(
    val imageWidth: Int,
    val imageHeight: Int,
    val fx: Double,
    val fy: Double,
    val cx: Double,
    val cy: Double,
    val skew: Double = 0.0,
    val distortion: List<Double> = emptyList(),
    val source: CalibrationSource = CalibrationSource.UNKNOWN,
) {
    init {
        require(imageWidth > 0 && imageHeight > 0)
        require(fx > 0.0 && fy > 0.0 && fx.isFinite() && fy.isFinite())
        require(cx.isFinite() && cy.isFinite() && skew.isFinite())
        require(distortion.size <= 8 && distortion.all { it.isFinite() })
    }

    val isApproximate: Boolean get() = source != CalibrationSource.CAMERA_CALIBRATION

    /** Returns a distorted-image pixel; null when the point is behind/too close to the camera. */
    fun project(pointCamera: Vec3): Vec2? {
        if (!pointCamera.isFinite() || pointCamera.z <= 1e-9) return null
        val x = pointCamera.x / pointCamera.z
        val y = pointCamera.y / pointCamera.z
        val (xd, yd) = distortNormalized(x, y)
        return Vec2(fx * xd + skew * yd + cx, fy * yd + cy)
    }

    /** Pixel-to-camera ray; iterative inverse distortion, normalized to unit length. */
    fun rayForPixel(pixel: Vec2): Vec3 {
        val yd = (pixel.y - cy) / fy
        val xd = (pixel.x - cx - skew * yd) / fx
        var x = xd
        var y = yd
        repeat(8) {
            val (estimatedX, estimatedY) = distortNormalized(x, y)
            val errorX = xd - estimatedX
            val errorY = yd - estimatedY
            x += errorX
            y += errorY
            if (abs(errorX) + abs(errorY) < 1e-12) return@repeat
        }
        return Vec3(x, y, 1.0).normalized()
    }

    private fun distortNormalized(x: Double, y: Double): Pair<Double, Double> {
        val k1 = distortion.getOrElse(0) { 0.0 }
        val k2 = distortion.getOrElse(1) { 0.0 }
        val p1 = distortion.getOrElse(2) { 0.0 }
        val p2 = distortion.getOrElse(3) { 0.0 }
        val k3 = distortion.getOrElse(4) { 0.0 }
        val r2 = x * x + y * y
        val radial = 1.0 + k1 * r2 + k2 * r2 * r2 + k3 * r2 * r2 * r2
        val xd = x * radial + 2.0 * p1 * x * y + p2 * (r2 + 2.0 * x * x)
        val yd = y * radial + p1 * (r2 + 2.0 * y * y) + 2.0 * p2 * x * y
        return xd to yd
    }
}

enum class CalibrationSource {
    CAMERA_CALIBRATION,
    FOCAL_LENGTH_ESTIMATE,
    CENTERED_FOV_FALLBACK,
    UNKNOWN,
}
