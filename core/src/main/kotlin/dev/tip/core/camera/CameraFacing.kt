package dev.tip.core.camera

/** Camera lens orientation and Camera2 sensor-to-display rotation convention. */
enum class CameraFacing {
    BACK,
    FRONT;

    /**
     * Rotation that maps raw Camera2 image pixels into the display-oriented view. The front preview
     * is mirrored separately by the shared image-to-view affine.
     */
    fun relativeDisplayRotationDegrees(sensorOrientationDegrees: Int, displayRotationDegrees: Int): Int {
        require(sensorOrientationDegrees in RIGHT_ANGLE_ROTATIONS) { "Sensor orientation must be a right angle" }
        require(displayRotationDegrees in RIGHT_ANGLE_ROTATIONS) { "Display rotation must be a right angle" }
        val raw = when (this) {
            BACK -> sensorOrientationDegrees - displayRotationDegrees
            FRONT -> sensorOrientationDegrees + displayRotationDegrees
        }
        return ((raw % 360) + 360) % 360
    }

    private companion object {
        val RIGHT_ANGLE_ROTATIONS = setOf(0, 90, 180, 270)
    }
}
