package app.vaultchat.domain.wellness

import kotlinx.serialization.Serializable
import java.time.DayOfWeek
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

@Serializable
enum class AlarmSound { NATURE, RINGTONE }

/** What the user must do to stop the alarm (owner 2026-12-22: "jagane wala task"). */
@Serializable
enum class WakeTask { SHAKE, SUMS }

/** A clock alarm (D-38). [days] has one bit for each weekday it rings, Monday 1 to Sunday 64; 0 rings once, then it is off. */
@Serializable
data class ClockAlarm(
    val id: String,
    val minute: Int,
    val days: Int = 0,
    val label: String = "",
    val enabled: Boolean = true,
    val sound: AlarmSound = AlarmSound.NATURE,
    val task: WakeTask = WakeTask.SHAKE,
    /** 0: no snooze. */
    val snoozeMinutes: Int = 10,
) {
    val once: Boolean get() = days == 0

    fun ringsOn(day: DayOfWeek): Boolean = days and bit(day) != 0

    /** When it rings next after [now], or null when it is off. */
    fun next(now: LocalDateTime): LocalDateTime? {
        if (!enabled) return null
        for (offset in 0L..7L) {
            val at = now.toLocalDate().plusDays(offset).atStartOfDay().plusMinutes(minute.toLong())
            if (at > now && (once || ringsOn(at.dayOfWeek))) return at
        }
        return null
    }

    companion object {
        const val LABEL_MAX = 40
        const val EVERY_DAY = 127
        const val WEEKDAYS = 31
        const val WEEKENDS = 96

        /** How often one ringing can be snoozed, so it does wake in the end. */
        const val SNOOZES = 3

        fun bit(day: DayOfWeek): Int = 1 shl (day.value - 1)
    }
}

/** The next time an alarm rings, with every alarm set to that minute. */
data class ClockTime(val at: LocalDateTime, val alarms: List<ClockAlarm>)

object ClockTimes {
    fun next(alarms: List<ClockAlarm>, now: LocalDateTime): ClockTime? {
        val times = alarms.mapNotNull { a -> a.next(now)?.let { it to a } }
        val first = times.minOfOrNull { it.first } ?: return null
        return ClockTime(first, times.filter { it.first == first }.map { it.second })
    }
}

/** Counts real shakes of the phone from its acceleration (m/s², gravity included): strong ones, not closer than [GAP_MS]. */
class ShakeCounter(val target: Int = 30) {
    var count = 0
        private set
    private var lastMs = Long.MIN_VALUE / 2
    private var armed = true

    val done: Boolean get() = count >= target
    val progress: Float get() = (count.toFloat() / target).coerceAtMost(1f)

    /** True when this reading completes one more shake. */
    fun feed(x: Float, y: Float, z: Float, atMs: Long): Boolean {
        val force = abs(sqrt(x * x + y * y + z * z) - GRAVITY)
        // It must ease off between two shakes, so one long push counts once.
        if (force < EASE) armed = true
        if (done || !armed || force < STRONG || atMs - lastMs < GAP_MS) return false
        armed = false
        lastMs = atMs
        count++
        return true
    }

    private companion object {
        const val GRAVITY = 9.81f
        const val STRONG = 8f
        const val EASE = 4f
        const val GAP_MS = 160L
    }
}

/** A sum to solve half asleep: not hard, but not by habit either. */
data class WakeSum(val text: String, val answer: Int) {
    companion object {
        /** How many must be right to stop the alarm. */
        const val NEEDED = 3

        fun make(random: Random = Random.Default): WakeSum = when (random.nextInt(3)) {
            0 -> (random.nextInt(12, 60) to random.nextInt(6, 40)).let { (a, b) -> WakeSum("$a + $b", a + b) }
            1 -> (random.nextInt(30, 90) to random.nextInt(6, 29)).let { (a, b) -> WakeSum("$a − $b", a - b) }
            else -> (random.nextInt(3, 10) to random.nextInt(4, 13)).let { (a, b) -> WakeSum("$a × $b", a * b) }
        }
    }
}
