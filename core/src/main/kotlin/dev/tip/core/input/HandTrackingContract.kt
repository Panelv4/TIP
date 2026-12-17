package dev.tip.core.input

/** Provider-neutral hand data. Values are never assumed to be in TIP world coordinates. */
data class CoordinateFrameMetadata(
    val frameId: String,
    val version: Int,
    val units: String,
    val description: String,
) {
    init {
        require(frameId.isNotBlank() && version > 0 && units.isNotBlank())
    }
}

data class HandLandmark(
    val id: String,
    val x: Double,
    val y: Double,
    val z: Double?,
    val confidence: Double,
    val visible: Boolean,
) {
    init {
        require(id.isNotBlank())
        require(confidence in 0.0..1.0)
    }
}

enum class HandTrackingStatus { TRACKING, DEGRADED, LOST }

data class HandFrame(
    val timestampNs: Long,
    val sequence: Long,
    val frame: CoordinateFrameMetadata,
    val status: HandTrackingStatus,
    val landmarks: List<HandLandmark>,
) {
    init {
        require(timestampNs > 0L && sequence >= 0L)
    }
}

fun interface HandTrackingListener {
    fun onHandFrame(frame: HandFrame)
}

/** Provider lifecycle boundary; results carry their source frame, capture time, confidence, and tracking loss. */
interface HandTrackingProvider {
    val providerId: String
    fun start(listener: HandTrackingListener)
    fun stop()
}
