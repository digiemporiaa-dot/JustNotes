package app.vaultchat.data.finance

import app.vaultchat.data.network.ApiResult
import app.vaultchat.domain.finance.EmiPlan
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

/** What the phone keeps for the EMI reminders of [userId]; [rung] is the last day one was shown. */
@Serializable
data class SavedEmis(val userId: String, val plans: List<EmiPlan> = emptyList(), val rung: String? = null)

interface EmiStore {
    fun load(): SavedEmis?
    fun save(value: SavedEmis?)
}

/** The user's loans (D-42) as last read, and the copy on the phone its reminders ring from. */
class LoansRepository(val remote: LoansRemote, private val store: EmiStore, private val userId: () -> String?) {
    private val _loans = MutableStateFlow<LoansDto?>(null)
    val loans: StateFlow<LoansDto?> = _loans.asStateFlow()

    /** The EMI days may have changed: set the reminders again. */
    var onChanged: () -> Unit = {}

    private fun saved(): SavedEmis? = userId()?.let { id -> store.load()?.takeIf { it.userId == id } }

    val reminders: List<EmiPlan> get() = saved()?.plans.orEmpty()

    var rung: String?
        get() = saved()?.rung
        set(day) {
            saved()?.let { store.save(it.copy(rung = day)) }
        }

    suspend fun refresh(): ApiResult<LoansDto> {
        val id = userId()
        val r = remote.load()
        // Signed out, or someone else signed in, while it was read.
        if (r is ApiResult.Ok && id != null && id == userId()) {
            _loans.value = r.value
            store.save(SavedEmis(id, r.value.reminders(), saved()?.rung))
            onChanged()
        }
        return r
    }

    fun clear() {
        _loans.value = null
        store.save(null)
        onChanged()
    }
}
