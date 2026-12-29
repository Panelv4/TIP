package dev.tip.spatial.voice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import dev.tip.spatial.MainActivity

/**
 * Foreground microphone service that owns the [TipVoiceEngine] wake loop, so "Hey TIP"
 * works while TIP is in the background. Started and stopped only from TIP's own UI
 * (opt-in wake toggle / mic orb), never automatically at boot. The notification offers
 * Stop and a tap target back into TIP; recognized commands are delivered to the
 * foreground activity via [TipVoiceBus], or by launching TIP with the command extra.
 */
class TipWakeWordService : Service() {

    private var engine: TipVoiceEngine? = null
    private var lastNotificationText: String? = null
    private var lastNotificationAtMs = 0L
    private var wakeRequested = false

    private val voiceListener = object : TipVoiceEngine.Listener {
        override fun onVoiceCommand(command: String) {
            val delivered = TipVoiceBus.dispatchCommand(command)
            updateNotification(if (delivered) "Heard: ${command.take(70)}" else "Heard — opening TIP: ${command.take(50)}")
            if (!delivered) launchMainWithCommand(command)
        }

        override fun onPartialTranscript(text: String) {
            TipVoiceBus.dispatchPartial(text)
            val now = System.currentTimeMillis()
            if (now - lastNotificationAtMs >= 1_000L) {
                lastNotificationAtMs = now
                updateNotification(text.take(80))
            }
        }

        override fun onStateChanged(state: TipVoiceEngine.State) {
            updateNotification(
                when (state) {
                    TipVoiceEngine.State.WAKE_LISTENING -> "Listening for \"Hey TIP\"…"
                    TipVoiceEngine.State.COMMAND_LISTENING -> "Listening… speak now"
                    TipVoiceEngine.State.IDLE -> "Voice idle"
                },
            )
            // A one-shot talk session that has ended must not leave the service running.
            if (state == TipVoiceEngine.State.IDLE && !wakeRequested) stopSelf()
        }

        override fun onError(message: String) {
            updateNotification("Voice unavailable: $message")
            TipVoiceBus.dispatchError(message)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
        engine = TipVoiceEngine(applicationContext, voiceListener)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        enterForeground("Listening for \"Hey TIP\"…")
        when (intent?.action) {
            ACTION_STOP -> {
                wakeRequested = false
                engine?.stopAll()
                stopSelf()
            }
            ACTION_TALK -> {
                wakeRequested = TipVoiceSettings.isWakeEnabled(applicationContext)
                engine?.listenOnceForCommand()
            }
            else -> {
                wakeRequested = true
                engine?.startWakeMode()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        engine?.destroy()
        engine = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun launchMainWithCommand(command: String) {
        val launch = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(MainActivity.EXTRA_VOICE_COMMAND, command)
        }
        runCatching { startActivity(launch) }
    }

    private fun enterForeground(text: String) {
        val notification = buildNotification(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        lastNotificationText = text
        lastNotificationAtMs = System.currentTimeMillis()
    }

    private fun updateNotification(text: String) {
        if (text == lastNotificationText) return
        lastNotificationText = text
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, TipWakeWordService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("TIP voice")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent).build())
            .build()
    }

    private fun createChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "TIP voice listening", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shows while TIP is listening for the wake phrase. Tap Stop to end listening."
            },
        )
    }

    companion object {
        const val ACTION_START_WAKE = "dev.tip.spatial.action.START_WAKE"
        const val ACTION_TALK = "dev.tip.spatial.action.TALK"
        const val ACTION_STOP = "dev.tip.spatial.action.STOP"

        private const val CHANNEL_ID = "tip_voice"
        private const val NOTIFICATION_ID = 4815

        /** Starts the always-on wake loop. Caller must already hold RECORD_AUDIO. */
        fun startWake(context: Context) {
            val intent = Intent(context, TipWakeWordService::class.java).setAction(ACTION_START_WAKE)
            runCatching { context.startForegroundService(intent) }
        }

        /** Starts a one-shot command session (mic orb tap) without enabling wake mode. */
        fun talk(context: Context) {
            val intent = Intent(context, TipWakeWordService::class.java).setAction(ACTION_TALK)
            runCatching { context.startForegroundService(intent) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, TipWakeWordService::class.java)) }
        }
    }
}
