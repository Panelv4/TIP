package dev.tip.core.diagnostics

import java.util.ArrayDeque

/** A rolling timestamp-window rate counter. Only observed events contribute to the rate. */
class FrameRateCounter(
    private val windowNs: Long = 1_000_000_000L,
    private val maximumSamples: Int = 240,
) {
    private val timestamps = ArrayDeque<Long>()

    init {
        require(windowNs > 0L && maximumSamples >= 2)
    }

    @Synchronized
    fun record(timestampNs: Long): Double {
        if (timestampNs <= 0L) return rate()
        if (timestamps.isNotEmpty() && timestampNs <= timestamps.peekLast()) return rate()
        timestamps.addLast(timestampNs)
        trim(timestampNs)
        return rate()
    }

    @Synchronized
    fun rate(): Double {
        if (timestamps.size < 2) return 0.0
        val elapsed = timestamps.peekLast() - timestamps.peekFirst()
        if (elapsed <= 0L) return 0.0
        return (timestamps.size - 1) * 1_000_000_000.0 / elapsed
    }

    @Synchronized
    fun reset() = timestamps.clear()

    private fun trim(nowNs: Long) {
        val cutoff = nowNs - windowNs
        while (timestamps.size > 2 && timestamps.peekFirst() < cutoff) timestamps.removeFirst()
        while (timestamps.size > maximumSamples) timestamps.removeFirst()
    }
}
