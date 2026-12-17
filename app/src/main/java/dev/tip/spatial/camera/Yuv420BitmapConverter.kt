package dev.tip.spatial.camera

import android.graphics.Bitmap
import android.media.Image
import android.graphics.ImageFormat
import kotlin.math.min
import kotlin.math.roundToInt

/** Converts only the small, throttled hand-analysis input; the full-resolution VO path remains luma-only. */
internal object Yuv420BitmapConverter {
    private var reusableBitmap: Bitmap? = null
    private var bitmapInUse = false
    private var pixelScratch = IntArray(0)

    @Synchronized
    fun convert(image: Image, maxDimension: Int = 320): Bitmap? {
        if (bitmapInUse || image.format != ImageFormat.YUV_420_888 || image.planes.size < 3 || maxDimension <= 0) return null
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return null

        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val yBuffer = yPlane.buffer.duplicate()
        val uBuffer = uPlane.buffer.duplicate()
        val vBuffer = vPlane.buffer.duplicate()
        val yBase = yBuffer.position()
        val uBase = uBuffer.position()
        val vBase = vBuffer.position()
        val scale = min(1.0, maxDimension.toDouble() / maxOf(width, height))
        val outWidth = (width * scale).roundToInt().coerceAtLeast(1)
        val outHeight = (height * scale).roundToInt().coerceAtLeast(1)
        val requiredPixels = outWidth * outHeight
        if (pixelScratch.size < requiredPixels) pixelScratch = IntArray(requiredPixels)
        val pixels = pixelScratch

        return try {
            for (outY in 0 until outHeight) {
                val sourceY = (((outY + 0.5) * height / outHeight).toInt()).coerceIn(0, height - 1)
                val yRow = yBase + sourceY * yPlane.rowStride
                val uvRow = uBase + (sourceY / 2) * uPlane.rowStride
                val vRow = vBase + (sourceY / 2) * vPlane.rowStride
                val destinationRow = outY * outWidth
                for (outX in 0 until outWidth) {
                    val sourceX = (((outX + 0.5) * width / outWidth).toInt()).coerceIn(0, width - 1)
                    val luma = yBuffer.get(yRow + sourceX * yPlane.pixelStride).toInt() and 0xff
                    val chromaX = sourceX / 2
                    val u = (uBuffer.get(uvRow + chromaX * uPlane.pixelStride).toInt() and 0xff) - 128
                    val v = (vBuffer.get(vRow + chromaX * vPlane.pixelStride).toInt() and 0xff) - 128
                    val c = (luma - 16).coerceAtLeast(0)
                    val red = ((298 * c + 409 * v + 128) shr 8).coerceIn(0, 255)
                    val green = ((298 * c - 100 * u - 208 * v + 128) shr 8).coerceIn(0, 255)
                    val blue = ((298 * c + 516 * u + 128) shr 8).coerceIn(0, 255)
                    pixels[destinationRow + outX] = (0xff shl 24) or (red shl 16) or (green shl 8) or blue
                }
            }
            val output = reusableBitmap?.takeIf {
                it.width == outWidth && it.height == outHeight && !it.isRecycled
            } ?: Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888).also {
                reusableBitmap?.takeUnless { it.isRecycled }?.recycle()
                reusableBitmap = it
            }
            output.setPixels(pixels, 0, outWidth, 0, 0, outWidth, outHeight)
            bitmapInUse = true
            output
        } catch (_: Exception) {
            null
        }
    }

    @Synchronized
    fun release(bitmap: Bitmap) {
        if (reusableBitmap === bitmap) bitmapInUse = false
    }
}
