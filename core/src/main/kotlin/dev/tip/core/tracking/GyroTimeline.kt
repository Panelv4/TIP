package dev.tip.core.tracking

import dev.tip.core.math.Quaternion
import dev.tip.core.math.Vec3

/** Timestamped gyro integration. The first gyro sample defines an arbitrary device-orientation origin. */
data class OrientationEstimate(
    val timestampNs: Long,
    val worldFromDevice: Quaternion,
    val nearestSampleDeltaNs: Long,
    val accuracy: Int,
    val extrapolated: Boolean,
)

class GyroTimeline(
    private val capacity: Int = 512,
    private val maximumInterpolationGapNs: Long = 100_000_000L,
    private val maximumExtrapolationNs: Long = 25_000_000L,
) {
    private data class Sample(
        val timestampNs: Long,
        val orientation: Quaternion,
        val angularVelocity: Vec3,
        val accuracy: Int,
    )

    private val samples = ArrayList<Sample>(capacity)
    private var orientation = Quaternion.IDENTITY

    init {
        require(capacity >= 2)
        require(maximumInterpolationGapNs > 0L && maximumExtrapolationNs >= 0L)
    }

    @Synchronized
    fun reset() {
        samples.clear()
        orientation = Quaternion.IDENTITY
    }

    /** Returns false for duplicate/out-of-order timestamps, which are not integrated. */
    @Synchronized
    fun add(timestampNs: Long, angularVelocityRadPerSecond: Vec3, accuracy: Int): Boolean {
        if (timestampNs <= 0L || !angularVelocityRadPerSecond.isFinite()) return false
        val previous = samples.lastOrNull()
        if (previous != null && timestampNs <= previous.timestampNs) return false

        if (previous == null) {
            orientation = Quaternion.IDENTITY
        } else {
            val dtNs = timestampNs - previous.timestampNs
            if (dtNs <= maximumInterpolationGapNs) {
                val dt = dtNs / 1_000_000_000.0
                val midpointOmega = (previous.angularVelocity + angularVelocityRadPerSecond) * 0.5
                orientation = (orientation * Quaternion.fromAngularVelocity(midpointOmega, dt)).normalized()
            }
            // A long sampling gap is explicit: retain the last orientation instead of integrating
            // a stale angular velocity across an unknown interval.
        }

        samples += Sample(timestampNs, orientation, angularVelocityRadPerSecond, accuracy)
        if (samples.size > capacity) samples.removeAt(0)
        return true
    }

    @Synchronized
    fun orientationAt(timestampNs: Long): OrientationEstimate? {
        if (samples.isEmpty() || timestampNs <= 0L) return null
        val insertion = lowerBound(timestampNs)
        if (insertion < samples.size && samples[insertion].timestampNs == timestampNs) {
            val sample = samples[insertion]
            return OrientationEstimate(timestampNs, sample.orientation, 0L, sample.accuracy, false)
        }

        if (insertion == 0) {
            val first = samples.first()
            val delta = first.timestampNs - timestampNs
            if (delta > maximumExtrapolationNs) return null
            return OrientationEstimate(timestampNs, first.orientation, delta, first.accuracy, false)
        }

        if (insertion == samples.size) {
            val last = samples.last()
            val delta = timestampNs - last.timestampNs
            if (delta > maximumExtrapolationNs) return null
            val orientationAtTime = if (delta > 0L) {
                (last.orientation * Quaternion.fromAngularVelocity(
                    last.angularVelocity,
                    delta / 1_000_000_000.0,
                )).normalized()
            } else {
                last.orientation
            }
            return OrientationEstimate(timestampNs, orientationAtTime, delta, last.accuracy, delta > 0L)
        }

        val before = samples[insertion - 1]
        val after = samples[insertion]
        val gap = after.timestampNs - before.timestampNs
        if (gap > maximumInterpolationGapNs) return null
        val t = (timestampNs - before.timestampNs).toDouble() / gap
        val nearest = minOf(timestampNs - before.timestampNs, after.timestampNs - timestampNs)
        val accuracy = if (t <= 0.5) before.accuracy else after.accuracy
        return OrientationEstimate(
            timestampNs,
            before.orientation.slerp(after.orientation, t),
            nearest,
            accuracy,
            false,
        )
    }

    @Synchronized
    fun sampleCount(): Int = samples.size

    private fun lowerBound(timestampNs: Long): Int {
        var low = 0
        var high = samples.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (samples[middle].timestampNs < timestampNs) low = middle + 1 else high = middle
        }
        return low
    }
}
