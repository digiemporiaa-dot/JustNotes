package app.vaultchat.domain

import app.vaultchat.domain.lock.ChatLockSession
import app.vaultchat.domain.lock.PasscodeCheck
import app.vaultchat.domain.lock.PasscodeLock
import app.vaultchat.domain.lock.PasscodeStore
import app.vaultchat.domain.lock.StoredPasscode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** The chats lock (owner 2026-12-21, D-36): the passcode and when the chats lock again. */
class ChatLockTest {
    private class MemoryStore : PasscodeStore {
        var value: StoredPasscode? = null
        override fun load() = value
        override fun save(value: StoredPasscode?) {
            this.value = value
        }
    }

    private var now = 1_000_000L
    private val store = MemoryStore()
    private var hasherFails = false
    private var seed = 0
    private val lock = PasscodeLock(
        store,
        { salt, code ->
            if (hasherFails) throw IllegalStateException("key store busy")
            Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(ByteArray(32) { 7 }, "HmacSHA256"))
                update(salt)
                doFinal(code.toByteArray())
            }
        },
        { now },
        { n -> ByteArray(n) { (seed++ % 251).toByte() } },
    )

    @Test
    fun `only 4 to 6 digits make a passcode`() {
        for (ok in listOf("1234", "00000", "987654")) assertTrue(ok, PasscodeLock.valid(ok))
        for (bad in listOf("", "123", "1234567", "12a4", "12 34", "١٢٣٤")) assertFalse(bad, PasscodeLock.valid(bad))
    }

    @Test
    fun `the right passcode opens, a wrong one does not, and it is kept only as a hash`() {
        assertEquals(PasscodeCheck.NotSet, lock.check("u1", "1234"))
        lock.set("u1", "4821")
        assertEquals(4, lock.lengthFor("u1"))
        assertFalse(String(store.value!!.hash, Charsets.ISO_8859_1).contains("4821"))
        assertEquals(PasscodeCheck.Ok, lock.check("u1", "4821"))
        assertTrue(lock.check("u1", "4822") is PasscodeCheck.Wrong)
        assertTrue(lock.check("u1", "48210") is PasscodeCheck.Wrong)
        // Someone else signed in on this phone has none.
        assertEquals(PasscodeCheck.NotSet, lock.check("u2", "4821"))
        assertNull(lock.lengthFor("u2"))
        // The same passcode set twice is stored differently (a new salt).
        val first = store.value!!.hash
        lock.set("u1", "4821")
        assertFalse(first.contentEquals(store.value!!.hash))
    }

    @Test
    fun `five wrong tries in a row make the next ones wait, longer each time`() {
        lock.set("u1", "135790")
        for (i in 1..4) assertEquals(PasscodeCheck.Wrong(5 - i, 0L), lock.check("u1", "000000"))
        assertEquals(PasscodeCheck.Wrong(0, now + 30_000L), lock.check("u1", "000000"))
        // While waiting, even the right one is not checked.
        assertEquals(PasscodeCheck.Waiting(now + 30_000L), lock.check("u1", "135790"))
        now += 30_000L
        assertEquals(PasscodeCheck.Wrong(0, now + 60_000L), lock.check("u1", "111111"))
        now += 60_000L
        assertEquals(PasscodeCheck.Ok, lock.check("u1", "135790"))
        // Forgiven after the right one: five free tries again.
        assertEquals(PasscodeCheck.Wrong(4, 0L), lock.check("u1", "000000"))
        assertEquals(15 * 60_000L, PasscodeLock.waitAfter(40))
    }

    @Test
    fun `a busy key store is not a wrong try, and the fingerprint forgives wrong tries`() {
        lock.set("u1", "2468")
        hasherFails = true
        assertEquals(PasscodeCheck.Failed, lock.check("u1", "2468"))
        hasherFails = false
        repeat(5) { lock.check("u1", "0000") }
        assertTrue(lock.waitUntil("u1") > now)
        lock.forgive("u1")
        assertEquals(0L, lock.waitUntil("u1"))
        assertEquals(PasscodeCheck.Ok, lock.check("u1", "2468"))
        lock.clear()
        assertFalse(lock.isSet("u1"))
    }

    @Test
    fun `the chats lock again when the app leaves the screen, unless it opened a system screen of its own`() {
        val session = ChatLockSession()
        assertFalse(session.unlocked.value)
        session.unlock()
        session.onAppStopped(0L)
        assertFalse(session.unlocked.value)

        session.unlock()
        session.onAppStarted(0L)
        session.expectReturn()
        session.onAppStopped(10_000L)
        session.onAppStarted(40_000L)
        assertTrue(session.unlocked.value)
        // Only once: the next time it leaves, it locks.
        session.onAppStopped(50_000L)
        assertFalse(session.unlocked.value)

        // Away too long even on its own system screen: locked.
        session.unlock()
        session.expectReturn()
        session.onAppStopped(100_000L)
        session.onAppStarted(100_000L + ChatLockSession.RETURN_WINDOW_MS + 1)
        assertFalse(session.unlocked.value)
    }
}
