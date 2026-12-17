package dev.tip.spatial.camera

import android.graphics.Rect
import android.hardware.camera2.CameraCharacteristics
import android.os.Build
import android.util.Size
import dev.tip.core.camera.CalibrationSource
import dev.tip.core.camera.CameraIntrinsics

internal data class CameraModelSelection(
    val cropRegion: Rect,
    val intrinsics: CameraIntrinsics,
    val focalLengthMm: Float?,
    val physicalSensorSizeMm: String?,
)

/** Runtime-only Camera2 calibration query; no RMP2204 capability is hard-coded. */
internal object CameraModelFactory {
    fun select(
        characteristics: CameraCharacteristics,
        outputSize: Size,
        targetRawAspect: Double,
        distortionCorrectionOff: Boolean,
    ): CameraModelSelection {
        val activeArray = characteristics.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            ?.takeIf { it.width() > 0 && it.height() > 0 }
            ?: Rect(0, 0, outputSize.width, outputSize.height)
        val calibrationArray = if (distortionCorrectionOff && Build.VERSION.SDK_INT >= 23) {
            characteristics.get(CameraCharacteristics.SENSOR_INFO_PRE_CORRECTION_ACTIVE_ARRAY_SIZE)
                ?.takeIf { it.width() > 0 && it.height() > 0 } ?: activeArray
        } else {
            activeArray
        }
        val crop = centeredCrop(calibrationArray, targetRawAspect)
        val cropWidth = crop.width().coerceAtLeast(1)
        val cropHeight = crop.height().coerceAtLeast(1)

        // Camera2 intrinsic calibration is defined on the pre-correction active array. Use it only
        // when the request explicitly disables HAL distortion correction; otherwise the processed
        // YUV/preview outputs may already be geometrically corrected into a different pixel frame.
        val intrinsic = if (Build.VERSION.SDK_INT >= 28 && distortionCorrectionOff) {
            characteristics.get(CameraCharacteristics.LENS_INTRINSIC_CALIBRATION)
                ?.takeIf { values ->
                    values.size >= 5 && values.take(5).all { it.isFinite() } &&
                        values[0] > 0f && values[1] > 0f
                }
        } else {
            null
        }
        val rawDistortion = if (Build.VERSION.SDK_INT >= 28 && distortionCorrectionOff) {
            characteristics.get(CameraCharacteristics.LENS_DISTORTION)
                ?.takeIf { values -> values.size >= 5 && values.take(5).all { it.isFinite() } }
        } else {
            null
        }
        val focalLength = characteristics.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            ?.firstOrNull()?.takeIf { it.isFinite() && it > 0f }
        val physicalSize = characteristics.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
            ?.takeIf { it.width.isFinite() && it.height.isFinite() && it.width > 0f && it.height > 0f }
        val physicalText = physicalSize?.let { "${it.width} × ${it.height} mm" }

        val source: CalibrationSource
        val fx: Double
        val fy: Double
        val cx: Double
        val cy: Double
        val skew: Double
        val distortion: List<Double>
        if (intrinsic != null) {
            val sx = outputSize.width.toDouble() / cropWidth
            val sy = outputSize.height.toDouble() / cropHeight
            fx = intrinsic[0].toDouble() * sx
            fy = intrinsic[1].toDouble() * sy
            cx = (intrinsic[2].toDouble() - (crop.left - calibrationArray.left)) * sx
            cy = (intrinsic[3].toDouble() - (crop.top - calibrationArray.top)) * sy
            skew = intrinsic[4].toDouble() * sx
            // Android stores [k1,k2,k3,k4,k5]; OpenCV expects [k1,k2,p1,p2,k3].
            distortion = rawDistortion?.let { values ->
                listOf(
                    values[0].toDouble(),
                    values[1].toDouble(),
                    values[3].toDouble(),
                    values[4].toDouble(),
                    values[2].toDouble(),
                )
            }.orEmpty()
            source = CalibrationSource.CAMERA_CALIBRATION
        } else if (focalLength != null && physicalSize != null &&
            calibrationArray.width() > 0 && calibrationArray.height() > 0
        ) {
            val cropPhysicalWidth = physicalSize.width.toDouble() * cropWidth / calibrationArray.width()
            val cropPhysicalHeight = physicalSize.height.toDouble() * cropHeight / calibrationArray.height()
            fx = focalLength.toDouble() / cropPhysicalWidth * outputSize.width
            fy = focalLength.toDouble() / cropPhysicalHeight * outputSize.height
            cx = (outputSize.width - 1) * 0.5
            cy = (outputSize.height - 1) * 0.5
            skew = 0.0
            distortion = emptyList()
            source = CalibrationSource.FOCAL_LENGTH_ESTIMATE
        } else {
            // Deliberately marked low-grade. This is only enough to exercise the pipeline; it is
            // not an asserted factory calibration or a metrology result.
            fx = outputSize.width * 0.9
            fy = outputSize.height * 0.9
            cx = (outputSize.width - 1) * 0.5
            cy = (outputSize.height - 1) * 0.5
            skew = 0.0
            distortion = emptyList()
            source = CalibrationSource.CENTERED_FOV_FALLBACK
        }

        return CameraModelSelection(
            cropRegion = crop,
            intrinsics = CameraIntrinsics(
                imageWidth = outputSize.width,
                imageHeight = outputSize.height,
                fx = fx,
                fy = fy,
                cx = cx,
                cy = cy,
                skew = skew,
                distortion = distortion,
                source = source,
            ),
            focalLengthMm = focalLength,
            physicalSensorSizeMm = physicalText,
        )
    }

    private fun centeredCrop(activeArray: Rect, targetAspect: Double): Rect {
        val sourceWidth = activeArray.width().coerceAtLeast(1)
        val sourceHeight = activeArray.height().coerceAtLeast(1)
        val aspect = targetAspect.coerceIn(0.2, 5.0)
        var width = sourceWidth
        var height = sourceHeight
        if (sourceWidth.toDouble() / sourceHeight > aspect) {
            width = (sourceHeight * aspect).toInt().coerceIn(1, sourceWidth)
        } else {
            height = (sourceWidth / aspect).toInt().coerceIn(1, sourceHeight)
        }
        val left = activeArray.left + (sourceWidth - width) / 2
        val top = activeArray.top + (sourceHeight - height) / 2
        return Rect(left, top, left + width, top + height)
    }
}
