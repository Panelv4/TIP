package dev.tip.core.voice

/**
 * Detects the "Hey TIP" wake phrase in a recognizer transcript.
 *
 * Speech engines rarely emit a short brand word letter-perfectly, so a small set of exact
 * phonetic neighbours is accepted (deliberately minus common English words such as "top",
 * which would false-trigger constantly). A bare wake word with no task is reported as
 * wake-only so the caller can arm command listening instead of running anything.
 *
 * This is an original TIP implementation of the general wake-phrase idea; it does not
 * copy any other project's parser.
 */
object WakePhraseParser {

    data class WakeResult(
        /** True when the transcript contained the wake phrase. */
        val wakeDetected: Boolean,
        /** The task after the wake phrase, or null for wake-only / no-wake transcripts. */
        val command: String?,
    )

    private val FILLERS = setOf("hey", "hi", "hello", "ok", "okay", "yo", "please", "um", "uh", "ah")
    private val TRAILING_VERBS = setOf("do", "please", "now")

    private val WAKE_TOKENS = setOf(
        "tip", "tips", "tipp", "tipps", "tib", "kip", "teep", "typ", "tipi",
    )

    fun parse(raw: String): WakeResult {
        val tokens = tokenize(raw)
        if (tokens.isEmpty()) return WakeResult(false, null)
        var index = 0
        while (index < tokens.lastIndex && tokens[index] in FILLERS) index++
        val rest = tokens.drop(index)
        val afterWake = when {
            rest.size >= 3 && rest[0] == "t" && rest[1] == "i" && rest[2] == "p" -> rest.drop(3)
            rest.isNotEmpty() && rest[0] in WAKE_TOKENS -> rest.drop(1)
            else -> null
        } ?: return WakeResult(false, null)
        var commandTokens = afterWake
        while (commandTokens.isNotEmpty() && commandTokens.first() in TRAILING_VERBS) {
            commandTokens = commandTokens.drop(1)
        }
        val command = commandTokens.joinToString(" ").takeIf { it.length >= 2 }
        return WakeResult(wakeDetected = true, command = command)
    }

    fun isWakeOnly(raw: String): Boolean {
        val result = parse(raw)
        return result.wakeDetected && result.command == null
    }

    /** Returns the task with any wake phrase removed, or null when no wake phrase is present. */
    fun stripWake(raw: String): String? = parse(raw).command

    private fun tokenize(raw: String): List<String> =
        raw.lowercase()
            .replace(Regex("[^a-z0-9-]"), " ")
            .split(' ')
            .map { it.trim('-') }
            .filter { it.isNotEmpty() }
}
