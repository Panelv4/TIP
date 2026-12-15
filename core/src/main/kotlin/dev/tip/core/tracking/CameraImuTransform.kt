package dev.tip.core.tracking

import dev.tip.core.math.Quaternion
import dev.tip.core.math.Vec3
import kotlin.math.PI

/**
 * Camera/IMU mounting convention helper. The mapping is derived from Camera2 sensor orientation
 * and a rear-facing camera assumption, and must be checked on the real device. It is not a factory
 * calibration; deployments should replace it with a measured extrinsic transform.
 */
object CameraImuTransform {
    /** Returns an assumed device-from-camera rotation for a rear-facing Camera2 sensor. */
    fun deviceFromRearCamera(sensorOrientationDegrees: Int): Quaternion {
        require(sensorOrientationDegrees in setOf(0, 90, 180, 270))
        val sensorRoll = Quaternion.fromAxisAngle(Vec3.UNIT_Z, sensorOrientationDegrees * PI / 180.0)
        val rearOpticalAxes = Quaternion.fromAxisAngle(Vec3.UNIT_X, PI)
        return (sensorRoll * rearOpticalAxes).normalized()
    }

    /**
     * Relative camera orientation in the first camera frame, from two world-from-device samples.
     * `deviceFromCamera` is the camera-to-device mounting quaternion above.
     */
    fun cameraOrientationFromDeviceSamples(
        worldFromDeviceAtOrigin: Quaternion,
        worldFromDeviceAtTime: Quaternion,
        deviceFromCamera: Quaternion,
    ): Quaternion {
        val deviceDelta = worldFromDeviceAtOrigin.conjugate() * worldFromDeviceAtTime
        return (deviceFromCamera.conjugate() * deviceDelta * deviceFromCamera).normalized()
    }
}
