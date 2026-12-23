package app.vaultchat.ui

import app.vaultchat.data.finance.AiDto
import app.vaultchat.data.finance.EmiStore
import app.vaultchat.data.finance.EntryDto
import app.vaultchat.data.finance.FinanceRemote
import app.vaultchat.data.finance.HistoryDto
import app.vaultchat.data.finance.LoanBody
import app.vaultchat.data.finance.LoanDto
import app.vaultchat.data.finance.LoansDto
import app.vaultchat.data.finance.LoansRemote
import app.vaultchat.data.finance.LoansRepository
import app.vaultchat.data.finance.MonthDto
import app.vaultchat.data.finance.PaymentBody
import app.vaultchat.data.finance.PersonFinanceDto
import app.vaultchat.data.finance.SavedEmis
import app.vaultchat.data.network.ApiResult
import app.vaultchat.ui.finance.FinanceProblem
import app.vaultchat.ui.finance.FinanceViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.YearMonth

@OptIn(ExperimentalCoroutinesApi::class)
class FinanceViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val december = YearMonth.of(2026, 12)

    private class FakeServer : FinanceRemote {
        val entries = linkedMapOf<String, EntryDto>()
        var fail: ApiResult<Nothing>? = null
        var loads = 0
        override suspend fun load(month: String): ApiResult<MonthDto> {
            loads++
            fail?.let { return it }
            val own = entries.values.filter { it.day.startsWith(month) }
            fun sum(kind: String) = own.filter { it.kind == kind }.sumOf { it.amount }
            val total = HistoryDto(month, sum("income"), sum("expense"), sum("saving"))
            return ApiResult.Ok(MonthDto(AiDto("Google", 5), listOf(PersonFinanceDto(true, "me", history = listOf(total), entries = own), PersonFinanceDto(false, "priya", "Priya", history = listOf(HistoryDto(month, 1, 0, 0))))))
        }
        override suspend fun save(entry: EntryDto): ApiResult<Unit> = fail ?: ApiResult.Ok(Unit).also { entries[entry.id] = entry }
        override suspend fun remove(id: String): ApiResult<Unit> = fail ?: ApiResult.Ok(Unit).also { entries.remove(id) }
        override suspend fun setGoal(goal: Long?): ApiResult<Unit> = fail ?: ApiResult.Ok(Unit)
        override suspend fun askTips(month: String): ApiResult<Unit> = fail ?: ApiResult.Ok(Unit)
    }

    private class FakeLoans : LoansRemote {
        var answer: ApiResult<LoansDto> = ApiResult.Ok(LoansDto(loans = listOf(LoanDto("a", "Bike", "bike", 5_000_00, null, 24, 4, 20, 100_000_00, 5_000_00, "2026-12-28", 28)), financeIncome = 40_000_00, expenses = 9_000_00))
        override suspend fun load(): ApiResult<LoansDto> = answer
        override suspend fun save(id: String, loan: LoanBody): ApiResult<Unit> = ApiResult.NetworkError
        override suspend fun remove(id: String): ApiResult<Unit> = ApiResult.NetworkError
        override suspend fun pay(id: String, payment: PaymentBody): ApiResult<Unit> = ApiResult.NetworkError
        override suspend fun undo(id: String, paymentId: String): ApiResult<Unit> = ApiResult.NetworkError
        override suspend fun setPlan(income: Long?, extra: Long): ApiResult<Unit> = ApiResult.NetworkError
        override suspend fun askAdvice(): ApiResult<Unit> = ApiResult.NetworkError
    }

    private class NoStore : EmiStore {
        override fun load(): SavedEmis? = null
        override fun save(value: SavedEmis?) = Unit
    }

    private val loans = FakeLoans()
    private val server = FakeServer()
    private val changes = MutableSharedFlow<Unit>()

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun model() = FinanceViewModel(server, changes, LoansRepository(loans, NoStore()) { "me" }) { december }.also { it.refresh() }

    @Test
    fun `an entry is saved, counted once and removed again`() = runTest(dispatcher) {
        val m = model()
        val food = EntryDto(FinanceViewModel.newId(), "2026-12-20", "expense", 450_00, "food")
        var closed = 0
        repeat(2) {
            m.save(food) { closed++ }
            advanceUntilIdle()
        }
        assertEquals(2, closed)
        assertEquals(450_00L, m.state.value.shown!!.month.expense)
        assertEquals(-450_00L, m.state.value.shown!!.month.saved)
        m.remove(food.id) { closed++ }
        advanceUntilIdle()
        assertTrue(m.state.value.shown!!.entries.isEmpty())
    }

    @Test
    fun `the balance carries last month over and leaves out money put aside`() {
        val month = HistoryDto("2026-12", 55_000_00, 31_345_50, 10_000_00)
        val p = PersonFinanceDto(true, "me", opening = 12_000_00, history = listOf(month))
        assertEquals(25_654_50L, p.balance)
        assertEquals(23_654_50L, p.month.saved)
        assertEquals(-3_345_50L, p.copy(opening = -17_000_00).balance)
        assertNull("a server that does not send it yet", p.copy(opening = null).balance)
    }

    @Test
    fun `what is expected adds the EMIs to come, for the user alone`() = runTest(dispatcher) {
        val read = loans.answer
        loans.answer = ApiResult.NetworkError
        val offline = model()
        advanceUntilIdle()
        assertNull(offline.state.value.expected())
        assertTrue(offline.state.value.loansFailed)
        assertEquals("the month is shown all the same", "me", offline.state.value.shown!!.username)
        loans.answer = read
        server.entries["f"] = EntryDto("f", "2026-12-20", "expense", 450_00, "food")
        val m = model()
        advanceUntilIdle()
        val (now, next) = m.state.value.expected()!!
        assertEquals(5_450_00L, now.total)
        assertEquals(-5_450_00L, now.left)
        assertEquals(december.plusMonths(1), next.month)
        assertEquals(14_000_00L, next.total)
        assertEquals(26_000_00L, next.left)
        m.look(m.state.value.data!!.people[1])
        assertNull(m.state.value.expected())
    }

    @Test
    fun `without a connection the entry form stays open and the month stays shown`() = runTest(dispatcher) {
        val m = model()
        advanceUntilIdle()
        server.fail = ApiResult.NetworkError
        var closed = false
        m.save(EntryDto("a", "2026-12-20", "income", 1, "salary")) { closed = true }
        advanceUntilIdle()
        assertFalse(closed || m.state.value.saving)
        assertEquals(FinanceProblem.OFFLINE, m.state.value.problem)
        assertEquals("me", m.state.value.shown!!.username)
    }

    @Test
    fun `months can be looked through, but not the future, and people by name`() = runTest(dispatcher) {
        val m = model()
        advanceUntilIdle()
        m.show(december.plusMonths(1))
        assertEquals(december, m.state.value.month)
        m.show(december.minusMonths(1))
        assertNull(m.state.value.data)
        advanceUntilIdle()
        assertEquals("2026-11", m.state.value.shown!!.month.month)
        m.show(december)
        assertEquals("shown at once", "2026-12", m.state.value.shown!!.month.month)
        m.look(m.state.value.data!!.people[1])
        assertEquals("Priya", m.state.value.shown!!.name)
        m.look(m.state.value.data!!.people[0])
        assertTrue(m.state.value.shown!!.mine)
    }

    @Test
    fun `a change elsewhere is read, and tips say why they failed`() = runTest(dispatcher) {
        val m = model()
        advanceUntilIdle()
        val before = server.loads
        changes.emit(Unit)
        advanceUntilIdle()
        assertEquals(before + 1, server.loads)
        for ((answer, problem) in listOf(
            ApiResult.HttpError(429, "RATE_LIMITED", null) to FinanceProblem.AI_LIMIT,
            ApiResult.HttpError(503, "AI_UNAVAILABLE", null) to FinanceProblem.AI_FAILED,
            ApiResult.NetworkError to FinanceProblem.OFFLINE,
        )) {
            server.fail = answer
            m.askTips()
            assertTrue(m.state.value.asking)
            advanceUntilIdle()
            assertEquals(problem, m.state.value.problem)
            assertFalse(m.state.value.asking)
        }
        // A server that does not know finance yet.
        server.fail = ApiResult.HttpError(404, "NOT_FOUND", null)
        m.refresh()
        advanceUntilIdle()
        assertEquals(FinanceProblem.NOT_READ, m.state.value.problem)
        server.fail = null
        m.refresh()
        advanceUntilIdle()
        assertNull(m.state.value.problem)
        server.fail = ApiResult.HttpError(401, "SESSION_REVOKED", null)
        m.refresh()
        advanceUntilIdle()
        assertTrue(m.state.value.sessionEnded)
    }
}
