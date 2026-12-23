package app.vaultchat.data.wellness

import app.vaultchat.data.network.ApiResult
import app.vaultchat.domain.wellness.ClockAlarm
import app.vaultchat.domain.wellness.DoseStatus
import app.vaultchat.domain.wellness.Medicine
import app.vaultchat.domain.wellness.OwnWellness
import app.vaultchat.domain.wellness.WaterPlan
import app.vaultchat.domain.wellness.WellnessChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.util.UUID

/** What the phone keeps of the reminders of [userId]: their own data and the changes the server has not got yet. */
@Serializable
data class SavedWellness(
    val userId: String,
    val own: OwnWellness = OwnWellness(),
    val waiting: List<WellnessChange> = emptyList(),
    /** Read from the server before, so what others set since then is new. */
    val read: Boolean = false,
)

interface WellnessStore {
    fun load(): SavedWellness?
    fun save(value: SavedWellness?)
}

data class WellnessState(
    val own: OwnWellness = OwnWellness(),
    /** The connected people's reminders of the day last read; not kept on the phone. */
    val people: List<PersonWellnessDto> = emptyList(),
    /** The server could not be reached last time. */
    val offline: Boolean = false,
    /** The server lets the user set reminders for the people they are connected with (D-40). */
    val canGive: Boolean = false,
)

/**
 * The water and medicine reminders (D-37). The phone's copy comes first: every change is kept and shown at once, so the
 * alarms and their buttons work without a network, and is sent to the server (which the connected people read) in order
 * as soon as it can be reached. [onOwnChanged] is told when the user's own reminders changed, to set the alarms again.
 */
class WellnessRepository(
    private val remote: WellnessRemote,
    private val store: WellnessStore,
    private val scope: CoroutineScope,
    private val userId: () -> String?,
    private val today: () -> LocalDate = LocalDate::now,
) {
    var onOwnChanged: () -> Unit = {}

    /** Someone set a new reminder for the user (D-40). */
    var onGiven: () -> Unit = {}

    private val lock = Any()
    private val syncing = Mutex()

    /** The server has answered about reminders since the app started. */
    private var known = false

    /** It also knows clock alarms (D-38). */
    private var knowsAlarms = false
    private var saved: SavedWellness? = store.load()
    private val _state = MutableStateFlow(WellnessState(own = current()?.own ?: OwnWellness()))
    val state: StateFlow<WellnessState> = _state.asStateFlow()

    /** The signed-in user's copy; someone else's (an earlier sign-in) counts as none. */
    private fun current(): SavedWellness? {
        val me = userId() ?: return null
        return saved?.takeIf { it.userId == me } ?: SavedWellness(me)
    }

    private fun update(change: (SavedWellness) -> SavedWellness): Boolean {
        val before: OwnWellness
        val after: SavedWellness
        synchronized(lock) {
            val now = current() ?: return false
            before = _state.value.own
            after = change(now)
            saved = after
            store.save(after)
            _state.value = _state.value.copy(own = after.own)
        }
        if (after.own != before) onOwnChanged()
        return true
    }

    private fun apply(vararg changes: WellnessChange) {
        val ok = update { s -> s.copy(own = changes.fold(s.own) { w, c -> c.applyTo(w) }.recent(), waiting = s.waiting + changes) }
        if (ok) scope.launch { sync() }
    }

    fun drink() = apply(WellnessChange(WellnessChange.Kind.DRINK, id = UUID.randomUUID().toString(), day = today().toString()))

    /** Takes back today's last glass. */
    fun undoDrink() {
        val day = today().toString()
        val last = _state.value.own.drinks.lastOrNull { it.day == day } ?: return
        apply(WellnessChange(WellnessChange.Kind.UNDO_DRINK, id = last.id))
    }

    fun setPlan(plan: WaterPlan) = apply(WellnessChange(WellnessChange.Kind.PLAN, plan = plan))

    fun saveMedicine(id: String?, name: String, dose: String, times: List<Int>) {
        val m = medicine(id, name, dose, times) ?: return
        apply(WellnessChange(WellnessChange.Kind.MEDICINE, id = m.id, medicine = m))
    }

    private fun medicine(id: String?, name: String, dose: String, times: List<Int>): Medicine? =
        Medicine(id ?: UUID.randomUUID().toString(), name.trim().take(Medicine.TEXT_MAX), dose.trim().take(Medicine.TEXT_MAX), times.distinct().sorted().take(Medicine.TIMES_MAX))
            .takeIf { it.name.isNotEmpty() && it.times.isNotEmpty() }

    // For someone else (D-40): sent at once and not kept for later, so the user knows whether that person has it.

    suspend fun saveMedicineFor(username: String, id: String?, name: String, dose: String, times: List<Int>): Boolean {
        val m = medicine(id, name, dose, times) ?: return false
        return give(username, WellnessChange(WellnessChange.Kind.MEDICINE, id = m.id, medicine = m))
    }

    suspend fun removeMedicineFor(username: String, id: String): Boolean = give(username, WellnessChange(WellnessChange.Kind.REMOVE_MEDICINE, id = id))

    suspend fun setWaterFor(username: String, plan: WaterPlan): Boolean = give(username, WellnessChange(WellnessChange.Kind.PLAN, plan = plan))

    suspend fun removeWaterFor(username: String): Boolean = give(username, WellnessChange(WellnessChange.Kind.REMOVE_GIVEN_WATER))

    private suspend fun give(username: String, change: WellnessChange): Boolean {
        if (remote.sendFor(username, change) !is ApiResult.Ok) return false
        sync()
        return true
    }

    /** The user no longer wants the water reminders [username] set for them. */
    fun refuseWaterFrom(username: String) = apply(WellnessChange(WellnessChange.Kind.REMOVE_GIVEN_WATER, id = username))

    /** Also one that someone else set for the user. */
    fun removeMedicine(id: String) = apply(WellnessChange(WellnessChange.Kind.REMOVE_MEDICINE, id = id))

    fun saveAlarm(alarm: ClockAlarm) {
        val a = alarm.copy(id = alarm.id.ifEmpty { UUID.randomUUID().toString() }, label = alarm.label.trim().take(ClockAlarm.LABEL_MAX))
        apply(WellnessChange(WellnessChange.Kind.ALARM, id = a.id, alarm = a))
    }

    fun removeAlarm(id: String) = apply(WellnessChange(WellnessChange.Kind.REMOVE_ALARM, id = id))

    fun setDoses(medicineIds: List<String>, day: LocalDate, minute: Int, status: DoseStatus?) {
        if (medicineIds.isEmpty()) return
        apply(*medicineIds.map { WellnessChange(WellnessChange.Kind.DOSE, id = it, day = day.toString(), minute = minute, status = status) }.toTypedArray())
    }

    /** Sends what is waiting, then reads today's reminders of everyone. */
    suspend fun sync() = syncing.withLock {
        val me = userId() ?: return@withLock
        // The state follows whoever is signed in now.
        update { it }
        // A server from before these reminders answers "not found" to everything: nothing may be dropped for that.
        val waiting = synchronized(lock) { current()?.waiting.orEmpty() }
        if (waiting.isNotEmpty() && (!known || (!knowsAlarms && waiting.any { it.aboutAlarm }))) {
            val r = remote.load(today().toString())
            if (r !is ApiResult.Ok) {
                _state.value = _state.value.copy(offline = true)
                return@withLock
            }
            knowsAlarms = r.value.people.any { it.alarms != null }
        }
        known = true
        while (true) {
            val next = synchronized(lock) { current()?.waiting?.firstOrNull { knowsAlarms || !it.aboutAlarm } } ?: break
            val r = remote.send(next)
            // A change the server refuses (removed meanwhile, too old) would block the rest for ever: it is dropped.
            val refused = r is ApiResult.HttpError && r.status in 400..499 && r.status !in RETRY
            if (r !is ApiResult.Ok && !refused) {
                _state.value = _state.value.copy(offline = true)
                return@withLock
            }
            if (userId() != me) return@withLock
            update { s -> s.copy(waiting = s.waiting - next) }
        }
        val day = today().toString()
        when (val r = remote.load(day)) {
            is ApiResult.Ok -> {
                if (userId() != me) return@withLock
                val row = r.value.people.firstOrNull { it.mine }
                val mine = row?.toOwn(day)
                knowsAlarms = row?.alarms != null
                // Changes made while it was read are not in it yet: put them on top.
                if (mine != null) {
                    var news = false
                    update { s ->
                        val older = s.own.copy(drinks = s.own.drinks.filter { it.day != day }, doses = s.own.doses.filter { it.day != day })
                        val merged = mine.copy(drinks = older.drinks + mine.drinks, doses = older.doses + mine.doses, alarms = if (knowsAlarms) mine.alarms else older.alarms)
                        val own = s.waiting.fold(merged) { w, c -> c.applyTo(w) }.recent()
                        news = s.read && (own.given - s.own.given).isNotEmpty()
                        s.copy(own = own, read = true)
                    }
                    if (news) onGiven()
                }
                _state.value = _state.value.copy(people = r.value.people.filterNot { it.mine }, offline = false, canGive = row?.givenWater != null)
            }
            else -> _state.value = _state.value.copy(offline = true)
        }
    }

    /** Signed out: nothing of the reminders stays on the phone, and none ring. */
    fun clear() {
        synchronized(lock) {
            saved = null
            store.save(null)
            _state.value = WellnessState()
        }
        onOwnChanged()
    }

    /** The phone keeps yesterday and today only; the server keeps the rest (30 days). */
    private fun OwnWellness.recent(): OwnWellness {
        val from = today().minusDays(1).toString()
        return copy(drinks = drinks.filter { it.day >= from }, doses = doses.filter { it.day >= from })
    }

    private companion object {
        /** Not the change's fault: signed out for a moment, too many requests, an old server without these reminders. */
        val RETRY = setOf(401, 403, 408, 426, 429)
    }
}
