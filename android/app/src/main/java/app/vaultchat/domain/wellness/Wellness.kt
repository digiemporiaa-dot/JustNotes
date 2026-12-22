package app.vaultchat.domain.wellness

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalDateTime

/** Daily water reminders (D-37): a [goal] of glasses, reminded from [startMinute] to [endMinute] (minutes after midnight). */
@Serializable
data class WaterPlan(
    val enabled: Boolean = false,
    val goal: Int = 8,
    val startMinute: Int = 8 * 60,
    val endMinute: Int = 22 * 60,
    val intervalMinutes: Int = 120,
) {
    /** When it reminds, minutes after midnight. */
    fun reminders(): List<Int> = if (!enabled) emptyList() else (startMinute..endMinute step intervalMinutes.coerceAtLeast(MIN_INTERVAL)).toList()

    companion object {
        const val MAX_GOAL = 20
        const val MIN_INTERVAL = 30
    }
}

/** A medicine taken every day at [times] (minutes after midnight), as the user wrote it. */
@Serializable
data class Medicine(val id: String, val name: String, val dose: String = "", val times: List<Int>) {
    companion object {
        const val TEXT_MAX = 60
        const val TIMES_MAX = 8
    }
}

@Serializable
enum class DoseStatus { TAKEN, SKIPPED }

@Serializable
data class Dose(val medicineId: String, val day: String, val minute: Int, val status: DoseStatus)

@Serializable
data class Drink(val id: String, val day: String)

/** One dose on one day's list. */
data class DoseSlot(val medicine: Medicine, val minute: Int, val status: DoseStatus?)

/** Everything of this user's reminders kept on the phone, so they ring and can be answered without a network. */
@Serializable
data class OwnWellness(
    val plan: WaterPlan = WaterPlan(),
    val drinks: List<Drink> = emptyList(),
    val medicines: List<Medicine> = emptyList(),
    val doses: List<Dose> = emptyList(),
    /** Clock alarms (D-38). */
    val alarms: List<ClockAlarm> = emptyList(),
) {
    fun drinksOn(day: LocalDate): Int = day.toString().let { d -> drinks.count { it.day == d } }

    fun status(medicineId: String, day: LocalDate, minute: Int): DoseStatus? =
        day.toString().let { d -> doses.firstOrNull { it.medicineId == medicineId && it.day == d && it.minute == minute }?.status }

    /** The day's doses, earliest first. */
    fun slots(day: LocalDate): List<DoseSlot> =
        medicines.flatMap { m -> m.times.map { DoseSlot(m, it, status(m.id, day, it)) } }.sortedWith(compareBy({ it.minute }, { it.medicine.name.lowercase() }))

    /** The medicines to take at [minute] on [day] that are neither taken nor skipped yet. */
    fun due(day: LocalDate, minute: Int): List<Medicine> = medicines.filter { minute in it.times && status(it.id, day, minute) == null }
}

/** A change the user made. It is applied on the phone at once and sent to the server when that can be reached. */
@Serializable
data class WellnessChange(
    val kind: Kind,
    /** The drink's, medicine's or alarm's id. */
    val id: String = "",
    val day: String = "",
    val minute: Int = 0,
    val status: DoseStatus? = null,
    val plan: WaterPlan? = null,
    val medicine: Medicine? = null,
    val alarm: ClockAlarm? = null,
) {
    @Serializable
    enum class Kind { PLAN, DRINK, UNDO_DRINK, MEDICINE, REMOVE_MEDICINE, DOSE, ALARM, REMOVE_ALARM }

    /** About a clock alarm, which a server from before D-38 does not know. */
    val aboutAlarm: Boolean get() = kind == Kind.ALARM || kind == Kind.REMOVE_ALARM

    fun applyTo(w: OwnWellness): OwnWellness = when (kind) {
        Kind.PLAN -> plan?.let { w.copy(plan = it) } ?: w
        Kind.DRINK -> if (w.drinks.any { it.id == id }) w else w.copy(drinks = w.drinks + Drink(id, day))
        Kind.UNDO_DRINK -> w.copy(drinks = w.drinks.filterNot { it.id == id })
        Kind.MEDICINE -> when {
            medicine == null -> w
            w.medicines.any { it.id == medicine.id } -> w.copy(medicines = w.medicines.map { if (it.id == medicine.id) medicine else it })
            else -> w.copy(medicines = w.medicines + medicine)
        }
        Kind.REMOVE_MEDICINE -> w.copy(medicines = w.medicines.filterNot { it.id == id }, doses = w.doses.filterNot { it.medicineId == id })
        Kind.ALARM -> when {
            alarm == null -> w
            w.alarms.any { it.id == alarm.id } -> w.copy(alarms = w.alarms.map { if (it.id == alarm.id) alarm else it })
            else -> w.copy(alarms = w.alarms + alarm)
        }
        Kind.REMOVE_ALARM -> w.copy(alarms = w.alarms.filterNot { it.id == id })
        Kind.DOSE -> {
            val rest = w.doses.filterNot { it.medicineId == id && it.day == day && it.minute == minute }
            w.copy(doses = if (status == null) rest else rest + Dose(id, day, minute, status))
        }
    }
}

/** A dose time that rings: every medicine of [minute] rings together. */
data class DoseTime(val day: LocalDate, val minute: Int) {
    val at: LocalDateTime get() = day.atStartOfDay().plusMinutes(minute.toLong())
}

/** When the phone reminds next. */
object ReminderTimes {
    /** The next water reminder after [now]; none for the rest of a day whose goal is reached. */
    fun nextWater(w: OwnWellness, now: LocalDateTime): LocalDateTime? {
        val times = w.plan.reminders()
        for (offset in 0L..1L) {
            val day = now.toLocalDate().plusDays(offset)
            if (w.drinksOn(day) >= w.plan.goal) continue
            times.map { DoseTime(day, it).at }.firstOrNull { it > now }?.let { return it }
        }
        return null
    }

    /** The next dose time after [now] with something still to take. */
    fun nextDose(w: OwnWellness, now: LocalDateTime): DoseTime? {
        val minutes = w.medicines.flatMap { it.times }.distinct().sorted()
        for (offset in 0L..1L) {
            val day = now.toLocalDate().plusDays(offset)
            minutes.map { DoseTime(day, it) }.firstOrNull { it.at > now && w.due(day, it.minute).isNotEmpty() }?.let { return it }
        }
        return null
    }

    /** The latest dose time of the last [withinMinutes] that nobody answered (the phone was off then). */
    fun missedDose(w: OwnWellness, now: LocalDateTime, withinMinutes: Long = 60): DoseTime? {
        val minutes = w.medicines.flatMap { it.times }.distinct()
        return listOf(now.toLocalDate(), now.toLocalDate().minusDays(1))
            .flatMap { day -> minutes.map { DoseTime(day, it) } }
            .filter { it.at <= now && it.at >= now.minusMinutes(withinMinutes) && w.due(it.day, it.minute).isNotEmpty() }
            .maxByOrNull { it.at }
    }
}
