package app.vaultchat.ui.finance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.vaultchat.data.finance.EntryDto
import app.vaultchat.data.finance.FinanceRemote
import app.vaultchat.data.finance.LoansDto
import app.vaultchat.data.finance.LoansRepository
import app.vaultchat.data.finance.MonthDto
import app.vaultchat.data.finance.PersonFinanceDto
import app.vaultchat.data.network.ApiResult
import app.vaultchat.domain.finance.Expected
import app.vaultchat.domain.finance.inMonth
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.YearMonth
import java.util.UUID

/** What went wrong, for the screen to say; the month stays as it was. */
enum class FinanceProblem { OFFLINE, NOT_READ, REFUSED, AI_FAILED, AI_LIMIT }

data class FinanceState(
    val month: YearMonth,
    /** The shown month; null until it is read. */
    val data: MonthDto? = null,
    /** The person looked at, by username; null is the user. */
    val person: String? = null,
    val saving: Boolean = false,
    val asking: Boolean = false,
    val problem: FinanceProblem? = null,
    val sessionEnded: Boolean = false,
    /** The user's own loans, for what is still expected; null until they are read. */
    val loans: LoansDto? = null,
    val loansFailed: Boolean = false,
) {
    val shown: PersonFinanceDto? get() = data?.people?.let { all -> all.firstOrNull { it.username == person } ?: all.firstOrNull { it.mine } }

    /**
     * What is still expected of the shown month and the one after it. Only for the user's own: nobody else may see the loans
     * (D-42). This month counts what was spent and the EMIs to come, the next one a usual month and all its EMIs.
     */
    fun expected(): List<Expected>? {
        val own = shown?.takeIf { it.mine } ?: return null
        val loans = loans ?: return null
        val plans = loans.reminders()
        val next = month.plusMonths(1)
        return listOf(
            Expected(month, plans.inMonth(month), own.month.expense, own.month.income),
            Expected(next, plans.inMonth(next), loans.expenses ?: 0, loans.monthIncome),
        )
    }
}

/** The finance module (D-39): one month at a time, the user's own and the connected people's. */
class FinanceViewModel(
    private val remote: FinanceRemote,
    changes: Flow<Unit>,
    private val loans: LoansRepository,
    private val thisMonth: () -> YearMonth = { YearMonth.now() },
) : ViewModel() {
    private val _state = MutableStateFlow(FinanceState(thisMonth(), loans = loans.loans.value))
    val state: StateFlow<FinanceState> = _state.asStateFlow()
    private var loading: Job? = null
    private var loadingLoans: Job? = null

    /** Months already read, so going back to one shows it at once while it is read again. */
    private val read = mutableMapOf<YearMonth, MonthDto>()

    init {
        viewModelScope.launch { changes.collect { refresh() } }
    }

    fun refresh() {
        loading?.cancel()
        loading = viewModelScope.launch { load() }
        loadingLoans?.cancel()
        loadingLoans = viewModelScope.launch {
            val r = loans.refresh()
            // Without them the month itself is still shown; only the expected part says so.
            _state.update { if (r is ApiResult.Ok) it.copy(loans = r.value, loansFailed = false) else it.copy(loansFailed = true) }
        }
    }

    private suspend fun load() {
        val month = _state.value.month
        when (val r = remote.load(month.toString())) {
            is ApiResult.Ok -> {
                read[month] = r.value
                _state.update { if (it.month == month) it.copy(data = r.value, problem = it.problem.takeIf { p -> p != FinanceProblem.OFFLINE && p != FinanceProblem.NOT_READ }) else it }
            }
            // Also a server that does not know this module yet.
            else -> failed(r, FinanceProblem.NOT_READ)
        }
    }

    private fun failed(r: ApiResult<*>, otherwise: FinanceProblem) = _state.update {
        when {
            r is ApiResult.HttpError && r.status == 401 -> it.copy(sessionEnded = true)
            r is ApiResult.NetworkError -> it.copy(problem = FinanceProblem.OFFLINE)
            else -> it.copy(problem = otherwise)
        }
    }

    fun canGoTo(month: YearMonth) = month <= thisMonth() && month > thisMonth().minusMonths(60)

    fun show(month: YearMonth) {
        if (!canGoTo(month) || month == _state.value.month) return
        _state.update { it.copy(month = month, data = read[month], problem = null) }
        refresh()
    }

    fun look(person: PersonFinanceDto) = _state.update { it.copy(person = person.username.takeUnless { person.mine }) }

    fun problemSeen() = _state.update { it.copy(problem = null) }

    /**
     * Adds [entry] or changes it; [done] runs once the server has it. A new one gets its id from [newId] when the form opens, so
     * trying again after a lost answer does not add it twice.
     */
    fun save(entry: EntryDto, done: () -> Unit) = change(done) { remote.save(entry) }

    fun remove(id: String, done: () -> Unit) = change(done) { remote.remove(id) }

    fun setGoal(goal: Long?, done: () -> Unit) = change(done) { remote.setGoal(goal) }

    private fun change(done: () -> Unit, send: suspend () -> ApiResult<Unit>) {
        if (_state.value.saving) return
        _state.update { it.copy(saving = true, problem = null) }
        viewModelScope.launch {
            val r = send()
            _state.update { it.copy(saving = false) }
            if (r is ApiResult.Ok) {
                done()
                read.clear()
                refresh()
            } else {
                failed(r, FinanceProblem.REFUSED)
            }
        }
    }

    fun askTips() {
        if (_state.value.asking) return
        _state.update { it.copy(asking = true, problem = null) }
        viewModelScope.launch {
            val r = remote.askTips(_state.value.month.toString())
            if (r is ApiResult.Ok) refresh() else failed(r, if (r is ApiResult.HttpError && r.status == 429) FinanceProblem.AI_LIMIT else FinanceProblem.AI_FAILED)
            _state.update { it.copy(asking = false) }
        }
    }

    companion object {
        fun newId(): String = UUID.randomUUID().toString()
    }
}
