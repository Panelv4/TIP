package dev.tip.core.agent

import dev.tip.core.workspace.PanelContent
import dev.tip.core.workspace.SpatialObject
import dev.tip.core.workspace.SpatialObjectKind

/** Strict versioned JSON boundary for model-generated spatial actions. */
sealed interface SpatialActionParseResult {
    data class Accepted(val decision: SpatialAgentDecision) : SpatialActionParseResult
    data class Rejected(val reason: String) : SpatialActionParseResult
}

/**
 * Parses exactly one JSON object. It rejects markdown fences, prose, duplicate keys, unknown fields,
 * non-finite numbers, unsupported action names, and trailing data. There is deliberately no fallback
 * to natural-language interpretation at this boundary.
 */
object SpatialActionParser {
    private const val MAX_RESPONSE_LENGTH = 8_192
    private const val MAX_STRING_LENGTH = 2_000
    private const val MAX_NOTE_LENGTH = 500
    private const val MAX_NAME_LENGTH = 80

    fun parse(raw: String?): SpatialActionParseResult {
        if (raw.isNullOrBlank()) return reject("Model returned an empty response.")
        if (raw.length > MAX_RESPONSE_LENGTH) return reject("Model response exceeded the size limit.")
        return try {
            val root = JsonReader(raw).readDocument() as? JsonValue.ObjectValue
                ?: return reject("Response must be one JSON object.")
            decode(root.fields)
        } catch (error: JsonSyntaxException) {
            reject("Invalid action JSON: ${error.message}.")
        } catch (_: Exception) {
            reject("Invalid action JSON.")
        }
    }

    private fun decode(root: Map<String, JsonValue>): SpatialActionParseResult {
        val rootKeys = setOf("version", "action", "arguments", "message")
        if (root.keys.any { it !in rootKeys }) return reject("Unknown top-level field.")
        val version = root["version"] as? JsonValue.NumberValue ?: return reject("Missing integer protocol version.")
        if (version.raw != "1") return reject("Only spatial action protocol version 1 is supported.")
        val actionName = (root["action"] as? JsonValue.StringValue)?.value ?: return reject("Missing action name.")
        val arguments = (root["arguments"] as? JsonValue.ObjectValue)?.fields ?: return reject("Arguments must be a JSON object.")
        val messageValue = root["message"]
        if (messageValue != null && messageValue !is JsonValue.StringValue) return reject("message must be a string.")
        val message = (messageValue as? JsonValue.StringValue)?.value
        if (message != null && message.length > MAX_STRING_LENGTH) return reject("Message is too long.")

        val action: SpatialAction = when (actionName) {
            "place_object" -> {
                if (!arguments.hasOnly("kind", "name", "distance", "offset_x", "offset_y") || !arguments.hasRequired("kind", "name")) {
                    return reject("place_object requires kind and name; only distance, offset_x, and offset_y are optional.")
                }
                val kind = when ((arguments.string("kind") ?: "").lowercase()) {
                    "cube" -> SpatialObjectKind.CUBE
                    "panel" -> SpatialObjectKind.PANEL
                    else -> return reject("place_object kind must be cube or panel.")
                }
                val name = arguments.string("name")?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_NAME_LENGTH }
                    ?: return reject("Object name must contain 1..$MAX_NAME_LENGTH characters.")
                val distance = arguments.optionalNumber("distance", 0.9) ?: return reject("distance must be a finite JSON number.")
                val offsetX = arguments.optionalNumber("offset_x", 0.0) ?: return reject("offset_x must be a finite JSON number.")
                val offsetY = arguments.optionalNumber("offset_y", 0.0) ?: return reject("offset_y must be a finite JSON number.")
                if (distance !in 0.2..4.0 || absValue(offsetX) > 2.0 || absValue(offsetY) > 2.0) {
                    return reject("Placement values are outside the supported range.")
                }
                SpatialAction.PlaceObject(kind, name, distance, offsetX, offsetY)
            }
            "open_virtual_panel" -> {
                if (!arguments.hasOnly("content", "name", "source", "distance", "offset_x", "offset_y") || !arguments.hasRequired("content")) {
                    return reject("open_virtual_panel requires content; name, source, distance, offset_x, and offset_y are optional.")
                }
                val content = when ((arguments.string("content") ?: "").lowercase()) {
                    "calculator" -> PanelContent.CALCULATOR
                    "youtube" -> PanelContent.YOUTUBE
                    else -> return reject("open_virtual_panel content must be calculator or youtube.")
                }
                val defaultName = if (content == PanelContent.CALCULATOR) "Calculator" else "YouTube screen"
                val name = if (arguments.containsKey("name")) {
                    arguments.string("name")?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_NAME_LENGTH }
                        ?: return reject("Object name must contain 1..$MAX_NAME_LENGTH characters.")
                } else {
                    defaultName
                }
                val source = when (val value = arguments["source"]) {
                    null, JsonValue.NullValue -> null
                    is JsonValue.StringValue -> value.value.takeIf {
                        it.isNotBlank() && it.length <= SpatialObject.MAX_PANEL_SOURCE_LENGTH && it.none { c -> c == '\n' || c == '\r' }
                    } ?: return reject("Panel source must contain 1..${SpatialObject.MAX_PANEL_SOURCE_LENGTH} characters without line breaks.")
                    else -> return reject("Panel source must be a string.")
                }
                if (content != PanelContent.YOUTUBE && source != null) {
                    return reject("Only YouTube panels may carry a source.")
                }
                val distance = arguments.optionalNumber("distance", 0.9) ?: return reject("distance must be a finite JSON number.")
                val offsetX = arguments.optionalNumber("offset_x", 0.0) ?: return reject("offset_x must be a finite JSON number.")
                val offsetY = arguments.optionalNumber("offset_y", 0.0) ?: return reject("offset_y must be a finite JSON number.")
                if (distance !in 0.2..4.0 || absValue(offsetX) > 2.0 || absValue(offsetY) > 2.0) {
                    return reject("Placement values are outside the supported range.")
                }
                SpatialAction.OpenVirtualPanel(content, name, source, distance, offsetX, offsetY)
            }
            "set_panel_source" -> {
                if (!arguments.hasExactly("object_id", "source")) return reject("set_panel_source requires object_id and source.")
                val id = arguments.requiredId("object_id") ?: return reject("object_id must be a non-empty string.")
                val source = arguments.string("source")?.takeIf {
                    it.isNotBlank() && it.length <= SpatialObject.MAX_PANEL_SOURCE_LENGTH && it.none { c -> c == '\n' || c == '\r' }
                } ?: return reject("Panel source must contain 1..${SpatialObject.MAX_PANEL_SOURCE_LENGTH} characters without line breaks.")
                SpatialAction.SetPanelSource(id, source)
            }
            "translate_object" -> {
                if (!arguments.hasExactly("object_id", "dx", "dy", "dz")) return reject("translate_object requires object_id, dx, dy, and dz.")
                val id = arguments.requiredId("object_id") ?: return reject("object_id must be a non-empty string.")
                val dx = arguments.requiredNumber("dx") ?: return reject("dx must be a finite JSON number.")
                val dy = arguments.requiredNumber("dy") ?: return reject("dy must be a finite JSON number.")
                val dz = arguments.requiredNumber("dz") ?: return reject("dz must be a finite JSON number.")
                if (kotlin.math.sqrt(dx * dx + dy * dy + dz * dz) > 2.0) return reject("Translation exceeds the per-action limit.")
                SpatialAction.TranslateObject(id, dx, dy, dz)
            }
            "resize_object" -> {
                if (!arguments.hasExactly("object_id", "factor")) return reject("resize_object requires object_id and factor.")
                val id = arguments.requiredId("object_id") ?: return reject("object_id must be a non-empty string.")
                val factor = arguments.requiredNumber("factor") ?: return reject("factor must be a finite JSON number.")
                if (factor !in 0.25..4.0) return reject("Resize factor is outside the supported range.")
                SpatialAction.ResizeObject(id, factor)
            }
            "rotate_object" -> {
                if (!arguments.hasExactly("object_id", "degrees")) return reject("rotate_object requires object_id and degrees.")
                val id = arguments.requiredId("object_id") ?: return reject("object_id must be a non-empty string.")
                val degrees = arguments.requiredNumber("degrees") ?: return reject("degrees must be a finite JSON number.")
                if (absValue(degrees) > 180.0) return reject("Rotation is outside the supported range.")
                SpatialAction.RotateObject(id, degrees)
            }
            "select_object" -> {
                if (!arguments.hasExactly("object_id")) return reject("select_object requires object_id (a string or null).")
                val id = when (val value = arguments["object_id"]) {
                    JsonValue.NullValue -> null
                    is JsonValue.StringValue -> value.value.takeIf { it.isNotBlank() && it.length <= 96 }
                        ?: return reject("object_id must be a non-empty string or null.")
                    else -> return reject("object_id must be a non-empty string or null.")
                }
                SpatialAction.SelectObject(id)
            }
            "delete_object" -> {
                if (!arguments.hasExactly("object_id")) return reject("delete_object requires object_id.")
                SpatialAction.DeleteObject(arguments.requiredId("object_id") ?: return reject("object_id must be a non-empty string."))
            }
            "clear_workspace" -> {
                if (arguments.isNotEmpty()) return reject("clear_workspace takes no arguments.")
                SpatialAction.ClearWorkspace
            }
            "query_workspace" -> {
                if (arguments.isNotEmpty()) return reject("query_workspace takes no arguments.")
                SpatialAction.QueryWorkspace
            }
            "say" -> {
                if (!arguments.hasExactly("text")) return reject("say requires text.")
                val text = arguments.requiredString("text")?.takeIf { it.length <= MAX_STRING_LENGTH }
                    ?: return reject("say text must contain at most $MAX_STRING_LENGTH characters.")
                if (text.isBlank()) return reject("say text cannot be blank.")
                SpatialAction.Say(text)
            }
            "remember" -> {
                if (!arguments.hasExactly("note")) return reject("remember requires note.")
                val note = arguments.requiredString("note")?.trim()?.takeIf { it.isNotEmpty() && it.length <= MAX_NOTE_LENGTH }
                    ?: return reject("Memory note must contain 1..$MAX_NOTE_LENGTH characters.")
                SpatialAction.Remember(note)
            }
            "ask_user" -> {
                if (!arguments.hasExactly("question")) return reject("ask_user requires question.")
                val question = arguments.requiredString("question")?.takeIf { it.isNotBlank() && it.length <= MAX_STRING_LENGTH }
                    ?: return reject("Question must contain 1..$MAX_STRING_LENGTH characters.")
                SpatialAction.AskUser(question)
            }
            "done" -> {
                if (!arguments.hasExactly("summary")) return reject("done requires summary.")
                val summary = arguments.requiredString("summary")?.takeIf { it.length <= MAX_STRING_LENGTH }
                    ?: return reject("Completion summary must be a string.")
                SpatialAction.Done(summary)
            }
            "fail" -> {
                if (!arguments.hasExactly("reason")) return reject("fail requires reason.")
                val reason = arguments.requiredString("reason")?.takeIf { it.isNotBlank() && it.length <= MAX_STRING_LENGTH }
                    ?: return reject("Failure reason must contain 1..$MAX_STRING_LENGTH characters.")
                SpatialAction.Fail(reason)
            }
            else -> return reject("Unsupported spatial action.")
        }
        return SpatialActionParseResult.Accepted(SpatialAgentDecision(action, message))
    }

    private fun reject(reason: String) = SpatialActionParseResult.Rejected(reason)
    private fun absValue(value: Double) = kotlin.math.abs(value)

    private fun Map<String, JsonValue>.hasExactly(vararg keys: String): Boolean = this.keys == keys.toSet()
    private fun Map<String, JsonValue>.hasOnly(vararg keys: String): Boolean = keys.toSet().containsAll(this.keys)
    private fun Map<String, JsonValue>.hasRequired(vararg keys: String): Boolean = keys.all(this::containsKey)
    private fun Map<String, JsonValue>.string(key: String): String? = (this[key] as? JsonValue.StringValue)?.value
    private fun Map<String, JsonValue>.number(key: String): Double? = (this[key] as? JsonValue.NumberValue)?.value
    private fun Map<String, JsonValue>.optionalNumber(key: String, default: Double): Double? =
        if (!containsKey(key)) default else number(key)?.takeIf { it.isFinite() }
    private fun Map<String, JsonValue>.requiredId(key: String): String? =
        string(key)?.takeIf { it.isNotBlank() && it.length <= 96 }
    private fun Map<String, JsonValue>.requiredString(key: String): String? =
        string(key)?.takeIf { it.isNotBlank() && it.length <= MAX_STRING_LENGTH }
    private fun Map<String, JsonValue>.requiredNumber(key: String): Double? = number(key)?.takeIf { it.isFinite() }

    private sealed interface JsonValue {
        data class ObjectValue(val fields: Map<String, JsonValue>) : JsonValue
        data class ArrayValue(val values: List<JsonValue>) : JsonValue
        data class StringValue(val value: String) : JsonValue
        data class NumberValue(val raw: String, val value: Double) : JsonValue
        data class BooleanValue(val value: Boolean) : JsonValue
        data object NullValue : JsonValue
    }

    private class JsonSyntaxException(message: String) : IllegalArgumentException(message)

    private class JsonReader(private val source: String) {
        private var index = 0

        fun readDocument(): JsonValue {
            skipWhitespace()
            val value = readValue(depth = 0)
            skipWhitespace()
            if (index != source.length) fail("trailing data")
            return value
        }

        private fun readValue(depth: Int): JsonValue {
            if (depth > 12) fail("nesting limit exceeded")
            skipWhitespace()
            if (index >= source.length) fail("unexpected end")
            return when (source[index]) {
                '{' -> readObject(depth + 1)
                '[' -> readArray(depth + 1)
                '"' -> JsonValue.StringValue(readString())
                't' -> { readLiteral("true"); JsonValue.BooleanValue(true) }
                'f' -> { readLiteral("false"); JsonValue.BooleanValue(false) }
                'n' -> { readLiteral("null"); JsonValue.NullValue }
                '-', in '0'..'9' -> readNumber()
                else -> fail("unexpected token")
            }
        }

        private fun readObject(depth: Int): JsonValue.ObjectValue {
            expect('{')
            skipWhitespace()
            val fields = LinkedHashMap<String, JsonValue>()
            if (consume('}')) return JsonValue.ObjectValue(fields)
            while (true) {
                skipWhitespace()
                if (index >= source.length || source[index] != '"') fail("object key must be a string")
                val key = readString()
                if (fields.containsKey(key)) fail("duplicate object key")
                skipWhitespace()
                expect(':')
                fields[key] = readValue(depth)
                if (fields.size > 32) fail("too many object fields")
                skipWhitespace()
                if (consume('}')) break
                expect(',')
            }
            return JsonValue.ObjectValue(fields)
        }

        private fun readArray(depth: Int): JsonValue.ArrayValue {
            expect('[')
            skipWhitespace()
            val values = ArrayList<JsonValue>()
            if (consume(']')) return JsonValue.ArrayValue(values)
            while (true) {
                values += readValue(depth)
                if (values.size > 32) fail("array limit exceeded")
                skipWhitespace()
                if (consume(']')) break
                expect(',')
            }
            return JsonValue.ArrayValue(values)
        }

        private fun readString(): String {
            expect('"')
            val result = StringBuilder()
            while (index < source.length) {
                val char = source[index++]
                when {
                    char == '"' -> {
                        if (result.length > MAX_STRING_LENGTH) fail("string limit exceeded")
                        return result.toString()
                    }
                    char == '\\' -> {
                        if (index >= source.length) fail("incomplete escape")
                        when (val escaped = source[index++]) {
                            '"' -> result.append('"')
                            '\\' -> result.append('\\')
                            '/' -> result.append('/')
                            'b' -> result.append('\b')
                            'f' -> result.append('\u000c')
                            'n' -> result.append('\n')
                            'r' -> result.append('\r')
                            't' -> result.append('\t')
                            'u' -> result.append(readUnicodeEscape())
                            else -> fail("invalid escape")
                        }
                    }
                    char.code < 0x20 -> fail("unescaped control character")
                    else -> result.append(char)
                }
                if (result.length > MAX_STRING_LENGTH) fail("string limit exceeded")
            }
            fail("unterminated string")
        }

        private fun readUnicodeEscape(): Char {
            if (index + 4 > source.length) fail("incomplete unicode escape")
            val value = source.substring(index, index + 4).toIntOrNull(16) ?: fail("invalid unicode escape")
            index += 4
            return value.toChar()
        }

        private fun readNumber(): JsonValue.NumberValue {
            val start = index
            consume('-')
            if (consume('0')) {
                if (index < source.length && source[index] in '0'..'9') fail("leading zero")
            } else {
                if (index >= source.length || source[index] !in '1'..'9') fail("invalid number")
                while (index < source.length && source[index] in '0'..'9') index++
            }
            if (consume('.')) {
                if (index >= source.length || source[index] !in '0'..'9') fail("invalid fraction")
                while (index < source.length && source[index] in '0'..'9') index++
            }
            if (index < source.length && (source[index] == 'e' || source[index] == 'E')) {
                index++
                if (index < source.length && (source[index] == '+' || source[index] == '-')) index++
                if (index >= source.length || source[index] !in '0'..'9') fail("invalid exponent")
                while (index < source.length && source[index] in '0'..'9') index++
            }
            val raw = source.substring(start, index)
            val value = raw.toDoubleOrNull()?.takeIf { it.isFinite() } ?: fail("number must be finite")
            return JsonValue.NumberValue(raw, value)
        }

        private fun readLiteral(literal: String) {
            if (!source.startsWith(literal, index)) fail("invalid literal")
            index += literal.length
        }

        private fun expect(char: Char) {
            skipWhitespace()
            if (index >= source.length || source[index] != char) fail("expected '$char'")
            index++
        }

        private fun consume(char: Char): Boolean {
            if (index < source.length && source[index] == char) {
                index++
                return true
            }
            return false
        }

        private fun skipWhitespace() {
            while (index < source.length && source[index] in setOf(' ', '\n', '\r', '\t')) index++
        }

        private fun fail(message: String): Nothing = throw JsonSyntaxException(message)
    }
}
