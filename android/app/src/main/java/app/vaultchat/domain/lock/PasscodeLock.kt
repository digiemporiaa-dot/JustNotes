package app.vaultchat.domain.lock

import java.security.MessageDigest

/**
 * What this phone keeps about the chats passcode (owner 2026-12-21, D-36): never the passcode itself, only a salted,
 * keyed hash of it, whose user it belongs to, how long it is (so the keypad knows when it is complete) and the wrong
 * tries so far. It stays on the phone; the server never sees it.
 */
class StoredPasscode(
    val userId: String,
    val salt: ByteArray,
    val hash: ByteArray,
    val length: Int,
    val failures: Int = 0,
    val waitUntilMs: Long = 0,
) {
    fun copy(failures: Int = this.failures, waitUntilMs: Long = this.waitUntilMs) =
        StoredPasscode(userId, salt, hash, length, failures, waitUntilMs)
}

/** Keeps the one [StoredPasscode] of this phone (null when none). */
interface PasscodeStore {
    fun load(): StoredPasscode?
    fun save(value: StoredPasscode?)
}

/** Turns a passcode into its hash; may throw when the key it uses cannot be reached for the moment. */
fun interface PasscodeHasher {
    fun hash(salt: ByteArray, code: String): ByteArray
}

/** The answer to a passcode typed on the lock screen. */
sealed interface PasscodeCheck {
    data object Ok : PasscodeCheck

    /** Wrong; [triesLeft] more before a wait, or a wait until [waitUntilMs] (0 for none). */
    data class Wrong(val triesLeft: Int, val waitUntilMs: Long) : PasscodeCheck

    /** Too many wrong tries: nothing is checked until [untilMs]. */
    data class Waiting(val untilMs: Long) : PasscodeCheck

    /** No passcode is set for this user on this phone. */
    data object NotSet : PasscodeCheck

    /** It could not be checked just now (the phone's key store was busy); not counted as a wrong try. */
    data object Failed : PasscodeCheck
}

/**
 * The chats passcode (owner 2026-12-21, D-36): 4 to 6 digits chosen on this phone, asked (or the fingerprint or face)
 * every time the chats are opened. After [FREE_TRIES] wrong tries in a row each further try waits, 30 s at first and
 * twice as long each time, at most 15 minutes. Forgotten: sign out and in again with the account password, which
 * clears it, then choose a new one.
 */
class PasscodeLock(
    private val store: PasscodeStore,
    private val hasher: PasscodeHasher,
    private val clock: () -> Long,
    private val randomBytes: (Int) -> ByteArray,
) {
    private fun stored(userId: String): StoredPasscode? = store.load()?.takeIf { it.userId == userId }

    /** How many digits [userId]'s passcode has, or null if they have none on this phone. */
    fun lengthFor(userId: String): Int? = stored(userId)?.length

    fun isSet(userId: String): Boolean = stored(userId) != null

    /** Until when [userId] must wait before the next try (0 or a past time: no wait). */
    fun waitUntil(userId: String): Long = stored(userId)?.waitUntilMs ?: 0L

    /** Sets [userId]'s passcode, replacing any passcode on this phone (another user's too). */
    fun set(userId: String, code: String) {
        require(valid(code)) { "a passcode is 4 to 6 digits" }
        val salt = randomBytes(SALT_BYTES)
        store.save(StoredPasscode(userId, salt, hasher.hash(salt, code), code.length))
    }

    fun check(userId: String, code: String): PasscodeCheck {
        val s = stored(userId) ?: return PasscodeCheck.NotSet
        val now = clock()
        if (now < s.waitUntilMs) return PasscodeCheck.Waiting(s.waitUntilMs)
        val hash = try {
            hasher.hash(s.salt, code)
        } catch (_: Exception) {
            return PasscodeCheck.Failed
        }
        if (code.length == s.length && MessageDigest.isEqual(hash, s.hash)) {
            if (s.failures != 0 || s.waitUntilMs != 0L) store.save(s.copy(failures = 0, waitUntilMs = 0L))
            return PasscodeCheck.Ok
        }
        val failures = s.failures + 1
        val wait = waitAfter(failures)
        val until = if (wait > 0) now + wait else 0L
        store.save(s.copy(failures = failures, waitUntilMs = until))
        return PasscodeCheck.Wrong((FREE_TRIES - failures).coerceAtLeast(0), until)
    }

    /** The fingerprint or face opened the chats: the wrong tries so far are forgiven. */
    fun forgive(userId: String) {
        val s = stored(userId) ?: return
        if (s.failures != 0 || s.waitUntilMs != 0L) store.save(s.copy(failures = 0, waitUntilMs = 0L))
    }

    /** Forgets the passcode (signing out, or a forgotten passcode). */
    fun clear() = store.save(null)

    companion object {
        const val MIN_LENGTH = 4
        const val MAX_LENGTH = 6

        /** Wrong tries in a row allowed before a wait. */
        const val FREE_TRIES = 5
        const val FIRST_WAIT_MS = 30_000L
        const val MAX_WAIT_MS = 15 * 60_000L
        private const val SALT_BYTES = 16

        fun valid(code: String): Boolean = code.length in MIN_LENGTH..MAX_LENGTH && code.all { it in '0'..'9' }

        /** How long to wait after the [failures]th wrong try in a row. */
        fun waitAfter(failures: Int): Long {
            if (failures < FREE_TRIES) return 0L
            val doublings = (failures - FREE_TRIES).coerceAtMost(10)
            return (FIRST_WAIT_MS shl doublings).coerceAtMost(MAX_WAIT_MS)
        }
    }
}
