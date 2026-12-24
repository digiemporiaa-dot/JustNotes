package app.vaultchat.platform.clock

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.ServiceCompat
import app.vaultchat.R
import app.vaultchat.VaultChatApplication
import app.vaultchat.domain.wellness.AlarmSound
import java.io.IOException

/**
 * The sound of a ringing clock alarm (D-38), on the phone's alarm volume. The morning's birds and bells start softly and
 * rise for [RISE_MS]; a while later the phone also vibrates. While the user is busy with the task it plays more softly.
 */
class ClockAlarmService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var startedAt = 0L
    private val clock get() = (application as VaultChatApplication).container.clock

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val ringing = clock.ringing.value
        val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        try {
            ServiceCompat.startForeground(this, ClockAlarms.NOTIFICATION, clock.notification(ringing), type)
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException
            Log.w(TAG, "alarm service refused", e)
            stopSelf()
            clock.refused()
            return START_NOT_STICKY
        }
        if (ringing == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (player == null) {
            startedAt = SystemClock.elapsedRealtime()
            val nature = Uri.parse("android.resource://$packageName/${R.raw.morning}")
            val own = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
            // A ringtone that cannot be read (deleted, on a card taken out) must not leave the alarm silent.
            player = (if (ringing.alarm.sound == AlarmSound.RINGTONE) own?.let(::play) else null) ?: play(nature)
            main.post(tick)
        }
        return START_NOT_STICKY
    }

    private fun play(what: Uri): MediaPlayer? {
        val p = MediaPlayer()
        return try {
            p.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            p.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK)
            p.setDataSource(this, what)
            p.isLooping = true
            p.setVolume(0.05f, 0.05f)
            p.prepare()
            p.start()
            p
        } catch (e: IOException) {
            Log.w(TAG, "alarm sound", e)
            p.release()
            null
        } catch (e: RuntimeException) {
            Log.w(TAG, "alarm sound", e)
            p.release()
            null
        }
    }

    /** Four times a second: the volume, the vibration, and the end when nobody answers. */
    private val tick = object : Runnable {
        override fun run() {
            val since = SystemClock.elapsedRealtime() - startedAt
            if (since > ClockAlarms.RING_MS) {
                clock.snooze()
                return
            }
            val rise = (since / RISE_MS.toFloat()).coerceIn(0f, 1f)
            val busy = SystemClock.elapsedRealtime() - busyAt < BUSY_MS
            val volume = when {
                clock.quietly -> 0.08f
                busy -> 0.25f
                else -> 0.08f + 0.92f * rise * rise
            }
            runCatching { player?.setVolume(volume, volume) }
            if (busy || clock.quietly) stopVibrating() else if (since > VIBRATE_AFTER_MS) vibrate()
            main.postDelayed(this, 250)
        }
    }

    private fun vibrate() {
        if (vibrator != null) return
        val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        } ?: return
        vibrator = v
        @Suppress("DEPRECATION")
        v.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0, 500, 700, 500, 1300), 0),
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build(),
        )
    }

    private fun stopVibrating() {
        vibrator?.cancel()
        vibrator = null
    }

    override fun onDestroy() {
        main.removeCallbacks(tick)
        stopVibrating()
        player?.let { p ->
            runCatching { p.stop() }
            p.release()
        }
        player = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ClockAlarmService"
        private const val RISE_MS = 40_000L
        private const val VIBRATE_AFTER_MS = 20_000L
        private const val BUSY_MS = 6_000L

        /** When the user last did something of the task (elapsed real time). */
        @Volatile private var busyAt = -BUSY_MS

        fun busy() {
            busyAt = SystemClock.elapsedRealtime()
        }
    }
}
