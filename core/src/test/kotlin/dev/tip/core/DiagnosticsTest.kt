package dev.tip.core

import dev.tip.core.diagnostics.FrameRateCounter
import org.junit.Assert.assertEquals
import org.junit.Test

class DiagnosticsTest {
    @Test
    fun frameRateUsesObservedTimestampsAndRejectsOutOfOrderSamples() {
        val counter = FrameRateCounter(windowNs = 1_000_000_000L)
        assertEquals(0.0, counter.record(1_000_000_000L), 0.0)
        assertEquals(10.0, counter.record(1_100_000_000L), 1e-9)
        assertEquals(10.0, counter.record(1_050_000_000L), 1e-9)
        assertEquals(10.0, counter.record(1_200_000_000L), 1e-9)
    }
}
