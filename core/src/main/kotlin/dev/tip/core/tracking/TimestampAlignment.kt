package dev.tip.core.tracking

/** Camera2's clock source is queried from SENSOR_INFO_TIMESTAMP_SOURCE at runtime. */
enum class CameraTimestampDomain { REALTIME, UNKNOWN }

data class SensorFrameTiming(
    val cameraTimestampNs: Long,
    val nearestSensorTimestampNs: Long?,
    val skewNs: Long?,
    val comparable: Boolean,
    val note: String,
)

/** Never computes a camera/IMU skew across clock domains that are not documented as comparable. */
object TimestampAlignment {
    fun compareCameraAndSensor(
        cameraTimestampNs: Long,
        sensorTimestampNs: Long?,
        cameraDomain: CameraTimestampDomain,
    ): SensorFrameTiming {
        require(cameraTimestampNs > 0L)
        if (sensorTimestampNs == null || sensorTimestampNs <= 0L) {
            return SensorFrameTiming(cameraTimestampNs, null, null, false, "No sensor sample near frame")
        }
        if (cameraDomain != CameraTimestampDomain.REALTIME) {
            return SensorFrameTiming(
                cameraTimestampNs,
                sensorTimestampNs,
                null,
                false,
                "Camera timestamp domain unknown; sensor skew not computed",
            )
        }
        return SensorFrameTiming(
            cameraTimestampNs,
            sensorTimestampNs,
            cameraTimestampNs - sensorTimestampNs,
            true,
            "Camera and sensor clocks reported realtime",
        )
    }
}
