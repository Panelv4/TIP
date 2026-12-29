package dev.tip.core

import dev.tip.core.voice.VoiceCommand
import dev.tip.core.voice.VoiceCommandRouter
import dev.tip.core.voice.WakePhraseParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCommandTest {

    @Test
    fun wakeParserStripsWakePhraseAndTrailingVerb() {
        val parsed = WakePhraseParser.parse("Hey TIP, open a virtual calculator")
        assertTrue(parsed.wakeDetected)
        assertEquals("open a virtual calculator", parsed.command)

        val parsedDo = WakePhraseParser.parse("tip do place a cube")
        assertEquals("place a cube", parsedDo.command)

        val parsedPlease = WakePhraseParser.parse("Okay TIP please move it left")
        assertEquals("move it left", parsedPlease.command)
    }

    @Test
    fun wakeParserReportsBareWakeWordAsWakeOnly() {
        assertTrue(WakePhraseParser.isWakeOnly("TIP"))
        assertTrue(WakePhraseParser.isWakeOnly("hey tip"))
        assertNull(WakePhraseParser.parse("TIP").command)
    }

    @Test
    fun wakeParserIgnoresOrdinarySpeechAndNearMisses() {
        assertFalse(WakePhraseParser.parse("place a cube").wakeDetected)
        assertFalse(WakePhraseParser.parse("hey kibble, open the settings").wakeDetected)
        assertFalse(WakePhraseParser.parse("top of the world").wakeDetected)
    }

    @Test
    fun wakeParserAcceptsLetterSpacedAndPhoneticNeighbours() {
        assertEquals("play jazz on youtube", WakePhraseParser.parse("t i p play jazz on youtube").command)
        assertEquals("move it up", WakePhraseParser.parse("hey tib, move it up").command)
    }

    @Test
    fun routerRequiresWakeWhenAsked() {
        assertEquals(VoiceCommand.NotForTip, VoiceCommandRouter.route("place a cube", wakeRequired = true))
        assertEquals(VoiceCommand.WakeOnly, VoiceCommandRouter.route("Hey TIP", wakeRequired = true))
    }

    @Test
    fun routerRoutesCalculatorToVirtualPanel() {
        assertEquals(
            VoiceCommand.OpenVirtualCalculator,
            VoiceCommandRouter.route("Hey TIP, open a virtual calculator", wakeRequired = true),
        )
        assertEquals(
            VoiceCommand.OpenVirtualCalculator,
            VoiceCommandRouter.route("open calculator", wakeRequired = false),
        )
    }

    @Test
    fun routerRoutesYouTubePhrasesWithExtractedQuery() {
        assertEquals(
            VoiceCommand.PlayOnVirtualScreen("lo-fi beats"),
            VoiceCommandRouter.route("play lo-fi beats on YouTube", wakeRequired = false),
        )
        assertEquals(
            VoiceCommand.PlayOnVirtualScreen("lo-fi beats"),
            VoiceCommandRouter.route("TIP, play lo-fi beats on the virtual screen", wakeRequired = true),
        )
        assertEquals(
            VoiceCommand.PlayOnVirtualScreen(null),
            VoiceCommandRouter.route("open youtube", wakeRequired = false),
        )
    }

    @Test
    fun routerPassesThroughUrlsAndVideoIds() {
        val url = "https://youtu.be/dQw4w9WgXcQ"
        assertEquals(
            VoiceCommand.PlayOnVirtualScreen(url),
            VoiceCommandRouter.route("play $url on the virtual screen", wakeRequired = false),
        )
        assertEquals(
            "grandmaster chess",
            VoiceCommandRouter.extractYoutubeQuery("play grandmaster chess on youtube"),
        )
    }

    @Test
    fun routerKeepsSpatialAndAmbiguousScreenTasksIntact() {
        assertEquals(
            VoiceCommand.SpatialTask("move the cube left"),
            VoiceCommandRouter.route("move the cube left", wakeRequired = false),
        )
        assertTrue(
            VoiceCommandRouter.route("turn on the virtual screen", wakeRequired = false) is VoiceCommand.VirtualScreenQuestion,
        )
    }
}
