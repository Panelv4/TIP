package dev.tip.core.camera

import dev.tip.core.math.Vec2
import kotlin.math.abs
import kotlin.math.max

/**
 * One authoritative mapping from an unrotated Camera2 image buffer (origin top-left, +x right,
 * +y down) through the display orientation and optional selfie mirror into Android view pixels
 * (origin top-left, +x right, +y down). The center-crop is part of this affine, so its inverse is
 * also the only valid route from touch/view coordinates back to the raw image.
 *
 * Sensor/optical/world coordinates are not changed by this 2D transform. Camera intrinsics and
 * visual odometry remain in the raw-buffer optical frame; render projection applies this same
 * affine after pinhole projection.
 */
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

    /** Dimensions of the raw image after the right-angle rotation, before scale/crop/mirror. */
    val orientedWidth: Int get() = if (rotationDegrees == 90 || rotationDegrees == 270) imageHeight else imageWidth
    val orientedHeight: Int get() = if (rotationDegrees == 90 || rotationDegrees == 270) imageWidth else imageHeight

    init {
        require(imageWidth > 0 && imageHeight > 0 && viewWidth > 0 && viewHeight > 0)
        require(rotationDegrees in RIGHT_ANGLE_ROTATIONS) { "Rotation must be a right angle" }
        require(listOf(a, b, c, d, e, f).all(Double::isFinite)) { "Transform coefficients must be finite" }
        require(abs(determinant) >= 1e-12) { "Transform must be invertible" }
    }

    /** Maps a raw Camera2 pixel to the unmirrored, rotated image frame. */
    fun imageToOriented(pixel: Vec2): Vec2 = when (rotationDegrees) {
        0 -> pixel
        90 -> Vec2(imageHeight - pixel.y, pixel.x)
        180 -> Vec2(imageWidth - pixel.x, imageHeight - pixel.y)
        else -> Vec2(pixel.y, imageWidth - pixel.x)
    }

    /** Inverse of [imageToOriented], before any center-crop or selfie mirroring. */
    fun orientedToImage(pixel: Vec2): Vec2 = when (rotationDegrees) {
        0 -> pixel
        90 -> Vec2(pixel.y, imageHeight - pixel.x)
        180 -> Vec2(imageWidth - pixel.x, imageHeight - pixel.y)
        else -> Vec2(imageWidth - pixel.y, pixel.x)
    }

    /** Raw image pixel to display/view pixel, including rotation, center-crop and optional mirror. */
    fun imageToView(pixel: Vec2): Vec2 = Vec2(
        a * pixel.x + b * pixel.y + c,
        d * pixel.x + e * pixel.y + f,
    )

    /** Display/view pixel to raw Camera2 image pixel. Points in a center-cropped region are valid. */
    fun viewToImage(point: Vec2): Vec2? {
        if (abs(determinant) < 1e-12 || !point.isFinite()) return null
        val vx = point.x - c
        val vy = point.y - f
        return Vec2((e * vx - b * vy) / determinant, (-d * vx + a * vy) / determinant)
    }

    /** MediaPipe normalized landmarks are in the raw, unrotated Camera2 bitmap's coordinate frame. */
    fun normalizedImageToView(normalized: Vec2): Vec2? {
        if (!normalized.isFinite()) return null
        return imageToView(Vec2(normalized.x * imageWidth, normalized.y * imageHeight))
    }

    /** Inverse view mapping expressed as normalized coordinates in the unrotated source image. */
    fun viewToNormalizedImage(point: Vec2): Vec2? = viewToImage(point)?.let {
        Vec2(it.x / imageWidth, it.y / imageHeight)
    }

    fun containsImagePixel(pixel: Vec2): Boolean =
        pixel.isFinite() && pixel.x >= 0.0 && pixel.y >= 0.0 && pixel.x < imageWidth && pixel.y < imageHeight

    companion object {
        private val RIGHT_ANGLE_ROTATIONS = setOf(0, 90, 180, 270)

        /**
         * Rotate the raw buffer clockwise by [rotationDegrees], then uniformly scale to fill the
         * viewport. Portions outside the viewport are intentionally center-cropped. A front-camera
         * selfie mirror is applied last in view space; raw image pixels and intrinsics stay unmirrored.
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
            require(rotation in RIGHT_ANGLE_ROTATIONS) { "Rotation must be a right angle" }
            val rotatedWidth = if (rotation == 90 || rotation == 270) imageHeight else imageWidth
            val rotatedHeight = if (rotation == 90 || rotation == 270) imageWidth else imageHeight
            val scale = max(viewWidth.toDouble() / rotatedWidth, viewHeight.toDouble() / rotatedHeight)
            val offsetX = (viewWidth - rotatedWidth * scale) * 0.5
            val offsetY = (viewHeight - rotatedHeight * scale) * 0.5

            val coefficients = when (rotation) {
                0 -> doubleArrayOf(scale, 0.0, offsetX, 0.0, scale, offsetY)
                90 -> doubleArrayOf(0.0, -scale, imageHeight * scale + offsetX, scale, 0.0, offsetY)
                180 -> doubleArrayOf(-scale, 0.0, imageWidth * scale + offsetX, 0.0, -scale, imageHeight * scale + offsetY)
                else -> doubleArrayOf(0.0, scale, offsetX, -scale, 0.0, imageWidth * scale + offsetY)
            }
            val a = if (mirrorHorizontally) -coefficients[0] else coefficients[0]
            val b = if (mirrorHorizontally) -coefficients[1] else coefficients[1]
            val c = if (mirrorHorizontally) viewWidth - coefficients[2] else coefficients[2]
            return ImageToViewTransform(
                imageWidth = imageWidth,
                imageHeight = imageHeight,
                viewWidth = viewWidth,
                viewHeight = viewHeight,
                rotationDegrees = rotation,
                a = a,
                b = b,
                c = c,
                d = coefficients[3],
                e = coefficients[4],
                f = coefficients[5],
                mirroredHorizontally = mirrorHorizontally,
            )
        }
    }
}
