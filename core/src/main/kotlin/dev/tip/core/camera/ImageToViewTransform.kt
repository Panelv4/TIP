package dev.tip.core.camera

import dev.tip.core.math.Vec2
import kotlin.math.max

/** Affine mapping from raw analysis-image pixels to view pixels, with fill/center-crop and optional horizontal mirroring. */
data class ImageToViewTransform(
    val imageWidth: Int,
    val imageHeight: Int,
    val viewWidth: Int,
    val viewHeight: Int,
    val rotationDegrees: Int,
    val a: Double,
    val b: Double,
    val c: Double,
    val d: Double,
    val e: Double,
    val f: Double,
    val mirroredHorizontally: Boolean = false,
) {
    private val determinant = a * e - b * d

    fun imageToView(pixel: Vec2): Vec2 = Vec2(
        a * pixel.x + b * pixel.y + c,
        d * pixel.x + e * pixel.y + f,
    )

    fun viewToImage(point: Vec2): Vec2? {
        if (kotlin.math.abs(determinant) < 1e-12) return null
        val vx = point.x - c
        val vy = point.y - f
        return Vec2((e * vx - b * vy) / determinant, (-d * vx + a * vy) / determinant)
    }

    fun containsImagePixel(pixel: Vec2): Boolean =
        pixel.x >= 0.0 && pixel.y >= 0.0 && pixel.x < imageWidth && pixel.y < imageHeight

    companion object {
        /**
         * Rotate the raw buffer clockwise, then scale uniformly to fill the viewport. Portions
         * outside the viewport are intentionally center-cropped. This same affine is used for
         * screen-space touch unprojection and the renderer's camera projection.
         */
        fun create(
            imageWidth: Int,
            imageHeight: Int,
            rotationDegrees: Int,
            viewWidth: Int,
            viewHeight: Int,
            mirrorHorizontally: Boolean = false,
        ): ImageToViewTransform {
            require(imageWidth > 0 && imageHeight > 0 && viewWidth > 0 && viewHeight > 0)
            val rotation = ((rotationDegrees % 360) + 360) % 360
            require(rotation in setOf(0, 90, 180, 270)) { "Rotation must be a right angle" }
            val rotatedWidth = if (rotation == 90 || rotation == 270) imageHeight else imageWidth
            val rotatedHeight = if (rotation == 90 || rotation == 270) imageWidth else imageHeight
            val scale = max(viewWidth.toDouble() / rotatedWidth, viewHeight.toDouble() / rotatedHeight)
            val offsetX = (viewWidth - rotatedWidth * scale) * 0.5
            val offsetY = (viewHeight - rotatedHeight * scale) * 0.5
            val s = scale

            val coefficients = when (rotation) {
                0 -> doubleArrayOf(s, 0.0, offsetX, 0.0, s, offsetY)
                90 -> doubleArrayOf(0.0, -s, imageHeight * s + offsetX, s, 0.0, offsetY)
                180 -> doubleArrayOf(-s, 0.0, imageWidth * s + offsetX, 0.0, -s, imageHeight * s + offsetY)
                else -> doubleArrayOf(0.0, s, offsetX, -s, 0.0, imageWidth * s + offsetY)
            }
            val a = if (mirrorHorizontally) -coefficients[0] else coefficients[0]
            val b = if (mirrorHorizontally) -coefficients[1] else coefficients[1]
            val c = if (mirrorHorizontally) viewWidth - coefficients[2] else coefficients[2]
            val d = coefficients[3]
            val e = coefficients[4]
            val f = coefficients[5]
            return ImageToViewTransform(
                imageWidth, imageHeight, viewWidth, viewHeight, rotation,
                a, b, c, d, e, f, mirrorHorizontally,
            )
        }
    }
}
