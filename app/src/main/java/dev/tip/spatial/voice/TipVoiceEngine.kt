package dev.tip.spatial.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dev.tip.core.voice.WakePhraseParser

/**
 * In-TIP speech recognition loop, modelled on CRADEL's orb voice engine pattern:
 * the system [SpeechRecognizer] runs in-process (no recognizer activity ever covers TIP),
 * partial transcripts are streamed to the UI, and in wake mode sessions restart in a
 * loop — wake sessions ignore everything until the TIP wake phrase is heard, then either
 * dispatch the remainder of the same utterance or arm one command session.
 *
 * Audio processing itself is the device recognizer's business (commonly cloud-backed);
 * TIP records and stores no audio. All listener callbacks are delivered on the main thread.
 */
class TipVoiceEngine(context: Context, private val listener: Listener) {

    interface Listener {
        fun onVoiceCommand(command: String)
        fun onPartialTranscript(text: String)
        fun onStateChanged(state: State)
        fun onError(message: String)
    }

    enum class State { IDLE, WAKE_LISTENING, COMMAND_LISTENING }

    private enum class Purpose { WAKE, COMMAND }

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null

    @Volatile private var destroyed = false
    @Volatile private var wakeMode = false
    private var commandViaTapOnce = false
    private var purpose = Purpose.WAKE
    private var state = State.IDLE
    private var lastPartial = ""
    private var restartAttempts = 0
    private var sessionActive = false

    private val restartRunnable = Runnable {
        if (!destroyed) startSession(purpose)
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onPartialResults(partialResults: Bundle?) {
            val text = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            if (text.isNotEmpty()) {
                lastPartial = text
                mainHandler.post { if (!destroyed) listener.onPartialTranscript(text) }
            }
        }

        override fun onResults(results: Bundle?) {
            val text = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
                ?.ifEmpty { lastPartial }
                .orEmpty()
            mainHandler.post { if (!destroyed) handleFinal(text) }
        }

        override fun onError(error: Int) {
            mainHandler.post { if (!destroyed) handleError(error) }
        }
    }

    /** Starts (or keeps) the always-on wake loop. Sessions restart automatically. */
    fun startWakeMode() {
        if (destroyed) return
        wakeMode = true
        commandViaTapOnce = false
        startSession(Purpose.WAKE)
    }

    /** One command session (mic orb tap). The wake phrase is optional in this session. */
    fun listenOnceForCommand() {
        if (destroyed) return
        commandViaTapOnce = true
        startSession(Purpose.COMMAND)
    }

    fun stopAll() {
        wakeMode = false
        commandViaTapOnce = false
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.post {
            runCatching { recognizer?.cancel() }
            setState(State.IDLE)
        }
    }

    fun destroy() {
        destroyed = true
        wakeMode = false
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.post {
            runCatching { recognizer?.destroy() }
            recognizer = null
            setState(State.IDLE)
        }
    }

    private fun startSession(newPurpose: Purpose) {
        if (destroyed) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { startSession(newPurpose) }
            return
        }
        purpose = newPurpose
        lastPartial = ""
        if (!SpeechRecognizer.isRecognitionAvailable(appContext)) {
            listener.onError("No speech recognizer is available on this device.")
            stopAll()
            return
        }
        val engine = recognizer ?: runCatching {
            SpeechRecognizer.createSpeechRecognizer(appContext).also { it.setRecognitionListener(recognitionListener) }
        }.getOrNull()
        if (engine == null) {
            listener.onError("Speech recognizer could not be created on this device.")
            stopAll()
            return
        }
        recognizer = engine
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 800)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700)
        }
        try {
            if (sessionActive) runCatching { engine.cancel() }
            engine.startListening(intent)
            sessionActive = true
            restartAttempts = 0
            setState(if (newPurpose == Purpose.WAKE) State.WAKE_LISTENING else State.COMMAND_LISTENING)
        } catch (_: Exception) {
            handleError(SpeechRecognizer.ERROR_CLIENT)
        }
    }

    private fun handleFinal(rawText: String) {
        if (destroyed) return
        sessionActive = false
        if (purpose == Purpose.WAKE && !wakeMode) return
        restartAttempts = 0
        val text = rawText.trim()
        when (purpose) {
            Purpose.WAKE -> {
                val parsed = WakePhraseParser.parse(text)
                if (!parsed.wakeDetected) {
                    scheduleRestart(Purpose.WAKE, 350L)
                    return
                }
                val command = parsed.command
                if (command == null) {
                    listener.onPartialTranscript("Hey TIP — speak now")
                    commandViaTapOnce = false
                    startSession(Purpose.COMMAND)
                    return
                }
                dispatchCommand(command)
            }
            Purpose.COMMAND -> {
                val command = WakePhraseParser.parse(text).command ?: text
                if (command.isBlank()) {
                    endCommandSession()
                    return
                }
                dispatchCommand(command)
            }
        }
    }

    private fun handleError(error: Int) {
        if (destroyed) return
        sessionActive = false
        if (purpose == Purpose.WAKE && !wakeMode) {
            setState(State.IDLE)
            return
        }
        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
            stopAll()
            listener.onError("Microphone permission is missing. Grant it to use voice input.")
            return
        }
        // A timed-out / unmatched command session may still hold real partial speech.
        if (purpose == Purpose.COMMAND && lastPartial.isNotBlank() &&
            (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        ) {
            val partial = lastPartial
            lastPartial = ""
            handleFinal(if (commandViaTapOnce) partial else WakePhraseParser.parse(partial).command ?: partial)
            return
        }
        val wasTapOnce = commandViaTapOnce
        commandViaTapOnce = false
        when {
            purpose == Purpose.WAKE && wakeMode -> scheduleRestart(Purpose.WAKE, backoffMs())
            purpose == Purpose.COMMAND && wakeMode -> scheduleRestart(Purpose.WAKE, 500L)
            else -> {
                setState(State.IDLE)
                if (!wasTapOnce || !wakeMode) {
                    listener.onError(errorMessage(error))
                }
            }
        }
    }

    private fun dispatchCommand(command: String) {
        listener.onVoiceCommand(command)
        endCommandSession()
    }

    private fun endCommandSession() {
        commandViaTapOnce = false
        if (wakeMode) {
            scheduleRestart(Purpose.WAKE, 600L)
        } else {
            setState(State.IDLE)
        }
    }

    private fun scheduleRestart(newPurpose: Purpose, delayMs: Long) {
        if (destroyed) return
        purpose = newPurpose
        mainHandler.removeCallbacks(restartRunnable)
        mainHandler.postDelayed(restartRunnable, delayMs)
        setState(if (newPurpose == Purpose.WAKE) State.WAKE_LISTENING else State.COMMAND_LISTENING)
    }

    private fun backoffMs(): Long {
        restartAttempts = minOf(restartAttempts + 1, 4)
        return 400L * (1L shl (restartAttempts - 1))
    }

    private fun setState(newState: State) {
        if (state == newState) return
        state = newState
        listener.onStateChanged(newState)
    }

    private fun errorMessage(error: Int): String = when (error) {
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_NETWORK -> "Speech recognizer network error."
        SpeechRecognizer.ERROR_AUDIO -> "Speech recognizer audio error."
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recognizer is busy. Try again."
        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No speech heard."
        else -> "Speech recognition failed (error $error)."
    }
}
