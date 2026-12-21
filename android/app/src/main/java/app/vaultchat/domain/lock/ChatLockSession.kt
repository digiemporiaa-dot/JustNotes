package app.vaultchat.domain.lock

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether the chats are open in this run of the app (owner 2026-12-21, D-36). Locked at start, whenever the notes are
 * shown again and whenever the app leaves the screen (another app, the home screen, the screen turning off), except
 * when the app itself opened a system screen it comes straight back from (the photo picker, a settings page).
 * Only kept in memory: a new start of the app is always locked.
 */
class ChatLockSession {
    private val _unlocked = MutableStateFlow(false)
    val unlocked: StateFlow<Boolean> = _unlocked.asStateFlow()

    private var expectingReturn = false
    private var awaySinceMs = -1L

    fun unlock() {
        _unlocked.value = true
    }

    fun lock() {
        _unlocked.value = false
    }

    /** The app is about to open a system screen (photo picker, settings) and come back: leaving does not lock. */
    fun expectReturn() {
        expectingReturn = true
    }

    fun onAppStopped(nowMs: Long) {
        if (expectingReturn) awaySinceMs = nowMs else lock()
    }

    /** Back on the screen; away longer than [RETURN_WINDOW_MS] even on a system screen of its own locks too. */
    fun onAppStarted(nowMs: Long) {
        if (expectingReturn && awaySinceMs >= 0 && nowMs - awaySinceMs > RETURN_WINDOW_MS) lock()
        expectingReturn = false
        awaySinceMs = -1L
    }

    companion object {
        const val RETURN_WINDOW_MS = 3 * 60_000L
    }
}
