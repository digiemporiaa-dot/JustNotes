package app.vaultchat.platform.lock

import android.content.Context
import android.util.Base64
import app.vaultchat.domain.lock.PasscodeStore
import app.vaultchat.domain.lock.StoredPasscode

/**
 * The chats passcode's hash and wrong tries (D-36), in the app's private storage (all app data is left out of backups).
 * Only a keyed hash is kept ([KeystorePasscodeHasher]); the passcode itself is never stored.
 */
class PrefsPasscodeStore(context: Context) : PasscodeStore {
    private val prefs = context.applicationContext.getSharedPreferences("chat_lock", Context.MODE_PRIVATE)

    @Synchronized
    override fun load(): StoredPasscode? {
        val user = prefs.getString(USER, null) ?: return null
        return try {
            StoredPasscode(
                userId = user,
                salt = Base64.decode(prefs.getString(SALT, null) ?: return null, Base64.NO_WRAP),
                hash = Base64.decode(prefs.getString(HASH, null) ?: return null, Base64.NO_WRAP),
                length = prefs.getInt(LENGTH, 0),
                failures = prefs.getInt(FAILURES, 0),
                waitUntilMs = prefs.getLong(WAIT_UNTIL, 0L),
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    @Synchronized
    override fun save(value: StoredPasscode?) {
        val edit = prefs.edit().clear()
        if (value != null) {
            edit.putString(USER, value.userId)
                .putString(SALT, Base64.encodeToString(value.salt, Base64.NO_WRAP))
                .putString(HASH, Base64.encodeToString(value.hash, Base64.NO_WRAP))
                .putInt(LENGTH, value.length)
                .putInt(FAILURES, value.failures)
                .putLong(WAIT_UNTIL, value.waitUntilMs)
        }
        // Written at once: a wrong try must count even if the app is killed right after it.
        edit.commit()
    }

    private companion object {
        const val USER = "user"
        const val SALT = "salt"
        const val HASH = "hash"
        const val LENGTH = "length"
        const val FAILURES = "failures"
        const val WAIT_UNTIL = "wait_until"
    }
}
