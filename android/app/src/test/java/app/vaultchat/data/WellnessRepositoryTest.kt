package app.vaultchat.data

import app.vaultchat.data.network.ApiResult
import app.vaultchat.data.wellness.AlarmDto
import app.vaultchat.data.wellness.DrinkDto
import app.vaultchat.data.wellness.GivenWaterDto
import app.vaultchat.data.wellness.GiverDto
import app.vaultchat.data.wellness.MedicineDto
import app.vaultchat.data.wellness.PersonWellnessDto
import app.vaultchat.data.wellness.SavedWellness
import app.vaultchat.data.wellness.WaterDto
import app.vaultchat.data.wellness.WellnessDto
import app.vaultchat.data.wellness.WellnessRemote
import app.vaultchat.data.wellness.WellnessRepository
import app.vaultchat.data.wellness.WellnessStore
import app.vaultchat.domain.wellness.ClockAlarm
import app.vaultchat.domain.wellness.DoseStatus
import app.vaultchat.domain.wellness.GivenWater
import app.vaultchat.domain.wellness.Giver
import app.vaultchat.domain.wellness.Medicine
import app.vaultchat.domain.wellness.OwnWellness
import app.vaultchat.domain.wellness.WaterPlan
import app.vaultchat.domain.wellness.WellnessChange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The reminders work without a network and reach the server later, in order and once (D-37). */
class WellnessRepositoryTest {
    private val day = LocalDate.of(2026, 12, 22)

    /** Keeps what it is sent like the server does. */
    private class FakeServer : WellnessRemote {
        var up = true
        var old = false
        var knowsAlarms = true
        var own = OwnWellness()
        var refuse: (WellnessChange) -> Boolean = { false }
        val got = mutableListOf<WellnessChange.Kind>()
        var knowsGiving = true
        val sentFor = mutableListOf<Pair<String, WellnessChange>>()
        override suspend fun sendFor(username: String, change: WellnessChange): ApiResult<Unit> {
            if (!up) return ApiResult.NetworkError
            sentFor += username to change
            return ApiResult.Ok(Unit)
        }
        override suspend fun load(day: String): ApiResult<WellnessDto> {
            if (!up) return ApiResult.NetworkError
            if (old) return ApiResult.HttpError(404, "NOT_FOUND", null)
            val p = own.plan
            val meds = own.medicines.map { m -> MedicineDto(m.id, m.name, m.dose, m.times, own.doses.filter { it.medicineId == m.id && it.day == day }.map { app.vaultchat.data.wellness.DoseDto(it.minute, it.status.name.lowercase(), "") }, m.by?.let { GiverDto(it.username, it.name) }) }
            val water = WaterDto(p.enabled, p.goal, p.startMinute, p.endMinute, p.intervalMinutes, own.drinks.filter { it.day == day }.map { DrinkDto(it.id, "") })
            val alarms = if (!knowsAlarms) null else own.alarms.map { AlarmDto(it.id, it.minute, it.days, it.label, it.enabled, it.sound.name.lowercase(), it.task.name.lowercase(), it.snoozeMinutes) }
            val given = if (!knowsGiving) null else own.givenWater.map { GivenWaterDto(it.plan.goal, it.plan.startMinute, it.plan.endMinute, it.plan.intervalMinutes, GiverDto(it.by.username, it.by.name)) }
            return ApiResult.Ok(WellnessDto(listOf(PersonWellnessDto(true, "me", water = water, medicines = meds, alarms = alarms, givenWater = given), PersonWellnessDto(false, "you", water = water))))
        }
        override suspend fun send(change: WellnessChange): ApiResult<Unit> {
            if (!up) return ApiResult.NetworkError
            if (old || refuse(change) || (change.aboutAlarm && !knowsAlarms)) return ApiResult.HttpError(404, "NOT_FOUND", null)
            got += change.kind
            own = change.applyTo(own)
            return ApiResult.Ok(Unit)
        }
    }

    private class MemoryStore : WellnessStore {
        var text: String? = null
        override fun load() = text?.let { Json.decodeFromString(SavedWellness.serializer(), it) }
        override fun save(value: SavedWellness?) {
            text = value?.let { Json.encodeToString(SavedWellness.serializer(), it) }
        }
    }

    private val server = FakeServer()
    private val store = MemoryStore()
    private var user: String? = "u1"
    private fun repo() = WellnessRepository(server, store, CoroutineScope(Dispatchers.Unconfined), { user }, { day })

    @Test
    fun `changes made offline show at once, survive a restart and are sent in order`() = runBlocking {
        server.up = false
        val first = repo()
        first.setPlan(WaterPlan(enabled = true, goal = 5))
        first.drink()
        first.drink()
        first.undoDrink()
        first.saveMedicine(null, " Iron ", "1 tablet", listOf(1200, 540, 540))
        val id = first.state.value.own.medicines.single().id
        first.setDoses(listOf(id), day, 540, DoseStatus.TAKEN)
        assertTrue(first.state.value.offline)
        assertEquals(1, first.state.value.own.drinksOn(day))
        assertEquals(listOf(540, 1200), first.state.value.own.medicines.single().times)

        val again = repo()
        assertEquals(first.state.value.own, again.state.value.own)
        server.up = true
        again.sync()
        assertEquals(listOf("PLAN", "DRINK", "DRINK", "UNDO_DRINK", "MEDICINE", "DOSE"), server.got.map { it.name })
        assertEquals(again.state.value.own, server.own)
        assertEquals(listOf("you"), again.state.value.people.map { it.name })
        again.sync()
        assertEquals(6, server.got.size)
        assertEquals(server.own, repo().state.value.own)
    }

    @Test
    fun `a refused change does not block the others, and an older server loses nothing`() = runBlocking {
        server.old = true
        val r = repo()
        r.saveMedicine(null, "Iron", "", listOf(540))
        r.drink()
        assertEquals(1, r.state.value.own.medicines.size)
        server.old = false
        server.refuse = { it.kind == WellnessChange.Kind.MEDICINE }
        r.sync()
        assertEquals(listOf(WellnessChange.Kind.DRINK), server.got)
        assertTrue(r.state.value.own.medicines.isEmpty())
        assertEquals(1, r.state.value.own.drinksOn(day))
    }

    @Test
    fun `clock alarms wait for a server that knows them, without holding up the rest`() = runBlocking {
        server.knowsAlarms = false
        val r = repo()
        r.saveAlarm(ClockAlarm("", 390, ClockAlarm.WEEKDAYS, " Gym "))
        r.drink()
        r.sync()
        assertEquals(listOf(WellnessChange.Kind.DRINK), server.got)
        assertEquals("Gym", r.state.value.own.alarms.single().label)
        server.knowsAlarms = true
        val again = repo()
        again.sync()
        assertEquals(listOf(WellnessChange.Kind.DRINK, WellnessChange.Kind.ALARM), server.got)
        assertEquals(server.own.alarms, again.state.value.own.alarms)
        again.removeAlarm(server.own.alarms.single().id)
        assertTrue(server.own.alarms.isEmpty())
    }

    @Test
    fun `another user on the phone starts empty, and signing out keeps nothing`() = runBlocking {
        var alarmsSet = 0
        val r = repo().also { it.onOwnChanged = { alarmsSet++ } }
        r.drink()
        assertEquals(1, alarmsSet)
        user = "u2"
        assertEquals(OwnWellness(), repo().state.value.own)
        user = "u1"
        r.clear()
        assertEquals(null, store.text)
        assertEquals(OwnWellness(), r.state.value.own)
        assertEquals(2, alarmsSet)
    }

    @Test
    fun `reminders set by someone else are kept, announced once and can be refused offline`() = runBlocking {
        var news = 0
        val priya = Giver("priya", "Priya")
        val r = repo().also { it.onGiven = { news++ } }
        server.own = OwnWellness(medicines = listOf(Medicine("m0", "Zinc", "", listOf(500), priya)))
        r.sync()
        assertEquals("what was there at the first look is no news", 0, news)
        assertTrue(r.state.value.canGive)
        server.own = server.own.copy(
            medicines = server.own.medicines + Medicine("m1", "Iron", "1 tablet", listOf(540), priya),
            givenWater = listOf(GivenWater(priya, WaterPlan(true, 6, 600, 1200, 60))),
        )
        r.sync()
        r.sync()
        assertEquals(1, news)
        assertEquals(server.own, repo().state.value.own)

        server.up = false
        r.refuseWaterFrom("priya")
        r.removeMedicine("m1")
        assertTrue(r.state.value.own.givenWater.isEmpty())
        server.up = true
        r.sync()
        assertEquals(listOf(WellnessChange.Kind.REMOVE_GIVEN_WATER, WellnessChange.Kind.REMOVE_MEDICINE), server.got)
        assertEquals(listOf("m0"), server.own.medicines.map { it.id })
    }

    @Test
    fun `a reminder for someone else goes to them at once or not at all, and never among the user's own`() = runBlocking {
        val r = repo()
        assertTrue(r.saveMedicineFor("priya", null, " Iron ", "", listOf(540)))
        assertTrue(r.setWaterFor("priya", WaterPlan(true, 6)))
        assertTrue(!r.saveMedicineFor("priya", null, " ", "", listOf(540)))
        server.up = false
        assertTrue(!r.setWaterFor("priya", WaterPlan(true, 9)))
        server.up = true
        r.sync()
        assertEquals(listOf("priya", "priya"), server.sentFor.map { it.first })
        assertEquals("Iron", server.sentFor.first().second.medicine?.name)
        assertTrue(server.got.isEmpty())
        assertEquals(OwnWellness(), r.state.value.own)
        server.knowsGiving = false
        r.sync()
        assertTrue("an older server is not asked", !r.state.value.canGive)
    }
}
