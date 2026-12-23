package app.vaultchat.ui.finance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.vaultchat.data.finance.EntryDto
import app.vaultchat.data.finance.FinanceRemote
import app.vaultchat.data.finance.LoanBody
import app.vaultchat.data.finance.LoansDto
import app.vaultchat.data.finance.LoansRemote
import app.vaultchat.data.finance.LoansRepository
import app.vaultchat.data.finance.PaymentBody
import app.vaultchat.data.network.ApiResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class LoansState(
    val data: LoansDto? = null,
    val saving: Boolean = false,
    val asking: Boolean = false,
    val problem: FinanceProblem? = null,
    val sessionEnded: Boolean = false,
)

/** Loans, EMIs and the plan to be debt free (D-42). Every change goes to the server, which works the plan out again. */
class LoansViewModel(private val repository: LoansRepository, private val finance: FinanceRemote) : ViewModel() {
    private val _state = MutableStateFlow(LoansState(repository.loans.value))
    val state: StateFlow<LoansState> = _state.asStateFlow()

    init {
        viewModelScope.launch { repository.loans.collect { loans -> _state.update { it.copy(data = loans) } } }
    }

    fun refresh() {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        when (val r = repository.refresh()) {
            is ApiResult.Ok -> _state.update { it.copy(problem = it.problem.takeIf { p -> p != FinanceProblem.OFFLINE && p != FinanceProblem.NOT_READ }) }
            // Also a server that does not know loans yet.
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

    fun problemSeen() = _state.update { it.copy(problem = null) }

    /** A new loan or payment gets its id when its form opens, so trying again after a lost answer does not add it twice. */
    fun save(id: String, loan: LoanBody, done: () -> Unit) = change(done) { save(id, loan) }
    fun remove(id: String, done: () -> Unit) = change(done) { remove(id) }
    fun pay(id: String, payment: PaymentBody, done: () -> Unit) = change(done) { pay(id, payment) }
    fun undo(id: String, paymentId: String, done: () -> Unit) = change(done) { undo(id, paymentId) }
    fun setPlan(income: Long?, extra: Long, done: () -> Unit) = change(done) { setPlan(income, extra) }
    fun addExpense(entry: EntryDto, done: () -> Unit) = change(done) { finance.save(entry) }

    private fun change(done: () -> Unit, send: suspend LoansRemote.() -> ApiResult<Unit>) {
        if (_state.value.saving) return
        _state.update { it.copy(saving = true, problem = null) }
        viewModelScope.launch {
            val r = repository.remote.send()
            if (r is ApiResult.Ok) {
                done()
                load()
            } else {
                failed(r, FinanceProblem.REFUSED)
                // Paid from another screen: show what is true now.
                if (r is ApiResult.HttpError && r.status == 409) repository.refresh()
            }
            // Only now, so the button cannot pay the EMI still shown a second time.
            _state.update { it.copy(saving = false) }
        }
    }

    fun askAdvice() {
        if (_state.value.asking) return
        _state.update { it.copy(asking = true, problem = null) }
        viewModelScope.launch {
            val r = repository.remote.askAdvice()
            if (r is ApiResult.Ok) load() else failed(r, if (r is ApiResult.HttpError && r.status == 429) FinanceProblem.AI_LIMIT else FinanceProblem.AI_FAILED)
            _state.update { it.copy(asking = false) }
        }
    }
}
