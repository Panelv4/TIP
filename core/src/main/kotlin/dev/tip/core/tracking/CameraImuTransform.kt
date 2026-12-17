package dev.tip.core.tracking

import dev.tip.core.camera.CameraFacing
import dev.tip.core.math.Quaternion
import dev.tip.core.math.Vec3
import kotlin.math.PI

/**
 * Camera/IMU mounting convention helper. The mapping uses Camera2 sensor orientation plus a
 * nominal facing-dependent optical-axis assumption, and must be checked on the real device. It is
 * not a factory calibration; deployments should replace it with a measured extrinsic transform.
 */
object CameraImuTransform {
    /** Returns an assumed device-from-camera rotation for a rear-facing Camera2 sensor. */
    fun deviceFromRearCamera(sensorOrientationDegrees: Int): Quaternion =
        deviceFromCamera(sensorOrientationDegrees, CameraFacing.BACK)

    /**
     * Returns an assumed device-from-camera rotation for the nominal sensor axes of the requested
     * lens. Front-camera preview mirroring is deliberately excluded: these coordinates describe the
     * raw camera image used by visual odometry and projection.
     */
    fun deviceFromCamera(sensorOrientationDegrees: Int, facing: CameraFacing): Quaternion {
        require(sensorOrientationDegrees in setOf(0, 90, 180, 270))
        val sensorRoll = Quaternion.fromAxisAngle(Vec3.UNIT_Z, sensorOrientationDegrees * PI / 180.0)
        val opticalAxes = if (facing == CameraFacing.FRONT) Quaternion.IDENTITY else Quaternion.fromAxisAngle(Vec3.UNIT_X, PI)
        return (sensorRoll * opticalAxes).normalized()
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
