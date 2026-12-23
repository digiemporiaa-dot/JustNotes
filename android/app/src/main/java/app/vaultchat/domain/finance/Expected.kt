package app.vaultchat.domain.finance

import java.time.LocalDate
import java.time.YearMonth

/** An EMI still to be paid. */
data class ComingEmi(val name: String, val day: LocalDate, val amount: Long)

/** The EMIs of these loans that fall in [month] and are not paid yet, the first one first. */
fun List<EmiPlan>.inMonth(month: YearMonth): List<ComingEmi> = mapNotNull { p ->
    val first = LocalDate.parse(p.nextDue)
    val day = if (YearMonth.from(first) == month) first else month.atDay(minOf(p.dueDay, month.lengthOfMonth()))
    p.amountOn(day)?.let { ComingEmi(p.name, day, it) }
}.sortedBy { it.day }

/** What a month will probably cost: [other] is what was spent already, or a usual month's expenses, both without [emis]. */
data class Expected(val month: YearMonth, val emis: List<ComingEmi>, val other: Long, val income: Long?) {
    /** What is to be paid for loans. */
    val emiTotal: Long get() = emis.sumOf { it.amount }
    val total: Long get() = other + emiTotal

    /** Below zero when the money will not be enough; null while the income is not known. */
    val left: Long? get() = income?.let { it - total }
}
