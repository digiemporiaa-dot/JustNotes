package app.vaultchat.domain

import app.vaultchat.domain.finance.EntryKind
import app.vaultchat.domain.finance.Money
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FinanceTest {
    @Test
    fun `amounts are written the Indian way`() {
        val cases = mapOf(0L to "₹0", 95_00L to "₹95", 1_000_00L to "₹1,000", 12_345_50L to "₹12,345.50", 1_23_456_00L to "₹1,23,456", 1_23_45_678_05L to "₹1,23,45,678.05", -2_500_00L to "−₹2,500")
        cases.forEach { (paise, text) -> assertEquals(text, Money.text(paise)) }
    }

    @Test
    fun `short amounts never say more than there is`() {
        val cases = mapOf(950_00L to "₹950", 1_000_00L to "₹1K", 9_999_00L to "₹9.9K", 45_900_00L to "₹45K", 1_25_000_00L to "₹1.2L", 3_00_00_000_00L to "₹3Cr", -12_000_00L to "−₹12K")
        cases.forEach { (paise, text) -> assertEquals(text, Money.short(paise)) }
    }

    @Test
    fun `typed amounts are read exactly or not at all`() {
        val good = mapOf("450" to 450_00L, "1,234.5" to 1_234_50L, "₹99.99" to 99_99L, ".5" to 50L, "7." to 7_00L, "20000000" to Money.MAX)
        good.forEach { (typed, paise) -> assertEquals(typed, paise, Money.parse(typed)) }
        for (bad in listOf("", "0", "0.00", ".", "-5", "1.234", "abc", "20000000.01", "99999999999", "1e5", "१२")) assertNull(bad, Money.parse(bad))
        for (paise in listOf(1L, 50L, 7_00L, 1_234_50L, Money.MAX)) assertEquals(paise, Money.parse(Money.typed(paise)))
    }

    @Test
    fun `categories have names the server takes`() {
        for (k in EntryKind.entries) {
            assertEquals(k, EntryKind.of(k.id))
            assertEquals(k.categories.distinct(), k.categories)
            assertTrue(k.categories.all { Regex("[a-z]{2,20}").matches(it) } && k.categories.last() == "other")
        }
    }
}
