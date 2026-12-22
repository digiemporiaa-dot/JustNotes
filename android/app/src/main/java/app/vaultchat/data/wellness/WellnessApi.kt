package app.vaultchat.data.wellness

import app.vaultchat.data.auth.AuthorizedCaller
import app.vaultchat.data.network.ApiResult
import app.vaultchat.data.network.HttpJson
import app.vaultchat.domain.wellness.Dose
import app.vaultchat.domain.wellness.DoseStatus
import app.vaultchat.domain.wellness.Drink
import app.vaultchat.domain.wellness.Medicine
import app.vaultchat.domain.wellness.OwnWellness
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
data class MedicineDto(val id: String, val name: String, val dose: String = "", val times: List<Int>, val doses: List<DoseDto> = emptyList())

/** One person's reminders on one day (docs/14 §wellness, D-37): the user's own ([mine]) or a connected person's. */
@Serializable
data class PersonWellnessDto(
    val mine: Boolean,
    val username: String,
    val nickname: String? = null,
    val avatar: String? = null,
    val water: WaterDto,
    val medicines: List<MedicineDto> = emptyList(),
) {
    val name: String get() = nickname?.takeIf { it.isNotBlank() } ?: username

    fun toOwn(day: String) = OwnWellness(
        plan = WaterPlan(water.enabled, water.goal, water.startMinute, water.endMinute, water.intervalMinutes),
        drinks = water.drinks.map { Drink(it.id, day) },
        medicines = medicines.map { Medicine(it.id, it.name, it.dose, it.times) },
        doses = medicines.flatMap { m -> m.doses.map { Dose(m.id, day, it.minute, if (it.status == "skipped") DoseStatus.SKIPPED else DoseStatus.TAKEN) } },
    )
}

@Serializable
data class WellnessDto(val people: List<PersonWellnessDto>)

@Serializable
private data class DayBody(val day: String)

@Serializable
private data class PlanBody(val enabled: Boolean, val goal: Int, val startMinute: Int, val endMinute: Int, val intervalMinutes: Int)

@Serializable
private data class MedicineBody(val name: String, val dose: String, val times: List<Int>)

@Serializable
private data class StatusBody(val status: String)

/** What the repository needs of the server (a test stands in for it). */
interface WellnessRemote {
    suspend fun load(day: String): ApiResult<WellnessDto>
    suspend fun send(change: WellnessChange): ApiResult<Unit>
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
            WellnessChange.Kind.DOSE -> {
                val path = "$ROOT/medicines/${c.id}/doses/${c.day}/${c.minute}"
                val status = c.status
                if (status == null) http.delete(path, token) else http.put(path, StatusBody(status.name.lowercase()), StatusBody.serializer(), null, token)
            }
        }
    }

    private companion object {
        const val ROOT = "api/v1/wellness"
    }
}
