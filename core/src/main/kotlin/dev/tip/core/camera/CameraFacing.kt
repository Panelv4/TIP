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
        val raw = when (this) {
            BACK -> sensorOrientationDegrees - displayRotationDegrees
            FRONT -> sensorOrientationDegrees + displayRotationDegrees
        }
        return ((raw % 360) + 360) % 360
    }
}
