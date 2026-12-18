package dev.tip.spatial.camera

import android.graphics.Bitmap
import android.util.Size
import dev.tip.core.camera.CameraFacing
import dev.tip.core.camera.CameraIntrinsics
import dev.tip.core.tracking.CameraTimestampDomain
import java.util.concurrent.atomic.AtomicBoolean

/** One timestamped luma plane copied from the Camera2 ImageReader. */
data class GrayCameraFrame(
    val width: Int,
    val height: Int,
    val luma: ByteArray,
    val cameraTimestampNs: Long,
    val arrivalElapsedRealtimeNs: Long,
) {
    init {
        require(width > 0 && height > 0)
        require(luma.size == width * height)
        require(cameraTimestampNs > 0L)
    }
}

/** Downsampled color input for hand analysis; normalized landmarks map to the source-image dimensions. */
class CameraHandFrame(
    val bitmap: Bitmap,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val cameraTimestampNs: Long,
    val arrivalElapsedRealtimeNs: Long,
    private val releaseStorage: () -> Unit,
) {
    private val released = AtomicBoolean(false)

    init {
        require(sourceWidth > 0 && sourceHeight > 0)
        require(bitmap.width > 0 && bitmap.height > 0)
        require(cameraTimestampNs > 0L && arrivalElapsedRealtimeNs > 0L)
    }

    /** Returns the converter's reusable bitmap to its pool. Safe to call more than once. */
    fun release() {
        if (released.compareAndSet(false, true)) releaseStorage()
    }
}

data class CameraRuntimeInfo(
    val cameraId: String,
    val lensFacing: CameraFacing,
    val outputSize: Size,
    val sensorOrientationDegrees: Int,
    val displayRotationDegrees: Int,
    val relativeDisplayRotationDegrees: Int,
    val timestampDomain: CameraTimestampDomain,
    val distortionCorrectionMode: String,
    val rotateAndCropMode: String,
    val intrinsics: CameraIntrinsics,
    val hardwareLevel: String,
    val autofocusAvailable: Boolean,
    val targetFpsRange: String,
    val selectedLensFocalLengthMm: Float?,
    val physicalSensorSizeMm: String?,
    val availableFocusModes: List<Int>,
)
