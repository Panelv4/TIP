package dev.tip.core

import dev.tip.core.virtual.CalculatorEngine
import dev.tip.core.virtual.CalculatorSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CalculatorEngineTest {

    private fun valueOf(expression: String): Double {
        val result = CalculatorEngine.evaluate(expression)
        assertTrue("expected value for '$expression', got $result", result is CalculatorEngine.CalculatorResult.Value)
        return (result as CalculatorEngine.CalculatorResult.Value).value
    }

    private fun errorOf(expression: String): String {
        val result = CalculatorEngine.evaluate(expression)
        assertTrue("expected error for '$expression', got $result", result is CalculatorEngine.CalculatorResult.Error)
        return (result as CalculatorEngine.CalculatorResult.Error).message
    }

    @Test
    fun evaluatesWithPrecedenceParenthesesAndGlyphs() {
        assertEquals(14.0, valueOf("2+3*4"), 0.0)
        assertEquals(20.0, valueOf("(2+3)*4"), 0.0)
        assertEquals(2.5, valueOf("10÷4"), 0.0)
        assertEquals(21.0, valueOf("10×2+1"), 0.0)
        assertEquals(-2.0, valueOf("-5+3"), 0.0)
        assertEquals(1.0, valueOf("10%3"), 0.0)
    }

    @Test
    fun rejectsInvalidInputWithoutThrowing() {
        assertTrue(errorOf("").isNotBlank())
        assertTrue(errorOf("2+").isNotBlank())
        assertTrue(errorOf("2..3").isNotBlank())
        assertTrue(errorOf("open(settings)").isNotBlank())
        assertTrue(errorOf("1/0").contains("divide", ignoreCase = true))
        assertTrue(errorOf("(2+3").isNotBlank())
    }

    @Test
    fun formatsResultsStably() {
        assertEquals("0", CalculatorEngine.formatValue(0.0))
        assertEquals("14", CalculatorEngine.formatValue(14.0))
        assertEquals("2.5", CalculatorEngine.formatValue(2.5))
        assertEquals("0.3", CalculatorEngine.formatValue(0.1 + 0.2))
        assertEquals("-7", CalculatorEngine.formatValue(-7.0))
    }

    @Test
    fun sessionEditsAndEvaluates() {
        val session = CalculatorSession()
        assertEquals("0", session.display)
        session.append("2")
        session.append("+")
        session.append("3")
        assertEquals("2+3", session.display)
        assertEquals("5", session.equals())
        session.backspace()
        assertEquals("0", session.display)

        session.append("1")
        session.append("2")
        session.backspace()
        assertEquals("1", session.display)
        session.clear()
        assertEquals("0", session.display)
    }

    @Test
    fun sessionRecoversFromErrorOnNextDigit() {
        val session = CalculatorSession()
        session.append("1")
        session.append("÷")
        session.append("0")
        assertTrue(session.equals().contains("divide", ignoreCase = true))
        session.append("7")
        assertEquals("7", session.display)
    }
}
