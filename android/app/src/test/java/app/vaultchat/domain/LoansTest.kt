package app.vaultchat.domain

import app.vaultchat.domain.finance.EmiPlan
import app.vaultchat.domain.finance.EmiTimes
import app.vaultchat.domain.finance.Expected
import app.vaultchat.domain.finance.Rate
import app.vaultchat.domain.finance.inMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth

class LoansTest {
    private fun plan(due: String, left: Int = 12, dueDay: Int = due.takeLast(2).toInt(), next: Long = 5_000_00) = EmiPlan("a", "Bike", 5_000_00, next, due, dueDay, left)
    private fun next(plans: List<EmiPlan>, now: String) = EmiTimes.next(plans, LocalDateTime.parse(now))?.toString()

    @Test
    fun `reminds at nine the day before and on the day`() {
        val p = listOf(plan("2026-12-28"))
        assertEquals("2026-12-27T09:00", next(p, "2026-12-23T18:00"))
        assertEquals("2026-12-27T09:00", next(p, "2026-12-27T08:59"))
        assertEquals("2026-12-28T09:00", next(p, "2026-12-27T09:00"))
        // Not marked as paid: next month's still come.
        assertEquals("2027-01-27T09:00", next(p, "2026-12-28T09:00"))
        assertEquals("2027-01-27T09:00", next(p, "2027-01-05T09:00"))
        assertNull(EmiTimes.next(emptyList(), LocalDateTime.parse("2026-12-28T09:00")))
    }

    @Test
    fun `stops after the last EMI`() {
        assertNull(next(listOf(plan("2026-12-28", left = 1)), "2026-12-28T10:00"))
        assertEquals("2027-01-28T09:00", next(listOf(plan("2026-12-28", left = 2)), "2027-01-27T10:00"))
        assertNull(next(listOf(plan("2026-12-28", left = 2)), "2027-01-28T10:00"))
        assertNull(next(listOf(plan("2026-12-28", left = 0)), "2026-12-01T10:00"))
    }

    @Test
    fun `the 31st is the last day of a short month, and the first is reminded of in the month before`() {
        val p = listOf(plan("2027-01-31", dueDay = 31))
        assertEquals("2027-02-27T09:00", next(p, "2027-02-01T10:00"))
        assertEquals("2027-02-28T09:00", next(p, "2027-02-27T10:00"))
        assertEquals("2027-03-30T09:00", next(p, "2027-02-28T10:00"))
        assertEquals("2027-01-31T09:00", next(listOf(plan("2026-12-01")), "2027-01-05T10:00"))
    }

    @Test
    fun `says every EMI of today and tomorrow, the next one with its own amount`() {
        val day = LocalDate.of(2026, 12, 28)
        val home = plan("2026-12-29").copy(id = "b", name = "Home", nextAmount = 1_200_00)
        val due = EmiTimes.due(listOf(plan("2026-11-28"), home, plan("2026-12-30").copy(id = "c")), day)
        assertEquals(listOf("Bike" to 5_000_00L), due.today.map { it.first.name to it.second })
        assertEquals(listOf("Home" to 1_200_00L), due.tomorrow.map { it.first.name to it.second })
        assertTrue(EmiTimes.due(listOf(home), day.plusDays(3)).isEmpty)
        // A loan that begins later says nothing in the months before.
        assertTrue(EmiTimes.due(listOf(plan("2027-02-28")), day).isEmpty)
        assertEquals("2027-02-27T09:00", next(listOf(plan("2027-02-28")), "2026-12-23T10:00"))
    }

    @Test
    fun `the EMIs of a month are those still to be paid, in order`() {
        val december = YearMonth.of(2026, 12)
        val plans = listOf(plan("2027-01-31", dueDay = 31).copy(name = "Home"), plan("2026-12-28", left = 2, next = 4_000_00), plan("2027-01-01", left = 0))
        assertEquals(listOf("2026-12-28" to 4_000_00L), plans.inMonth(december).map { it.day.toString() to it.amount })
        assertEquals(listOf("Bike" to "2027-01-28", "Home" to "2027-01-31"), plans.inMonth(december.plusMonths(1)).map { it.name to it.day.toString() })
        // The bike is paid off by then, and February is short.
        assertEquals(listOf("2027-02-28"), plans.inMonth(december.plusMonths(2)).map { it.day.toString() })
        val expected = Expected(december, plans.inMonth(december), 1_000_00, 4_500_00)
        assertEquals(4_000_00L, expected.emiTotal)
        assertEquals(5_000_00L, expected.total)
        assertEquals(-500_00L, expected.left)
        assertNull(expected.copy(income = null).left)
    }

    @Test
    fun `interest is read as typed or not at all`() {
        mapOf("10.5" to 1050, "8" to 800, "36%" to 3600, "0" to 0, ".5" to 50, "9." to 900, "60" to 6000).forEach { (typed, rate) -> assertEquals(typed, rate, Rate.parse(typed)) }
        for (bad in listOf("", "60.01", "100", "-1", "1.234", "ten", ".")) assertNull(bad, Rate.parse(bad))
        for (rate in listOf(0, 50, 800, 1050, 1234)) assertEquals(rate, Rate.parse(Rate.text(rate)))
    }
}
