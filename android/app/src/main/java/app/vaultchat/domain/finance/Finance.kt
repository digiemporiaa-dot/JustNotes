package app.vaultchat.domain.finance

import java.math.BigDecimal
import java.math.RoundingMode

/** The side of the month an entry is on (D-39): income, or expenses for the other two. */
enum class EntryKind(val id: String, val categories: List<String>) {
    INCOME("income", listOf("salary", "business", "freelance", "interest", "gift", "refund", "other")),
    EXPENSE("expense", listOf("food", "eatingout", "rent", "bills", "travel", "shopping", "health", "education", "family", "fun", "loan", "other")),

    /** Put aside on purpose (deposit, SIP, gold). It leaves the pocket but is still the user's, so it is not an expense. */
    SAVING("saving", listOf("bank", "deposit", "investment", "gold", "emergency", "other"));

    companion object {
        fun of(id: String): EntryKind = entries.firstOrNull { it.id == id } ?: EXPENSE
    }
}

/** Amounts in paise, written the Indian way: ₹1,23,456.50. */
object Money {
    /** Largest amount of one entry, as on the server: ₹2 crore. */
    const val MAX = 2_000_000_000L

    fun text(paise: Long): String {
        val abs = kotlin.math.abs(paise)
        val rest = (abs % 100).toInt()
        return (if (paise < 0) "−₹" else "₹") + grouped(abs / 100) + if (rest == 0) "" else ".%02d".format(java.util.Locale.ROOT, rest)
    }

    /** For small places: ₹950, ₹45K, ₹1.2L, ₹3Cr. */
    fun short(paise: Long): String {
        val rupees = kotlin.math.abs(paise) / 100
        val (unit, mark) = when {
            rupees >= 10_000_000 -> 10_000_000L to "Cr"
            rupees >= 100_000 -> 100_000L to "L"
            rupees >= 1_000 -> 1_000L to "K"
            else -> 1L to ""
        }
        // Rounded down, so it never says more than there is.
        val number = BigDecimal(rupees).divide(BigDecimal(unit), if (rupees / unit >= 10) 0 else 1, RoundingMode.DOWN).stripTrailingZeros().toPlainString()
        return (if (paise < 0) "−₹" else "₹") + number + mark
    }

    /** What was typed, in paise; null when it is not an amount an entry can have. */
    fun parse(typed: String): Long? {
        val clean = typed.replace(",", "").replace("₹", "").trim()
        if (!Regex("\\d{1,9}(\\.\\d{0,2})?|\\.\\d{1,2}").matches(clean)) return null
        val paise = BigDecimal(if (clean.startsWith(".")) "0$clean" else clean.removeSuffix(".")).movePointRight(2).toLong()
        return paise.takeIf { it in 1..MAX }
    }

    /** An amount as it is typed, for changing it: 1234.5 */
    fun typed(paise: Long): String = BigDecimal(paise).movePointLeft(2).stripTrailingZeros().toPlainString()

    private fun grouped(rupees: Long): String {
        val s = rupees.toString()
        if (s.length <= 3) return s
        return s.dropLast(3).reversed().chunked(2).joinToString(",").reversed() + "," + s.takeLast(3)
    }
}
