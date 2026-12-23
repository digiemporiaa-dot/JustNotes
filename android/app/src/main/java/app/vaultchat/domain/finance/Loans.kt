package app.vaultchat.domain.finance

import kotlinx.serialization.Serializable
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.temporal.ChronoUnit

/** What the phone keeps of a loan (D-42) to remind of its EMIs without a network. */
@Serializable
data class EmiPlan(val id: String, val name: String, val emi: Long, val nextAmount: Long, val nextDue: String, val dueDay: Int, val left: Int) {
    /** The EMI falling on [day], or null. An EMI not marked as paid does not stop the reminders of the months after it. */
    fun amountOn(day: LocalDate): Long? {
        val first = LocalDate.parse(nextDue)
        if (day == first) return nextAmount.takeIf { left > 0 }
        val k = ChronoUnit.MONTHS.between(YearMonth.from(first), YearMonth.from(day))
        return emi.takeIf { k in 1 until left && day == YearMonth.from(day).let { it.atDay(minOf(dueDay, it.lengthOfMonth())) } }
    }

    /** The first EMI day on or after [day]. */
    fun nextFrom(day: LocalDate): LocalDate? {
        val first = LocalDate.parse(nextDue)
        if (left <= 0) return null
        if (first >= day) return first
        val month = YearMonth.from(day)
        return listOf(month, month.plusMonths(1)).map { it.atDay(minOf(dueDay, it.lengthOfMonth())) }.firstOrNull { it >= day && amountOn(it) != null }
    }
}

/** The day before an EMI and on its day, at 9 in the morning (owner 2026-12-23). */
object EmiTimes {
    const val HOUR = 9

    /** What a reminder on [day] is about: the EMIs of that day and of the next. */
    data class Due(val today: List<Pair<EmiPlan, Long>>, val tomorrow: List<Pair<EmiPlan, Long>>) {
        val isEmpty: Boolean get() = today.isEmpty() && tomorrow.isEmpty()
    }

    fun due(plans: List<EmiPlan>, day: LocalDate): Due {
        fun on(d: LocalDate) = plans.mapNotNull { p -> p.amountOn(d)?.let { p to it } }
        return Due(on(day), on(day.plusDays(1)))
    }

    /** The next reminder after [now]. */
    fun next(plans: List<EmiPlan>, now: LocalDateTime): LocalDateTime? {
        // The first day whose reminder is still to come.
        val from = if (now < now.toLocalDate().atTime(HOUR, 0)) now.toLocalDate() else now.toLocalDate().plusDays(1)
        return plans.mapNotNull { p -> p.nextFrom(from)?.let { maxOf(from, it.minusDays(1)) } }.minOrNull()?.atTime(HOUR, 0)
    }
}

/** Interest a year in hundredths of a percent: 10.5 % is 1050. */
object Rate {
    /** 60 %, as on the server. */
    const val MAX = 6000

    fun parse(typed: String): Int? {
        val clean = typed.trim().removeSuffix("%").trim()
        if (!Regex("\\d{1,2}(\\.\\d{0,2})?|\\.\\d{1,2}").matches(clean)) return null
        return BigDecimal(if (clean.startsWith(".")) "0$clean" else clean.removeSuffix(".")).movePointRight(2).toInt().takeIf { it <= MAX }
    }

    /** As it is typed and shown: 10.5 */
    fun text(rate: Int): String = if (rate == 0) "0" else BigDecimal(rate).movePointLeft(2).stripTrailingZeros().toPlainString()
}

/** The kinds of loan the server knows. */
val LoanKinds = listOf("home", "car", "bike", "personal", "education", "gold", "card", "gadget", "family", "other")
