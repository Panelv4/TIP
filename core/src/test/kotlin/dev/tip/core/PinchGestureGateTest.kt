package dev.tip.core

import dev.tip.core.input.PinchGestureGate
import dev.tip.core.math.Vec2
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PinchGestureGateTest {
    @Test
    fun pinchUsesPalmNormalizedRatioAndHysteresis() {
        val gate = PinchGestureGate(closeRatio = 0.30, openRatio = 0.44, minimumPalmWidth = 18.0)
        val indexMcp = Vec2(100.0, 100.0)
        val pinkyMcp = Vec2(200.0, 100.0)

        assertEquals(false, gate.update(Vec2(100.0, 100.0), Vec2(145.0, 100.0), indexMcp, pinkyMcp))
        assertEquals(true, gate.update(Vec2(100.0, 100.0), Vec2(125.0, 100.0), indexMcp, pinkyMcp))
        // Remains closed inside the hysteresis band.
        assertEquals(true, gate.update(Vec2(100.0, 100.0), Vec2(138.0, 100.0), indexMcp, pinkyMcp))
        assertEquals(false, gate.update(Vec2(100.0, 100.0), Vec2(146.0, 100.0), indexMcp, pinkyMcp))
        assertFalse(gate.isPinching)
    }

    @Test
    fun invalidOrTinyHandCannotStartAPinchAndResetClearsState() {
        val gate = PinchGestureGate(minimumPalmWidth = 18.0)
        assertNull(gate.update(Vec2(0.0, 0.0), Vec2(0.0, 0.0), Vec2(1.0, 1.0), Vec2(2.0, 1.0)))
        assertFalse(gate.isPinching)
        assertNull(gate.update(Vec2(Double.NaN, 0.0), Vec2(0.0, 0.0), Vec2(0.0, 0.0), Vec2(100.0, 0.0)))
        assertFalse(gate.isPinching)

        assertTrue(gate.update(Vec2(0.0, 0.0), Vec2(10.0, 0.0), Vec2(0.0, 0.0), Vec2(100.0, 0.0))!!)
        gate.reset()
        assertFalse(gate.isPinching)
    }
}
