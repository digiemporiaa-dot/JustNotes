package app.vaultchat.domain

import app.vaultchat.domain.wellness.ClockAlarm
import app.vaultchat.domain.wellness.ClockTimes
import app.vaultchat.domain.wellness.ShakeCounter
import app.vaultchat.domain.wellness.WakeSum
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.random.Random

/** When clock alarms ring, and what counts as waking up (D-38). */
class ClockTest {
    /** A Tuesday. */
    private val day = LocalDate.of(2026, 12, 22)
    private fun at(h: Int, m: Int = 0, plus: Long = 0): LocalDateTime = day.plusDays(plus).atTime(h, m)

    @Test
    fun `an alarm rings on its weekdays, a single one at its next time`() {
        val once = ClockAlarm("a", 6 * 60 + 30)
        assertEquals(at(6, 30), once.next(at(5)))
        assertEquals(at(6, 30, 1), once.next(at(6, 30)))
        assertNull(once.copy(enabled = false).next(at(5)))
        val weekdays = once.copy(days = ClockAlarm.WEEKDAYS)
        assertEquals(at(6, 30, 1), weekdays.next(at(7)))
        assertEquals("Friday to Monday", at(6, 30, 6), weekdays.next(at(7, 0, 3)))
        assertEquals(at(6, 30, 4), once.copy(days = ClockAlarm.WEEKENDS).next(at(7)))
        // Only Tuesdays, and today's is over: a week later.
        assertEquals(at(6, 30, 7), once.copy(days = 2).next(at(6, 30)))
        assertEquals(at(23, 59), once.copy(minute = 1439, days = ClockAlarm.EVERY_DAY).next(at(23, 58)))
    }

    @Test
    fun `the soonest alarm rings, with all others of that minute`() {
        val a = ClockAlarm("a", 420, days = 127)
        val b = ClockAlarm("b", 420)
        val c = ClockAlarm("c", 480)
        val next = ClockTimes.next(listOf(c, a, b, a.copy(id = "d", enabled = false)), at(1))!!
        assertEquals(at(7), next.at)
        assertEquals(listOf("a", "b"), next.alarms.map { it.id })
        assertNull(ClockTimes.next(emptyList(), at(1)))
    }

    @Test
    fun `only real shakes count, once each`() {
        val s = ShakeCounter(target = 3)
        var t = 0L
        // Lying still, being picked up, walking.
        repeat(100) { assertFalse(s.feed(0.3f, 9.7f + (it % 5) * 0.6f, 0.5f, t)); t += 20 }
        fun shake() {
            repeat(6) { s.feed(18f, 12f, 3f, t); t += 20 }
            repeat(6) { s.feed(0f, 9.8f, 0f, t); t += 20 }
        }
        shake()
        assertEquals(1, s.count)
        // One long push is one shake.
        repeat(60) { s.feed(20f, 9f, 0f, t); t += 20 }
        assertEquals(2, s.count)
        repeat(6) { s.feed(0f, 9.8f, 0f, t); t += 20 }
        assertFalse(s.done)
        shake(); shake()
        assertTrue(s.done)
        assertEquals(3, s.count)
        assertEquals(1f, s.progress)
    }

    @Test
    fun `sums are right, positive and at most three digits`() {
        val random = Random(38)
        val signs = HashSet<Char>()
        repeat(500) {
            val s = WakeSum.make(random)
            val (a, sign, b) = s.text.split(" ")
            signs += sign[0]
            assertEquals(s.text, when (sign) { "+" -> a.toInt() + b.toInt(); "−" -> a.toInt() - b.toInt(); else -> a.toInt() * b.toInt() }, s.answer)
            assertTrue(s.answer in 1..999)
        }
        assertEquals(3, signs.size)
    }
}
