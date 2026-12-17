package dev.tip.core.apps

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** Small, bounded arithmetic parser for declarative app actions; it never evaluates source code. */
object SafeArithmeticEvaluator {
    private const val MAX_EXPRESSION_LENGTH = 256
    private const val MAX_ABSOLUTE_RESULT = 1.0e12

    fun evaluate(expression: String): String {
        require(expression.length <= MAX_EXPRESSION_LENGTH) { "Expression is too long" }
        val parser = Parser(expression)
        val value = parser.parse()
        require(value.isFinite() && kotlin.math.abs(value) <= MAX_ABSOLUTE_RESULT) { "Result is out of range" }
        return BigDecimal.valueOf(if (value == 0.0) 0.0 else value)
            .round(MathContext(15, RoundingMode.HALF_UP))
            .stripTrailingZeros()
            .toPlainString()
    }

    private class Parser(private val input: String) {
        private var index = 0

        fun parse(): Double {
            val result = expression()
            skipSpaces()
            require(index == input.length) { "Unexpected character at ${index + 1}" }
            return result
        }

        private fun expression(): Double {
            var value = term()
            while (true) {
                skipSpaces()
                value = when {
                    consume('+') -> value + term()
                    consume('-') -> value - term()
                    else -> return value
                }
            }
        }

        private fun term(): Double {
            var value = factor()
            while (true) {
                skipSpaces()
                value = when {
                    consume('*') -> value * factor()
                    consume('/') -> {
                        val divisor = factor()
                        require(divisor != 0.0) { "Cannot divide by zero" }
                        value / divisor
                    }
                    else -> return value
                }
                require(value.isFinite() && kotlin.math.abs(value) <= MAX_ABSOLUTE_RESULT) { "Intermediate result is out of range" }
            }
        }

        private fun factor(): Double {
            skipSpaces()
            if (consume('+')) return factor()
            if (consume('-')) return -factor()
            if (consume('(')) {
                val value = expression()
                skipSpaces()
                require(consume(')')) { "Missing closing parenthesis" }
                return value
            }
            return number()
        }

        private fun number(): Double {
            skipSpaces()
            val start = index
            var digits = 0
            while (index < input.length && input[index].isDigit()) {
                index++
                digits++
            }
            if (index < input.length && input[index] == '.') {
                index++
                while (index < input.length && input[index].isDigit()) {
                    index++
                    digits++
                }
            }
            require(digits > 0) { "Expected a number at ${start + 1}" }
            val value = input.substring(start, index).toDoubleOrNull()
                ?: throw IllegalArgumentException("Invalid number")
            require(value.isFinite()) { "Number is not finite" }
            return value
        }

        private fun consume(char: Char): Boolean {
            if (index < input.length && input[index] == char) {
                index++
                return true
            }
            return false
        }

        private fun skipSpaces() {
            while (index < input.length && input[index].isWhitespace()) index++
        }
    }
}
