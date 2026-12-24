package app.vaultchat.platform.clock

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import app.vaultchat.MainActivity
import app.vaultchat.R
import app.vaultchat.VaultChatApplication
import app.vaultchat.data.wellness.WellnessRepository
import app.vaultchat.domain.wellness.ClockAlarm
import app.vaultchat.domain.wellness.ClockTimes
import app.vaultchat.platform.NotificationIds
import app.vaultchat.platform.push.Push
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDateTime
import java.time.ZoneId

/** The alarm ringing now. */
data class Ringing(
    val alarm: ClockAlarm,
    val snoozesLeft: Int,
    /** Tried out from the alarm's settings: it is not snoozed and nothing is remembered. */
    val trial: Boolean = false,
    val since: Long = System.currentTimeMillis(),
)

/**
 * Rings the clock alarms (D-38, owner 2026-12-22) with Android's alarm clock, with the app closed and without a network.
 * [ClockAlarmService] makes the sound, [ClockAlarmActivity] shows the sunrise; only the wake-up task stops it. Left alone it
 * goes quiet after [RING_MS] and snoozes by itself, as often as it may still be snoozed.
 */
class ClockAlarms(context: Context, private val repository: WellnessRepository, private val inCall: () -> Boolean) {
    private val context = context.applicationContext
    private val alarms = this.context.getSystemService(AlarmManager::class.java)
    private val _ringing = MutableStateFlow<Ringing?>(null)
    val ringing: StateFlow<Ringing?> = _ringing.asStateFlow()

    init {
        // The service plays the sound itself (rising slowly), so the notification is silent.
        this.context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, this.context.getString(R.string.channel_clock), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    /** Sets the next alarm from what is planned now; replaces the one set before. */
    fun schedule() {
        val next = ClockTimes.next(repository.state.value.own.alarms, LocalDateTime.now())
        if (next == null) {
            alarms.cancel(pending(intent(ACTION_RING), REQUEST_RING))
        } else {
            set(next.at, pending(intent(ACTION_RING).putExtra(EXTRA_ALARM, next.alarms.first().id), REQUEST_RING))
        }
    }

    private fun set(at: LocalDateTime, what: PendingIntent) {
        val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) {
            val open = Intent(context, MainActivity::class.java).putExtra(app.vaultchat.platform.reminder.Reminders.EXTRA_SCREEN, SCREEN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            alarms.setAlarmClock(AlarmManager.AlarmClockInfo(ms, PendingIntent.getActivity(context, REQUEST_OPEN, open, FLAGS)), what)
        } else {
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, what)
        }
    }

    /** An alarm's time has come ([snoozesLeft] null), or its snooze is over. */
    internal fun ring(alarmId: String, snoozesLeft: Int?) {
        val own = repository.state.value.own.alarms
        val alarm = own.firstOrNull { it.id == alarmId }
        if (alarm != null && (snoozesLeft != null || alarm.enabled) && _ringing.value == null) {
            start(Ringing(alarm, snoozesLeft ?: if (alarm.snoozeMinutes > 0) ClockAlarm.SNOOZES else 0))
        }
        // An alarm for one time is off once it has rung, and so are others set to the same minute.
        if (snoozesLeft == null && alarm != null) {
            own.filter { it.enabled && it.once && it.minute == alarm.minute }.forEach { repository.saveAlarm(it.copy(enabled = false)) }
        }
        schedule()
    }

    /** Rings [alarm] now, to see and hear it. */
    fun tryOut(alarm: ClockAlarm) {
        if (_ringing.value == null) start(Ringing(alarm, 0, trial = true))
    }

    private fun start(what: Ringing) {
        _ringing.value = what
        // Android lets an alarm clock start this service from the background.
        try {
            ContextCompat.startForegroundService(context, Intent(context, ClockAlarmService::class.java))
        } catch (e: IllegalStateException) {
            Log.w("ClockAlarms", "alarm service refused", e)
        }
        // Over other apps the full-screen notification stays small (see Push.showIncomingCall): open the screen directly.
        if (what.trial || Push.canOpenOverOtherApps(context)) runCatching { context.startActivity(screen()) }
    }

    internal val quietly: Boolean get() = inCall()

    fun snooze() {
        val r = _ringing.value ?: return
        stop()
        if (r.trial || r.snoozesLeft <= 0) return
        val again = intent(ACTION_AGAIN).putExtra(EXTRA_ALARM, r.alarm.id).putExtra(EXTRA_SNOOZES, r.snoozesLeft - 1)
        set(LocalDateTime.now().plusMinutes(r.alarm.snoozeMinutes.toLong()), pending(again, REQUEST_AGAIN))
    }

    /** The task is done: it is over for today. */
    fun awake() {
        stop()
        alarms.cancel(pending(intent(ACTION_AGAIN), REQUEST_AGAIN))
    }

    private fun stop() {
        _ringing.value = null
        context.stopService(Intent(context, ClockAlarmService::class.java))
    }

    /** Signed out: nothing rings any more. */
    fun stopAll() {
        awake()
        schedule()
    }

    internal fun screen() = Intent(context, ClockAlarmActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION)

    internal fun notification(r: Ringing?): Notification {
        val open = PendingIntent.getActivity(context, REQUEST_SCREEN, screen(), FLAGS)
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_alarm)
            .setContentTitle(r?.alarm?.label?.ifBlank { null } ?: context.getString(R.string.clock_ringing))
            .setContentText(context.getString(R.string.clock_ringing_hint))
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun intent(action: String) = Intent(context, ClockAlarmReceiver::class.java).setAction(action)

    private fun pending(what: Intent, request: Int) = PendingIntent.getBroadcast(context, request, what, FLAGS)

    companion object {
        const val RING_MS = 10 * 60_000L

        /** With Reminders.EXTRA_SCREEN: open the clock's screen. */
        const val SCREEN = "clock"
        internal const val NOTIFICATION = NotificationIds.CLOCK
        internal const val ACTION_RING = "app.vaultchat.clock.RING"
        internal const val ACTION_AGAIN = "app.vaultchat.clock.AGAIN"
        internal const val EXTRA_ALARM = "alarm"
        internal const val EXTRA_SNOOZES = "snoozes"
        private const val CHANNEL = "clock_alarms"
        private const val REQUEST_RING = 21
        private const val REQUEST_AGAIN = 22
        private const val REQUEST_SCREEN = 23
        private const val REQUEST_OPEN = 3811
        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    }
}

class ClockAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as VaultChatApplication).container
        if (container.authRepository.currentUser() == null) return
        val id = intent.getStringExtra(ClockAlarms.EXTRA_ALARM) ?: return
        when (intent.action) {
            ClockAlarms.ACTION_RING -> container.clock.ring(id, null)
            ClockAlarms.ACTION_AGAIN -> container.clock.ring(id, intent.getIntExtra(ClockAlarms.EXTRA_SNOOZES, 0))
        }
    }
}
