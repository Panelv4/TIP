package dev.tip.core.voice

/**
 * Deterministic first-pass routing for a voice transcript, before any model is consulted.
 *
 * The router only rewrites the transcript into a canonical task for the existing bounded
 * spatial agent (or reports that the utterance was not for TIP / was wake-only). It never
 * executes anything itself, and it deliberately has no device-automation vocabulary:
 * TIP's virtual screens are in-scene panels, so "calculator" and "YouTube" mean TIP panels.
 */
sealed interface VoiceCommand {
    /** Bare wake word: arm command listening, run nothing. */
    data object WakeOnly : VoiceCommand

    /** Utterance did not contain the wake phrase where one was required. */
    data object NotForTip : VoiceCommand

    /** A spatial task for the existing agent, wake phrase already removed. */
    data class SpatialTask(val task: String) : VoiceCommand

    /** Open the in-scene virtual calculator panel. */
    data object OpenVirtualCalculator : VoiceCommand

    /**
     * Play on the in-scene virtual screen. [query] is a YouTube search query, a URL, or a
     * video id as spoken; null means "open a YouTube panel without a specific source".
     */
    data class PlayOnVirtualScreen(val query: String?) : VoiceCommand

    /** Mentions a virtual screen/panel but neither calculator nor YouTube: let the agent ask. */
    data class VirtualScreenQuestion(val task: String) : VoiceCommand
}

object VoiceCommandRouter {

    /**
     * @param wakeRequired true for wake-mode sessions (utterances without the wake phrase are
     * ignored); false for tap-to-talk / typed input (wake phrase is stripped when present,
     * otherwise the whole utterance is the command).
     */
    fun route(rawTranscript: String, wakeRequired: Boolean): VoiceCommand {
        val raw = rawTranscript.trim()
        if (raw.isEmpty()) return VoiceCommand.NotForTip
        val wake = WakePhraseParser.parse(raw)
        if (wake.wakeDetected) {
            val command = wake.command ?: return VoiceCommand.WakeOnly
            return classify(command)
        }
        if (wakeRequired) return VoiceCommand.NotForTip
        return classify(raw)
    }

    private fun classify(command: String): VoiceCommand {
        val lower = command.lowercase()
        val youtubeQuery = extractYoutubeQuery(command)
        val mentionsYouTube = "youtube" in lower || "you tube" in lower
        val mentionsCalculator = "calculator" in lower
        val mentionsVirtualScreen =
            "virtual screen" in lower || "virtual panel" in lower || "on the screen" in lower ||
                "on screen" in lower || "on the panel" in lower

        if (mentionsCalculator && (mentionsVirtualScreen || hasOpenVerb(lower) || "calculator" == lower.trim())) {
            return VoiceCommand.OpenVirtualCalculator
        }
        if (mentionsYouTube || (mentionsVirtualScreen && youtubeQuery != null)) {
            return VoiceCommand.PlayOnVirtualScreen(youtubeQuery)
        }
        if (mentionsCalculator) return VoiceCommand.OpenVirtualCalculator
        if (mentionsVirtualScreen) return VoiceCommand.VirtualScreenQuestion(command.trim())
        return VoiceCommand.SpatialTask(command.trim())
    }

    private fun hasOpenVerb(lower: String): Boolean =
        listOf("open", "show", "bring", "add", "place", "create", "launch").any { verb ->
            Regex("\\b$verb\\b").containsMatchIn(lower)
        }

    /**
     * Extracts the spoken YouTube query, URL, or video id from phrases such as
     * "play lo-fi beats on youtube", "play <url> on the virtual screen", or
     * "youtube lo-fi beats". Returns null when no source is present.
     * Shared with the local rule provider so typed and spoken phrasing behave identically.
     */
    fun extractYoutubeQuery(task: String): String? {
        val text = task.trim()
        urlIn(text)?.let { return it }
        val patterns = listOf(
            Regex("(?i)^play\\s+(.+?)\\s+(?:on\\s+)?(?:youtube|you tube)(?:\\s|$).*"),
            Regex("(?i)^play\\s+(.+?)\\s+on\\s+(?:the\\s+)?(?:virtual\\s+)?(?:screen|panel).*"),
            Regex("(?i)^open\\s+(?:youtube|you tube)\\s+(.+)$"),
            Regex("(?i)^(?:youtube|you tube)\\s+(.+)$"),
        )
        for (pattern in patterns) {
            val match = pattern.find(text) ?: continue
            val query = match.groupValues[1].trim().trim('.', '!', '?', '"', '\'')
            if (query.isNotBlank()) return query.take(MAX_QUERY_LENGTH)
        }
        // Last resort: a bare video-id token. Require digit/underscore/hyphen or mixed case so
        // ordinary 11-letter English words ("grandmaster", "championship" fragments) never match.
        val lower = text.lowercase()
        if (lower.contains("youtube") || Regex("\\bplay\\b").containsMatchIn(lower)) {
            val idCandidate = text.split(Regex("\\s+")).firstOrNull { token ->
                VIDEO_ID_REGEX.matches(token) &&
                    (token.any { it.isDigit() } || '_' in token || '-' in token ||
                        (token.any { it.isUpperCase() } && token.any { it.isLowerCase() }))
            }
            if (idCandidate != null) return idCandidate
        }
        return null
    }

    private fun urlIn(text: String): String? {
        URL_REGEX.find(text)?.let { return it.value.trim().trim('.', '!', '?', ',', '"', '\'') }
        return null
    }

    private val URL_REGEX = Regex("(?i)\\b(?:https?://)?(?:www\\.)?(?:youtube\\.com/(?:watch\\?v=[\\w-]+|shorts/[\\w-]+|embed/[\\w-]+)|youtu\\.be/[\\w-]+)")
    private val VIDEO_ID_REGEX = Regex("\\b[A-Za-z0-9_-]{11}\\b")
    private const val MAX_QUERY_LENGTH = 300
}
