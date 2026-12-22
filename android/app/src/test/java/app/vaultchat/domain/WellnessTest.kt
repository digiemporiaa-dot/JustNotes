package app.vaultchat.domain

import app.vaultchat.domain.wellness.Dose
import app.vaultchat.domain.wellness.DoseStatus
import app.vaultchat.domain.wellness.DoseTime
import app.vaultchat.domain.wellness.Drink
import app.vaultchat.domain.wellness.Medicine
import app.vaultchat.domain.wellness.OwnWellness
import app.vaultchat.domain.wellness.ReminderTimes
import app.vaultchat.domain.wellness.WaterPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** When the water and medicine reminders ring (D-37). */
class WellnessTest {
    private val day = LocalDate.of(2026, 12, 22)
    private fun at(h: Int, m: Int = 0, d: LocalDate = day): LocalDateTime = d.atTime(h, m)
    private val plan = WaterPlan(enabled = true, goal = 2, startMinute = 8 * 60, endMinute = 13 * 60, intervalMinutes = 120)

    @Test
    fun `water reminds at the set times, then tomorrow`() {
        assertEquals(listOf(480, 600, 720), plan.reminders())
        val w = OwnWellness(plan = plan)
        assertEquals(at(8), ReminderTimes.nextWater(w, at(6)))
        assertEquals(at(10), ReminderTimes.nextWater(w, at(8)))
        assertEquals(at(8, 0, day.plusDays(1)), ReminderTimes.nextWater(w, at(12)))
        assertNull(ReminderTimes.nextWater(w.copy(plan = plan.copy(enabled = false)), at(6)))
    }

    @Test
    fun `water is quiet once the day's goal is reached`() {
        val w = OwnWellness(plan = plan, drinks = listOf(Drink("a", day.toString()), Drink("b", day.toString())))
        assertEquals(at(8, 0, day.plusDays(1)), ReminderTimes.nextWater(w, at(9)))
        assertEquals(at(10), ReminderTimes.nextWater(w.copy(drinks = w.drinks.drop(1)), at(9)))
    }

    @Test
    fun `medicines of one time ring together, and only what is not answered yet`() {
        val a = Medicine("a", "A", times = listOf(9 * 60, 21 * 60))
        val b = Medicine("b", "B", times = listOf(9 * 60))
        var w = OwnWellness(medicines = listOf(a, b))
        assertEquals(DoseTime(day, 540), ReminderTimes.nextDose(w, at(7)))
        assertEquals(listOf(a, b), w.due(day, 540))
        w = w.copy(doses = listOf(Dose("a", day.toString(), 540, DoseStatus.TAKEN)))
        assertEquals(listOf(b), w.due(day, 540))
        // Taken early: it does not ring for them.
        w = w.copy(doses = w.doses + Dose("b", day.toString(), 540, DoseStatus.SKIPPED))
        assertEquals(DoseTime(day, 1260), ReminderTimes.nextDose(w, at(7)))
        assertEquals(DoseTime(day.plusDays(1), 540), ReminderTimes.nextDose(w, at(21)))
        assertNull(ReminderTimes.nextDose(OwnWellness(), at(7)))
        assertEquals(listOf(540, 540, 1260), w.slots(day).map { it.minute })
    }

    @Test
    fun `a dose missed while the phone was off is found for an hour, over midnight too`() {
        val w = OwnWellness(medicines = listOf(Medicine("a", "A", times = listOf(23 * 60 + 40))))
        val late = DoseTime(day, 23 * 60 + 40)
        assertEquals(late, ReminderTimes.missedDose(w, at(0, 20, day.plusDays(1))))
        assertNull(ReminderTimes.missedDose(w, at(0, 41, day.plusDays(1))))
        assertNull(ReminderTimes.missedDose(w.copy(doses = listOf(Dose("a", day.toString(), late.minute, DoseStatus.TAKEN))), at(23, 50)))
    }
}
