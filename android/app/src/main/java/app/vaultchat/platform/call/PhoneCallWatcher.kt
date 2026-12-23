package app.vaultchat.platform.call

import android.content.Context
import android.media.AudioManager
import android.os.Build
import androidx.annotation.RequiresApi

/**
 * Tells when an ordinary phone call (SIM) is answered or over while a call in this app runs. Read from Android's audio mode,
 * so no phone permission is needed. Android 12 and later; before that nothing is told.
 */
class PhoneCallWatcher(context: Context, private val onChange: (inPhoneCall: Boolean) -> Unit) {
    private val app = context.applicationContext
    private var stopWatching: (() -> Unit)? = null

    fun start() {
        if (stopWatching == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) watch()
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun watch() {
        val audio = app.getSystemService(AudioManager::class.java) ?: return
        val listener = AudioManager.OnModeChangedListener { mode -> onChange(mode == AudioManager.MODE_IN_CALL) }
        audio.addOnModeChangedListener(app.mainExecutor, listener)
        stopWatching = { audio.removeOnModeChangedListener(listener) }
    }

    fun stop() {
        stopWatching?.invoke()
        stopWatching = null
    }
}
