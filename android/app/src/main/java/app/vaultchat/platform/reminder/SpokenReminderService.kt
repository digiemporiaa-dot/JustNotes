package app.vaultchat.platform.reminder

import android.app.Notification
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.app.ServiceCompat
import app.vaultchat.R
import app.vaultchat.VaultChatApplication
import app.vaultchat.domain.wellness.SpokenName
import java.util.Locale

enum class SpokenKind { WATER, MEDICINE }

/** What is announced now, and the notification it is answered on. */
class SpokenReminder(val kind: SpokenKind, val notificationId: Int, val notification: Notification, val forMs: Long)

/**
 * Says "<username>, it's water time" or "medicine time" over and over, like an alarm, at the full alarm volume (owner
 * 2026-12-23) until it is answered or its time is over. The phone's own text-to-speech speaks; where that cannot, the alarm
 * tone rings instead, so a reminder is never silent. The medicine's name is never said aloud.
 */
class SpokenReminderService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val alarm = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
    private val reminders get() = (application as VaultChatApplication).container.reminders
    private var voice: TextToSpeech? = null
    private var voiceReady = false
    private var tone: MediaPlayer? = null
    private var focus: AudioFocusRequest? = null
    private var awake: PowerManager.WakeLock? = null
    private var phrase = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val what = reminders.speaking
        val shown = what ?: SpokenReminder(SpokenKind.WATER, Reminders.ID_NOTHING, reminders.nothing(), 0)
        try {
            ServiceCompat.startForeground(this, shown.notificationId, shown.notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException: without this the app closed instead of reminding.
            Log.w(TAG, "voice refused", e)
            stopSelf()
            reminders.voiceRefused()
            return START_NOT_STICKY
        }
        if (what == null) {
            // Answered before it began.
            stopSelf()
            return START_NOT_STICKY
        }
        running = this
        val name = (application as VaultChatApplication).container.authRepository.currentUser()?.username.orEmpty()
        phrase = getString(if (what.kind == SpokenKind.WATER) R.string.spoken_water else R.string.spoken_medicine, SpokenName.of(name))
        main.removeCallbacks(over)
        main.postDelayed(over, what.forMs)
        stayAwake(what.forMs)
        FullAlarmVolume.raise(this)
        if (focus == null) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(alarm).build()
            focus = request
            runCatching { getSystemService(AudioManager::class.java).requestAudioFocus(request) }
        }
        when {
            tone != null -> Unit
            voiceReady -> say()
            voice == null -> startVoice()
        }
        return START_NOT_STICKY
    }

    private fun stayAwake(ms: Long) {
        awake?.let { if (it.isHeld) it.release() }
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "vault:spoken-reminder").apply { acquire(ms + 10_000) }
    }

    // ---- The voice -------------------------------------------------------------------------------------------------

    private fun startVoice() {
        main.postDelayed(noVoice, VOICE_WAIT_MS)
        // The answer may come before the constructor returns, so it is looked at afterwards.
        voice = TextToSpeech(this) { status -> main.post { voiceStarted(status) } }
    }

    private fun voiceStarted(status: Int) {
        val v = voice ?: return
        if (status != TextToSpeech.SUCCESS || LANGUAGES.none { runCatching { v.setLanguage(it) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED) >= TextToSpeech.LANG_AVAILABLE }) {
            ringInstead()
            return
        }
        v.setAudioAttributes(alarm)
        v.setSpeechRate(0.9f)
        v.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = main.removeCallbacks(noVoice)
            override fun onDone(utteranceId: String?) {
                main.post { if (voice != null) main.postDelayed(sayAgain, PAUSE_MS) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                main.post(noVoice)
            }
        })
        voiceReady = true
        say()
    }

    private fun say() {
        main.removeCallbacks(sayAgain)
        main.removeCallbacks(noVoice)
        if (onThePhone()) {
            main.postDelayed(sayAgain, CALL_WAIT_MS)
            return
        }
        main.postDelayed(noVoice, VOICE_WAIT_MS)
        if (voice?.speak(phrase, TextToSpeech.QUEUE_FLUSH, null, "reminder") != TextToSpeech.SUCCESS) ringInstead()
    }

    /** A call, of this app or any other, rings or is talked in: not said over it. */
    private fun onThePhone(): Boolean = when (getSystemService(AudioManager::class.java).mode) {
        AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION -> true
        else -> false
    }

    private val sayAgain = Runnable { say() }
    private val noVoice = Runnable { ringInstead() }
    private val over = Runnable { reminders.spokenOut() }

    /** No voice on this phone, or it failed: the alarm tone. */
    private fun ringInstead() {
        endVoice()
        if (tone != null) return
        val uri = RingtoneManager.getActualDefaultRingtoneUri(this, RingtoneManager.TYPE_ALARM)
        tone = uri?.let { play { p -> p.setDataSource(this, it) } }
            ?: play { p -> resources.openRawResourceFd(R.raw.morning).use { p.setDataSource(it.fileDescriptor, it.startOffset, it.length) } }
    }

    private fun play(source: (MediaPlayer) -> Unit): MediaPlayer? {
        val p = MediaPlayer()
        return runCatching {
            p.setAudioAttributes(alarm)
            source(p)
            p.isLooping = true
            p.prepare()
            p.start()
            p
        }.onFailure {
            Log.w(TAG, "alarm tone", it)
            p.release()
        }.getOrNull()
    }

    private fun endVoice() {
        main.removeCallbacks(noVoice)
        main.removeCallbacks(sayAgain)
        voice?.let { v ->
            runCatching { v.stop() }
            runCatching { v.shutdown() }
        }
        voice = null
        voiceReady = false
    }

    override fun onDestroy() {
        if (running === this) running = null
        main.removeCallbacks(over)
        endVoice()
        tone?.let { p ->
            runCatching { p.stop() }
            p.release()
        }
        tone = null
        focus?.let { f -> runCatching { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(f) } }
        FullAlarmVolume.putBack(this)
        awake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "SpokenReminder"
        private const val PAUSE_MS = 2_000L
        private const val VOICE_WAIT_MS = 8_000L
        private const val CALL_WAIT_MS = 5_000L
        private val LANGUAGES = listOf(Locale("en", "IN"), Locale.US, Locale.ENGLISH)

        @Volatile private var running: SpokenReminderService? = null

        /** Ends it unless something else is to be said; one that has not begun yet ends itself. */
        fun stop() {
            val service = running ?: return
            service.main.post { if (service.reminders.speaking == null) service.stopSelf() }
        }
    }
}

/**
 * The alarm volume turned up full while a reminder is said, and put back afterwards. The volume before is kept on the phone,
 * so it also comes back when the app was stopped in between.
 */
internal object FullAlarmVolume {
    private const val BEFORE = "before"
    private fun prefs(context: Context) = context.getSharedPreferences("alarm_volume", Context.MODE_PRIVATE)

    fun raise(context: Context) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val prefs = prefs(context)
        // Do Not Disturb may refuse: then it is said as loud as the phone allows.
        runCatching {
            if (!prefs.contains(BEFORE)) prefs.edit().putInt(BEFORE, audio.getStreamVolume(AudioManager.STREAM_ALARM)).commit()
            audio.setStreamVolume(AudioManager.STREAM_ALARM, audio.getStreamMaxVolume(AudioManager.STREAM_ALARM), 0)
        }
    }

    fun putBack(context: Context) {
        val prefs = prefs(context)
        val before = prefs.getInt(BEFORE, -1)
        if (before < 0) return
        runCatching { context.getSystemService(AudioManager::class.java)?.setStreamVolume(AudioManager.STREAM_ALARM, before, 0) }
        prefs.edit().remove(BEFORE).apply()
    }
}
