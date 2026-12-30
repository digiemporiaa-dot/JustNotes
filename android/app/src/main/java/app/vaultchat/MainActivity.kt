package app.vaultchat

import android.app.KeyguardManager
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import app.vaultchat.ui.call.CallWindow
import app.vaultchat.ui.call.CallWindowHost
import app.vaultchat.ui.navigation.VaultChatNavHost
import app.vaultchat.platform.push.Push
import app.vaultchat.platform.reminder.Reminders
import app.vaultchat.ui.theme.VaultChatTheme
import kotlinx.coroutines.launch

/** A FragmentActivity (a ComponentActivity) because the chats lock's BiometricPrompt needs one (D-36). */
class MainActivity : FragmentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The app is always light (owner 2026-11-22), so the status and navigation bars always use dark icons.
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        val container = (application as VaultChatApplication).container
        handleIncomingCallIntent(intent)
        // Not again when the screen is only re-created (turned, or brought back by Android).
        if (savedInstanceState == null) handleReminderIntent(intent)
        // A call ringing while the screen is off (app open) turns the screen on and shows over the lock
        // screen, so the 10 s auto-answer happens in view, not hidden (owner request 2026-11-03).
        lifecycleScope.launch {
            // Best effort: if a phone refuses, the call still opens rather than the app closing.
            container.wakeForCall.collect { wake -> runCatching { showOverLockScreen(wake) } }
        }
        callWindow.start()
        setContent {
            VaultChatTheme {
                CallWindowHost(callWindow, container) { VaultChatNavHost(container = container) }
            }
        }
    }

    /** The running video call in a small window over other apps (owner 2026-12-28). */
    val callWindow by lazy { CallWindow(this, (application as VaultChatApplication).container) }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        callWindow.onUserLeaveHint()
    }

    override fun onPause() {
        callWindow.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        callWindow.onResume()
    }

    @Deprecated("Called by Android and by startActivity")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        callWindow.onOwnActivityStarted()
        @Suppress("DEPRECATION")
        super.startActivityForResult(intent, requestCode, options)
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        callWindow.onChanged(isInPictureInPictureMode)
    }

    /** Held while a call rings with the screen off, so the screen comes on (released when the call screen goes). */
    private var wakeLock: PowerManager.WakeLock? = null

    private fun showOverLockScreen(on: Boolean) {
        // With the screen off the activity is stopped: setTurnScreenOn only acts when it resumes, and nothing
        // composes (no ringing, no auto-answer). A wake-up wake lock turns the screen on; Vault was the app in
        // front, so it comes back over the lock screen (setShowWhenLocked) and the 10 s auto-answer runs.
        // No notification is used (D-24). Best effort: a phone may ignore it.
        if (on) {
            if (wakeLock == null) {
                runCatching {
                    @Suppress("DEPRECATION")
                    wakeLock = getSystemService(PowerManager::class.java)
                        ?.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP, "vault:incoming-call")
                        ?.apply { acquire(60_000L) }
                }
            }
        } else {
            wakeLock?.let { lock -> runCatching { if (lock.isHeld) lock.release() } }
            wakeLock = null
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(on)
            setTurnScreenOn(on)
            if (on) getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            val flags = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            if (on) window.addFlags(flags) else window.clearFlags(flags)
        }
    }

    override fun onStart() {
        super.onStart()
        Push.appInFront = !isInPictureInPictureMode
        // A ringing clock alarm (D-38) comes first: without notifications this is the only way to its screen.
        (application as VaultChatApplication).container.clock.let { if (it.ringing.value != null) runCatching { startActivity(it.screen()) } }
    }

    override fun onStop() {
        Push.appInFront = false
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingCallIntent(intent)
        handleReminderIntent(intent)
    }

    /** A reminder's notification was tapped (D-37): the navigation host opens its screen. */
    private fun handleReminderIntent(intent: Intent?) {
        val screen = intent?.getStringExtra(Reminders.EXTRA_SCREEN) ?: return
        intent.removeExtra(Reminders.EXTRA_SCREEN)
        (application as VaultChatApplication).container.pendingReminder.value = screen
    }

    /** An incoming-call notification was tapped (or its full-screen intent fired). */
    private fun handleIncomingCallIntent(intent: Intent?) {
        val callId = intent?.getStringExtra(Push.EXTRA_INCOMING_CALL_ID) ?: return
        intent.removeExtra(Push.EXTRA_INCOMING_CALL_ID)
        val container = (application as VaultChatApplication).container
        container.pendingIncomingCallId.value = callId
        // Opened by the call notification, possibly on a locked, dark phone: come up over the lock screen
        // right away, so the call screen can open and ring. Only for a signed-in phone.
        if (container.authRepository.currentUser() != null) container.wakeForCall.value = true
    }
}
