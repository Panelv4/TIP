package dev.tip.core.tracking

import dev.tip.core.math.Quaternion
import dev.tip.core.math.RigidPose
import dev.tip.core.math.Vec3

/** Pose tied to a camera capture timestamp, with validity kept separate from the numeric value. */
data class TimedPose(
    val timestampNs: Long,
    val pose: RigidPose,
    val positionValid: Boolean,
    val orientationValid: Boolean,
    val confidence: Double,
    val state: TrackingState,
) {
    init {
        require(timestampNs > 0L)
        require(confidence in 0.0..1.0)
    }
}

/** Small bounded history used to sample a pose close to the displayed Camera2 preview timestamp. */
class PoseHistory(
    private val capacity: Int = 96,
    private val maximumInterpolationGapNs: Long = 120_000_000L,
) {
    private val poses = ArrayList<TimedPose>(capacity)

    init {
        require(capacity >= 2)
        require(maximumInterpolationGapNs > 0L)
    }

    @Synchronized
    fun add(sample: TimedPose) {
        if (poses.isNotEmpty() && sample.timestampNs <= poses.last().timestampNs) return
        poses += sample
        if (poses.size > capacity) poses.removeAt(0)
    }

    @Synchronized
    fun nearest(timestampNs: Long, maxDeltaNs: Long = maximumInterpolationGapNs): TimedPose? {
        if (poses.isEmpty() || timestampNs <= 0L) return null
        val insertion = lowerBound(timestampNs)
        val before = poses.getOrNull(insertion - 1)
        val after = poses.getOrNull(insertion)
        if (before == null) return after?.takeIf { it.timestampNs - timestampNs <= maxDeltaNs }
        if (after == null) return before.takeIf { timestampNs - it.timestampNs <= maxDeltaNs }

        val gap = after.timestampNs - before.timestampNs
        val beforeDelta = timestampNs - before.timestampNs
        val afterDelta = after.timestampNs - timestampNs
        if (gap > maximumInterpolationGapNs) {
            val nearest = if (beforeDelta <= afterDelta) before else after
            return nearest.takeIf { kotlin.math.abs(it.timestampNs - timestampNs) <= maxDeltaNs }
        }
        if (!before.positionValid || !after.positionValid || !before.orientationValid || !after.orientationValid) {
            val nearest = if (beforeDelta <= afterDelta) before else after
            return nearest.takeIf { kotlin.math.abs(it.timestampNs - timestampNs) <= maxDeltaNs }
        }

        val t = (beforeDelta.toDouble() / gap).coerceIn(0.0, 1.0)
        return TimedPose(
            timestampNs = timestampNs,
            pose = RigidPose(
                before.pose.position * (1.0 - t) + after.pose.position * t,
                before.pose.orientation.slerp(after.pose.orientation, t),
            ),
            positionValid = true,
            orientationValid = true,
            confidence = before.confidence * (1.0 - t) + after.confidence * t,
            state = if (before.state == TrackingState.TRACKING && after.state == TrackingState.TRACKING) {
                TrackingState.TRACKING
            } else {
                TrackingState.DEGRADED
            },
        )
    }

    @Synchronized
    fun latest(): TimedPose? = poses.lastOrNull()

    @Synchronized
    fun clear() = poses.clear()

    private fun lowerBound(timestampNs: Long): Int {
        var low = 0
        var high = poses.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (poses[middle].timestampNs < timestampNs) low = middle + 1 else high = middle
        }
        return low
    }
}
