package dev.tip.spatial.camera

import android.util.Size
import dev.tip.core.camera.CameraIntrinsics
import dev.tip.core.tracking.CameraTimestampDomain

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

data class CameraRuntimeInfo(
    val cameraId: String,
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
