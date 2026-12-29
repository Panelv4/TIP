package dev.tip.core.virtual

/**
 * Small, safe arithmetic evaluator for TIP's virtual calculator panel.
 *
 * Supports `+ - * / %` (and the display glyphs `× ÷`), parentheses, unary signs, and
 * decimals. This is a hand-written recursive-descent parser over a closed token set —
 * it cannot execute code, and every failure is a typed [CalculatorResult.Error].
 */
object CalculatorEngine {

    sealed interface CalculatorResult {
        data class Value(val value: Double) : CalculatorResult
        data class Error(val message: String) : CalculatorResult
    }

    private const val MAX_EXPRESSION_LENGTH = 200

    fun evaluate(expression: String): CalculatorResult {
        val text = expression.trim()
        if (text.isEmpty()) return CalculatorResult.Error("Enter a calculation")
        if (text.length > MAX_EXPRESSION_LENGTH) return CalculatorResult.Error("Too long")
        return try {
            val parser = Parser(tokenize(text))
            val value = parser.parseExpression()
            parser.expectEnd()
            if (!value.isFinite()) CalculatorResult.Error("Out of range") else CalculatorResult.Value(value)
        } catch (error: ParseException) {
            CalculatorResult.Error(error.message ?: "Invalid calculation")
        } catch (_: Exception) {
            CalculatorResult.Error("Invalid calculation")
        }
    }

    /** Stable display formatting: integers without a decimal tail, otherwise trimmed decimals. */
    fun formatValue(value: Double): String {
        if (!value.isFinite()) return "Error"
        if (value == 0.0) return "0"
        val asLong = value.toLong()
        if (kotlin.math.abs(value - asLong.toDouble()) < 1e-9 && kotlin.math.abs(value) < 1e15) {
            return asLong.toString()
        }
        var text = String.format(java.util.Locale.US, "%.10f", value).trimEnd('0').trimEnd('.')
        if (text == "-0") text = "0"
        return text
    }

    private class ParseException(message: String) : Exception(message)

    private sealed interface Token {
        data class Number(val value: Double) : Token
        data object Plus : Token
        data object Minus : Token
        data object Multiply : Token
        data object Divide : Token
        data object Percent : Token
        data object Open : Token
        data object Close : Token
    }

    private fun tokenize(text: String): List<Token> {
        val tokens = ArrayList<Token>()
        var index = 0
        while (index < text.length) {
            val ch = text[index]
            when {
                ch.isWhitespace() -> index++
                ch.isDigit() || ch == '.' -> {
                    val start = index
                    var dots = 0
                    while (index < text.length && (text[index].isDigit() || text[index] == '.')) {
                        if (text[index] == '.') dots++
                        index++
                    }
                    val literal = text.substring(start, index)
                    if (dots > 1) throw ParseException("Invalid number")
                    val value = literal.toDoubleOrNull() ?: throw ParseException("Invalid number")
                    tokens += Token.Number(value)
                }
                ch == '+' -> { tokens += Token.Plus; index++ }
                ch == '-' || ch == '−' -> { tokens += Token.Minus; index++ }
                ch == '*' || ch == '×' || ch == 'x' -> { tokens += Token.Multiply; index++ }
                ch == '/' || ch == '÷' -> { tokens += Token.Divide; index++ }
                ch == '%' -> { tokens += Token.Percent; index++ }
                ch == '(' -> { tokens += Token.Open; index++ }
                ch == ')' -> { tokens += Token.Close; index++ }
                else -> throw ParseException("Invalid character")
            }
        }
        if (tokens.isEmpty()) throw ParseException("Enter a calculation")
        return tokens
    }

    private class Parser(private val tokens: List<Token>) {
        private var position = 0

        fun expectEnd() {
            if (position != tokens.size) throw ParseException("Unexpected input")
        }

        fun parseExpression(): Double {
            var value = parseTerm()
            while (true) {
                value = when (peek()) {
                    Token.Plus -> { next(); value + parseTerm() }
                    Token.Minus -> { next(); value - parseTerm() }
                    else -> return value
                }
            }
        }

        private fun parseTerm(): Double {
            var value = parseFactor()
            while (true) {
                value = when (peek()) {
                    Token.Multiply -> { next(); value * parseFactor() }
                    Token.Divide -> {
                        next()
                        val divisor = parseFactor()
                        if (divisor == 0.0) throw ParseException("Can't divide by 0")
                        value / divisor
                    }
                    Token.Percent -> {
                        next()
                        val divisor = parseFactor()
                        if (divisor == 0.0) throw ParseException("Can't divide by 0")
                        value % divisor
                    }
                    else -> return value
                }
            }
        }

        private fun parseFactor(): Double {
            return when (peek()) {
                Token.Plus -> { next(); parseFactor() }
                Token.Minus -> { next(); -parseFactor() }
                else -> parsePrimary()
            }
        }

        private fun parsePrimary(): Double {
            return when (val token = next()) {
                is Token.Number -> token.value
                Token.Open -> {
                    val value = parseExpression()
                    if (next() != Token.Close) throw ParseException("Missing )")
                    value
                }
                else -> throw ParseException("Expected a number")
            }
        }

        private fun peek(): Token? = tokens.getOrNull(position)

        private fun next(): Token? {
            val token = tokens.getOrNull(position) ?: throw ParseException("Unexpected end")
            position++
            return token
        }
    }
}

/**
 * Stateful editing session behind the virtual calculator panel: keeps the expression being
 * typed, and replaces it with the formatted result (or an error word) on `=`.
 */
class CalculatorSession {

    var expression: String = ""
        private set

    var display: String = "0"
        private set

    fun clear() {
        expression = ""
        display = "0"
    }

    fun backspace() {
        if (expression.isNotEmpty()) expression = expression.dropLast(1)
        display = expression.ifEmpty { "0" }
    }

    /** Appends one keypad token (digit, dot, operator glyph, or parenthesis). */
    fun append(token: String) {
        if (token.length == 1) {
            if ((expression == ERROR_WORD || expression == OVERFLOW_WORD) && token.first().isDigit()) {
                expression = ""
            }
            if (expression.length < MAX_INPUT_LENGTH) expression += token
            display = expression.ifEmpty { "0" }
        }
    }

    fun equals(): String {
        return when (val result = CalculatorEngine.evaluate(expression)) {
            is CalculatorEngine.CalculatorResult.Value -> {
                expression = CalculatorEngine.formatValue(result.value)
                display = expression
                display
            }
            is CalculatorEngine.CalculatorResult.Error -> {
                expression = if (result.message.contains("divide", ignoreCase = true)) ERROR_WORD else OVERFLOW_WORD
                display = result.message
                display
            }
        }
    }

    private companion object {
        const val MAX_INPUT_LENGTH = 100
        const val ERROR_WORD = "Error"
        const val OVERFLOW_WORD = "Too long"
    }
}
