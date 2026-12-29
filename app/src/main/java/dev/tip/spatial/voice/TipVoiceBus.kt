package dev.tip.spatial.voice

/**
 * Process-local bridge from the wake-word service (which owns the recognizer, so it can
 * listen while TIP is in the background) to the foreground [dev.tip.spatial.MainActivity].
 * The activity registers itself while resumed; when nobody is listening, the service
 * launches the activity with the command as an intent extra instead.
 */
object TipVoiceBus {

    interface Listener {
        fun onCommand(command: String)
        fun onPartial(text: String)
        fun onError(message: String)
    }

    @Volatile
    var listener: Listener? = null

    /** Returns true when a foreground listener accepted the command. */
    fun dispatchCommand(command: String): Boolean {
        val current = listener ?: return false
        current.onCommand(command)
        return true
    }

    fun dispatchPartial(text: String) {
        listener?.onPartial(text)
    }

    fun dispatchError(message: String) {
        listener?.onError(message)
    }
}
