package app.vaultchat.ui

import app.vaultchat.data.finance.EmiStore
import app.vaultchat.data.finance.EntryDto
import app.vaultchat.data.finance.FinanceRemote
import app.vaultchat.data.finance.LoanBody
import app.vaultchat.data.finance.LoanDto
import app.vaultchat.data.finance.LoansDto
import app.vaultchat.data.finance.LoansRemote
import app.vaultchat.data.finance.LoansRepository
import app.vaultchat.data.finance.MonthDto
import app.vaultchat.data.finance.PaymentBody
import app.vaultchat.data.finance.SavedEmis
import app.vaultchat.data.network.ApiResult
import app.vaultchat.ui.finance.FinanceProblem
import app.vaultchat.ui.finance.LoansViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LoansViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    private class FakeServer : LoansRemote {
        var loans = listOf(LoanDto("a", "Bike", "bike", 5_000_00, 1200, 24, 4, 20, 90_000_00, 5_000_00, "2026-12-28", 28))
        val paid = mutableListOf<PaymentBody>()
        var fail: ApiResult<Nothing>? = null
        var onLoad: suspend () -> Unit = {}
        override suspend fun load(): ApiResult<LoansDto> = (fail ?: ApiResult.Ok(LoansDto(loans = loans))).also { onLoad() }
        override suspend fun save(id: String, loan: LoanBody): ApiResult<Unit> = fail ?: ApiResult.Ok(Unit)
        override suspend fun remove(id: String): ApiResult<Unit> = fail ?: ApiResult.Ok(Unit).also { loans = loans.filter { it.id != id } }
        override suspend fun pay(id: String, payment: PaymentBody): ApiResult<Unit> = fail ?: ApiResult.Ok(Unit).also {
            paid += payment
            loans = loans.map { it.copy(paid = it.paid + 1, left = it.left - 1, nextDue = "2027-01-28") }
        }
        override suspend fun undo(id: String, paymentId: String): ApiResult<Unit> = fail ?: ApiResult.Ok(Unit)
        override suspend fun setPlan(income: Long?, extra: Long): ApiResult<Unit> = fail ?: ApiResult.Ok(Unit)
        override suspend fun askAdvice(): ApiResult<Unit> = fail ?: ApiResult.Ok(Unit)
    }

    private class FakeFinance : FinanceRemote {
        val saved = mutableListOf<EntryDto>()
        override suspend fun load(month: String): ApiResult<MonthDto> = ApiResult.NetworkError
        override suspend fun save(entry: EntryDto): ApiResult<Unit> = ApiResult.Ok(Unit).also { saved += entry }
        override suspend fun remove(id: String): ApiResult<Unit> = ApiResult.NetworkError
        override suspend fun setGoal(goal: Long?): ApiResult<Unit> = ApiResult.NetworkError
        override suspend fun askTips(month: String): ApiResult<Unit> = ApiResult.NetworkError
    }

    private class FakeStore : EmiStore {
        var value: SavedEmis? = null
        override fun load() = value
        override fun save(value: SavedEmis?) {
            this.value = value
        }
    }

    private val server = FakeServer()
    private val finance = FakeFinance()
    private val store = FakeStore()
    private var user: String? = "me"
    private var scheduled = 0
    private val repository = LoansRepository(server, store) { user }.also { it.onChanged = { scheduled++ } }
    private val emi = PaymentBody("p", "emi", "2026-12-28", day = "2026-12-28", finance = true)

    @Before
    fun setUp() = Dispatchers.setMain(dispatcher)

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `a paid EMI moves the reminders on, and cannot be paid twice while it is sent`() = runTest(dispatcher) {
        val m = LoansViewModel(repository, finance).also { it.refresh() }
        advanceUntilIdle()
        assertEquals(listOf("2026-12-28"), repository.reminders.map { it.nextDue })
        repository.rung = "2026-12-27"
        server.onLoad = { delay(1_000) }
        var closed = 0
        m.pay("a", emi) { closed++ }
        testScheduler.advanceTimeBy(500)
        // The list still shows the old EMI: the button must stay shut.
        assertTrue(m.state.value.saving)
        m.pay("a", emi.copy(id = "q")) { closed++ }
        advanceUntilIdle()
        assertEquals(listOf(emi), server.paid)
        assertEquals(1, closed)
        assertFalse(m.state.value.saving)
        assertEquals(listOf("2027-01-28"), repository.reminders.map { it.nextDue })
        assertEquals("kept over a refresh", "2026-12-27", repository.rung)
        assertEquals(2, scheduled)
    }

    @Test
    fun `reminders are the user's own and go with the sign-out`() = runTest(dispatcher) {
        repository.refresh()
        user = "other"
        assertTrue(repository.reminders.isEmpty())
        user = "me"
        // Signed out while it was read.
        server.onLoad = { user = null }
        store.value = null
        repository.refresh()
        assertNull(store.value)
        repository.clear()
        assertNull(repository.loans.value)
        // Without a connection what the phone knows stays.
        user = "me"
        server.onLoad = {}
        repository.refresh()
        server.fail = ApiResult.NetworkError
        repository.refresh()
        assertEquals(1, repository.reminders.size)
    }

    @Test
    fun `says what went wrong and keeps the form open`() = runTest(dispatcher) {
        val m = LoansViewModel(repository, finance).also { it.refresh() }
        advanceUntilIdle()
        var closed = false
        for ((answer, problem) in listOf(ApiResult.NetworkError to FinanceProblem.OFFLINE, ApiResult.HttpError(400, "VALIDATION_FAILED", null) to FinanceProblem.REFUSED)) {
            server.fail = answer
            m.pay("a", emi) { closed = true }
            advanceUntilIdle()
            assertEquals(problem, m.state.value.problem)
        }
        assertFalse(closed || m.state.value.saving)
        assertEquals(1, m.state.value.data!!.loans.size)
        for ((answer, problem) in listOf(ApiResult.HttpError(429, "RATE_LIMITED", null) to FinanceProblem.AI_LIMIT, ApiResult.HttpError(503, "AI_UNAVAILABLE", null) to FinanceProblem.AI_FAILED)) {
            server.fail = answer
            m.askAdvice()
            advanceUntilIdle()
            assertEquals(problem, m.state.value.problem)
            assertFalse(m.state.value.asking)
        }
        // A server that does not know loans yet.
        server.fail = ApiResult.HttpError(404, "NOT_FOUND", null)
        m.refresh()
        advanceUntilIdle()
        assertEquals(FinanceProblem.NOT_READ, m.state.value.problem)
        server.fail = null
        m.addExpense(EntryDto("e", "2026-12-23", "expense", 100, "food")) { closed = true }
        advanceUntilIdle()
        assertTrue(closed)
        assertEquals(1, finance.saved.size)
        server.fail = ApiResult.HttpError(401, "SESSION_REVOKED", null)
        m.refresh()
        advanceUntilIdle()
        assertTrue(m.state.value.sessionEnded)
    }

    @Test
    fun `sends what the server expects`() {
        // An extra payment has no due day, and a missing rate is sent as such.
        assertEquals("""{"id":"p","kind":"extra","amount":100,"day":"2026-12-23","finance":false}""", Json.encodeToString(PaymentBody.serializer(), PaymentBody("p", "extra", amount = 100, day = "2026-12-23", finance = false)))
        assertTrue(Json.encodeToString(LoanBody.serializer(), LoanBody("Bike", "bike", 1, null, 2, 0, "2026-12-28")).contains("\"rate\":null"))
        assertFalse("left out unless changed", Json.encodeToString(LoanBody.serializer(), LoanBody("Bike", "bike", 1, null, 2, 0, "2026-12-28")).contains("auto"))
        val d = LoansDto(financeIncome = 50_000_00, expenses = 20_000_00, emis = 5_000_00)
        assertEquals(25_000_00L, d.leftOver)
        assertEquals(35_000_00L, d.copy(income = 60_000_00).leftOver)
        assertNull(d.copy(financeIncome = null).leftOver)
    }
}
