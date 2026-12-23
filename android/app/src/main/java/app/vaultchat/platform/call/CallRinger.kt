package app.vaultchat.platform.call

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import java.io.IOException

/**
 * The phone's own ringtone and vibration for an incoming call (owner 2026-12-23), at the ring volume and only as far as the
 * phone's sound mode allows: on "vibrate" it only vibrates, on "silent" it does neither, and Do not disturb silences it.
 */
class CallRinger(context: Context) {
    private val app = context.applicationContext
    private val audio: AudioManager? = app.getSystemService(AudioManager::class.java)
    private var player: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var focus: AudioFocusRequest? = null

    fun start() {
        if (player != null || vibrator != null) return
        val mode = audio?.ringerMode ?: AudioManager.RINGER_MODE_NORMAL
        if (mode != AudioManager.RINGER_MODE_SILENT) vibrate()
        if (mode == AudioManager.RINGER_MODE_NORMAL) play()
    }

    fun stop() {
        vibrator?.cancel()
        vibrator = null
        player?.let { p ->
            runCatching { p.stop() }
            p.release()
        }
        player = null
        focus?.let { audio?.abandonAudioFocusRequest(it) }
        focus = null
    }

    private fun play() {
        // The person's ringtone; one that cannot be read (deleted) must not leave the call silent.
        val own = RingtoneManager.getActualDefaultRingtoneUri(app, RingtoneManager.TYPE_RINGTONE)
        val any = RingtoneManager.getValidRingtoneUri(app)
        for (uri in listOfNotNull(own, any).distinct()) {
            val p = MediaPlayer()
            try {
                p.setAudioAttributes(ATTRIBUTES)
                p.setDataSource(app, uri)
                p.isLooping = true
                p.prepare()
                // Music stops while it rings and goes on afterwards.
                focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(ATTRIBUTES).build()
                    .also { audio?.requestAudioFocus(it) }
                p.start()
                player = p
                return
            } catch (e: IOException) {
                Log.w(TAG, "ringtone", e)
                p.release()
            } catch (e: RuntimeException) {
                Log.w(TAG, "ringtone", e)
                p.release()
            }
        }
    }

    private fun vibrate() {
        val v = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            app.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            app.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        } ?: return
        vibrator = v
        @Suppress("DEPRECATION")
        v.vibrate(VibrationEffect.createWaveform(PATTERN, 0), ATTRIBUTES)
    }

    companion object {
        private const val TAG = "CallRinger"

        /** Rings like a phone: a second on, a second off. */
        val PATTERN = longArrayOf(0, 1_000, 1_000)
        val ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
    }
}
