package dev.tip.spatial.voice

import android.content.Context

/** Local on-device preferences for voice activation. Never leaves the device. */
object TipVoiceSettings {

    private const val PREFS_NAME = "tip_voice_settings"
    private const val KEY_WAKE_ENABLED = "wake_word_enabled"
    private const val KEY_CONSENTED = "continuous_listening_consented"

    fun isWakeEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_WAKE_ENABLED, false)

    fun setWakeEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WAKE_ENABLED, enabled)
            .apply()
    }

    fun hasContinuousListeningConsent(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_CONSENTED, false)

    fun setContinuousListeningConsent(context: Context, consented: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CONSENTED, consented)
            .apply()
    }
}
