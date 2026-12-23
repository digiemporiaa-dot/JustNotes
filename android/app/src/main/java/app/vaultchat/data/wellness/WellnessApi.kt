package app.vaultchat.data.wellness

import app.vaultchat.data.auth.AuthorizedCaller
import app.vaultchat.data.network.ApiResult
import app.vaultchat.data.network.HttpJson
import app.vaultchat.domain.wellness.AlarmSound
import app.vaultchat.domain.wellness.ClockAlarm
import app.vaultchat.domain.wellness.Dose
import app.vaultchat.domain.wellness.DoseStatus
import app.vaultchat.domain.wellness.Drink
import app.vaultchat.domain.wellness.GivenWater
import app.vaultchat.domain.wellness.Giver
import app.vaultchat.domain.wellness.Medicine
import app.vaultchat.domain.wellness.OwnWellness
import app.vaultchat.domain.wellness.WakeTask
import app.vaultchat.domain.wellness.WaterPlan
import app.vaultchat.domain.wellness.WellnessChange
import kotlinx.serialization.Serializable

@Serializable
data class DrinkDto(val id: String, val at: String)

@Serializable
data class WaterDto(
    val enabled: Boolean,
    val goal: Int,
    val startMinute: Int,
    val endMinute: Int,
    val intervalMinutes: Int,
    val drinks: List<DrinkDto> = emptyList(),
)

@Serializable
data class DoseDto(val minute: Int, val status: String, val at: String)

@Serializable
data class MedicineDto(val id: String, val name: String, val dose: String = "", val times: List<Int>, val doses: List<DoseDto> = emptyList(), val setBy: GiverDto? = null)

/** Who set a reminder for someone else (D-40). In another person's row it can only be the user. */
@Serializable
data class GiverDto(val username: String, val nickname: String? = null) {
    fun toGiver() = Giver(username, nickname?.takeIf { it.isNotBlank() } ?: username)
}

@Serializable
data class GivenWaterDto(val goal: Int, val startMinute: Int, val endMinute: Int, val intervalMinutes: Int, val setBy: GiverDto) {
    fun toGiven() = GivenWater(setBy.toGiver(), WaterPlan(true, goal, startMinute, endMinute, intervalMinutes))
}

@Serializable
data class AlarmDto(
    val id: String,
    val minute: Int,
    val days: Int,
    val label: String,
    val enabled: Boolean,
    val sound: String,
    val task: String,
    val snoozeMinutes: Int,
) {
    fun toAlarm() = ClockAlarm(
        id, minute, days, label, enabled,
        if (sound == "ringtone") AlarmSound.RINGTONE else AlarmSound.NATURE,
        if (task == "sums") WakeTask.SUMS else WakeTask.SHAKE,
        snoozeMinutes,
    )
}

/** One person's reminders on one day (docs/14 §wellness, D-37): the user's own ([mine]) or a connected person's. */
@Serializable
data class PersonWellnessDto(
    val mine: Boolean,
    val username: String,
    val nickname: String? = null,
    val avatar: String? = null,
    val water: WaterDto,
    val medicines: List<MedicineDto> = emptyList(),
    /** Clock alarms (D-38); null from a server that does not know them yet. */
    val alarms: List<AlarmDto>? = null,
    /** Water reminders set by someone else (D-40): the user's own row has all, another's only the user's; null from an older server. */
    val givenWater: List<GivenWaterDto>? = null,
) {
    val name: String get() = nickname?.takeIf { it.isNotBlank() } ?: username

    fun toOwn(day: String) = OwnWellness(
        plan = WaterPlan(water.enabled, water.goal, water.startMinute, water.endMinute, water.intervalMinutes),
        drinks = water.drinks.map { Drink(it.id, day) },
        medicines = medicines.map { Medicine(it.id, it.name, it.dose, it.times, it.setBy?.toGiver()) },
        doses = medicines.flatMap { m -> m.doses.map { Dose(m.id, day, it.minute, if (it.status == "skipped") DoseStatus.SKIPPED else DoseStatus.TAKEN) } },
        alarms = alarms.orEmpty().map { it.toAlarm() },
        givenWater = givenWater.orEmpty().map { it.toGiven() },
    )
}

@Serializable
data class WellnessDto(val people: List<PersonWellnessDto>)

@Serializable
private data class DayBody(val day: String)

@Serializable
private data class PlanBody(val enabled: Boolean, val goal: Int, val startMinute: Int, val endMinute: Int, val intervalMinutes: Int)

@Serializable
private data class GivenPlanBody(val goal: Int, val startMinute: Int, val endMinute: Int, val intervalMinutes: Int)

@Serializable
private data class MedicineBody(val name: String, val dose: String, val times: List<Int>)

@Serializable
private data class AlarmBody(
    val minute: Int,
    val days: Int,
    val label: String,
    val enabled: Boolean,
    val sound: String,
    val task: String,
    val snoozeMinutes: Int,
)

@Serializable
private data class StatusBody(val status: String)

/** What the repository needs of the server (a test stands in for it). */
interface WellnessRemote {
    suspend fun load(day: String): ApiResult<WellnessDto>
    suspend fun send(change: WellnessChange): ApiResult<Unit>

    /** A plan, medicine or removal of one for the connected person [username] (D-40). */
    suspend fun sendFor(username: String, change: WellnessChange): ApiResult<Unit>
}

class WellnessApi(private val http: HttpJson, private val caller: AuthorizedCaller) : WellnessRemote {
    override suspend fun load(day: String): ApiResult<WellnessDto> = caller.call { http.get("api/v1/wellness?day=$day", WellnessDto.serializer(), it) }

    override suspend fun send(change: WellnessChange): ApiResult<Unit> = caller.call { token ->
        val c = change
        when (c.kind) {
            WellnessChange.Kind.PLAN -> {
                val p = c.plan ?: WaterPlan()
                http.put("$ROOT/water", PlanBody(p.enabled, p.goal, p.startMinute, p.endMinute, p.intervalMinutes), PlanBody.serializer(), null, token)
            }
            WellnessChange.Kind.DRINK -> http.put("$ROOT/water/drinks/${c.id}", DayBody(c.day), DayBody.serializer(), null, token)
            WellnessChange.Kind.UNDO_DRINK -> http.delete("$ROOT/water/drinks/${c.id}", token)
            WellnessChange.Kind.MEDICINE -> {
                val m = c.medicine ?: return@call ApiResult.Ok(Unit)
                http.put("$ROOT/medicines/${m.id}", MedicineBody(m.name, m.dose, m.times), MedicineBody.serializer(), null, token)
            }
            WellnessChange.Kind.REMOVE_MEDICINE -> http.delete("$ROOT/medicines/${c.id}", token)
            WellnessChange.Kind.ALARM -> {
                val a = c.alarm ?: return@call ApiResult.Ok(Unit)
                val body = AlarmBody(a.minute, a.days, a.label, a.enabled, a.sound.name.lowercase(), a.task.name.lowercase(), a.snoozeMinutes)
                http.put("$ROOT/alarms/${a.id}", body, AlarmBody.serializer(), null, token)
            }
            WellnessChange.Kind.REMOVE_GIVEN_WATER -> http.delete("$ROOT/water/from/${c.id}", token)
            WellnessChange.Kind.REMOVE_ALARM -> http.delete("$ROOT/alarms/${c.id}", token)
            WellnessChange.Kind.DOSE -> {
                val path = "$ROOT/medicines/${c.id}/doses/${c.day}/${c.minute}"
                val status = c.status
                if (status == null) http.delete(path, token) else http.put(path, StatusBody(status.name.lowercase()), StatusBody.serializer(), null, token)
            }
        }
    }

    override suspend fun sendFor(username: String, change: WellnessChange): ApiResult<Unit> = caller.call { token ->
        val root = "$ROOT/people/$username"
        val p = change.plan
        val m = change.medicine
        when {
            p != null -> http.put("$root/water", GivenPlanBody(p.goal, p.startMinute, p.endMinute, p.intervalMinutes), GivenPlanBody.serializer(), null, token)
            m != null -> http.put("$root/medicines/${m.id}", MedicineBody(m.name, m.dose, m.times), MedicineBody.serializer(), null, token)
            change.kind == WellnessChange.Kind.REMOVE_GIVEN_WATER -> http.delete("$root/water", token)
            else -> http.delete("$root/medicines/${change.id}", token)
        }
    }

    private companion object {
        const val ROOT = "api/v1/wellness"
    }
}
