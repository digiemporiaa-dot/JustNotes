package app.vaultchat.platform.reminder

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.vaultchat.MainActivity
import app.vaultchat.R
import app.vaultchat.VaultChatApplication
import app.vaultchat.data.wellness.WellnessRepository
import app.vaultchat.domain.wellness.DoseStatus
import app.vaultchat.domain.wellness.DoseTime
import app.vaultchat.domain.wellness.Medicine
import app.vaultchat.domain.wellness.ReminderTimes
import app.vaultchat.domain.wellness.WaterPlan
import app.vaultchat.platform.NotificationIds
import app.vaultchat.platform.push.Push
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Rings the water and medicine reminders (D-37, owner 2026-12-22) with Android's alarms, so they come with the app closed
 * and without a network. Both like an alarm clock (owner 2026-12-23): [SpokenReminderService] says whose time it is at full
 * volume over a full screen until it is answered. Medicine left alone stops after [RING_MS] and is said again [AGAIN_MS]
 * after it began, [MAX_RINGS] times in all; water left alone stops after [WATER_MS] and stays as an ordinary notification.
 * Nothing is said during a call: water is then the ordinary notification and medicine sounds once.
 */
class Reminders(context: Context, private val repository: WellnessRepository, private val inCall: () -> Boolean) {
    private val context = context.applicationContext
    private val alarms = this.context.getSystemService(AlarmManager::class.java)
    private val manager = NotificationManagerCompat.from(this.context)

    private val _ringing = MutableStateFlow<DoseTime?>(null)

    /** The dose time ringing now; the alarm screen closes when it is answered (there, or on the notification). */
    val ringing: StateFlow<DoseTime?> = _ringing.asStateFlow()

    private val _waterRinging = MutableStateFlow(false)

    /** Water is being announced now; its screen closes when it is answered. */
    val waterRinging: StateFlow<Boolean> = _waterRinging.asStateFlow()

    /** Glasses drunk when the water reminder began. */
    @Volatile private var drunkBefore = 0

    /** What [SpokenReminderService] says now; null ends it. */
    @Volatile internal var speaking: SpokenReminder? = null
        private set

    init {
        val system = this.context.getSystemService(NotificationManager::class.java)
        // A notification goes on ringing when Android stops the app: this run takes it over, so it can still be ended.
        _ringing.value = runCatching { system.activeNotifications.firstOrNull { it.id == ID_MEDICINE }?.notification?.extras }.getOrNull()
            ?.let { Intent().putExtras(it).dose() }
        // The app was stopped in the middle of a reminder that is over now.
        if (_ringing.value == null) FullAlarmVolume.putBack(this.context)
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_WATER, this.context.getString(R.string.channel_water), NotificationManager.IMPORTANCE_DEFAULT),
        )
        // Without a sound of its own: the voice is the sound.
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_SPOKEN, this.context.getString(R.string.channel_spoken), NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 700, 500, 700, 1100)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
        system.createNotificationChannel(
            NotificationChannel(CHANNEL_MEDICINE, this.context.getString(R.string.channel_medicine), NotificationManager.IMPORTANCE_HIGH).apply {
                val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                setSound(sound, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 700, 500, 700, 1100)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            },
        )
    }

    /** Sets the next water and the next medicine alarm from what is planned now; replaces those set before. */
    fun schedule() {
        val own = repository.state.value.own
        val now = LocalDateTime.now()
        val water = pending(intent(ACTION_WATER), REQUEST_WATER)
        when (val at = ReminderTimes.nextWater(own, now)) {
            null -> alarms.cancel(water)
            else -> set(at, water, clock = false)
        }
        val dose = ReminderTimes.nextDose(own, now)
        if (dose == null) {
            alarms.cancel(pending(intent(ACTION_MEDICINE), REQUEST_MEDICINE))
        } else {
            set(dose.at, pending(medicineIntent(dose, 1), REQUEST_MEDICINE), clock = true)
        }
        // Answered in the app while it rings: stop.
        _ringing.value?.let { if (own.due(it.day, it.minute).isEmpty()) quiet() }
        val drunk = own.drinksOn(now.toLocalDate())
        if (_waterRinging.value && (drunk > drunkBefore || drunk >= own.waterGoal)) quietWater()
        if (drunk >= own.waterGoal) manager.cancel(ID_WATER)
    }

    private fun set(at: LocalDateTime, what: PendingIntent, clock: Boolean) {
        val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()
        when {
            !exact -> alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, what)
            // Android shows the next alarm on the lock screen and never delays an alarm clock.
            clock -> alarms.setAlarmClock(AlarmManager.AlarmClockInfo(ms, open(SCREEN_MEDICINE)), what)
            else -> alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, what)
        }
    }

    // ---- Water -----------------------------------------------------------------------------------------------------

    fun remindWater() {
        val own = repository.state.value.own
        val count = own.drinksOn(LocalDate.now())
        val plan = ReminderTimes.waterDue(own, LocalDateTime.now())
        if (plan != null && mayNotify()) {
            when {
                // One voice at a time, medicine first.
                _ringing.value != null -> waterAgain(WAIT_MS)
                inCall() || !announceWater(count, plan.goal) -> notify(ID_WATER, waterNotification(count, plan, silent = false))
            }
        }
        schedule()
    }

    private fun waterNotification(count: Int, plan: WaterPlan, silent: Boolean) = NotificationCompat.Builder(context, CHANNEL_WATER)
        .setSmallIcon(R.drawable.ic_water)
        .setContentTitle(context.getString(R.string.water_reminder_title))
        .setContentText(context.getString(R.string.water_count, count, plan.goal))
        .setCategory(NotificationCompat.CATEGORY_REMINDER)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setAutoCancel(true)
        .setSilent(silent)
        .setTimeoutAfter(plan.intervalMinutes * 60_000L)
        .setContentIntent(open(SCREEN_WATER))
        .addAction(0, context.getString(R.string.water_drank), pending(intent(ACTION_DRANK), REQUEST_DRANK))
        .build()

    /** False when Android did not let it begin. */
    private fun announceWater(count: Int, goal: Int): Boolean {
        val screen = Intent(context, WaterAlarmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        val full = PendingIntent.getActivity(context, REQUEST_WATER_SCREEN, screen, FLAGS)
        val n = spokenBuilder(full)
            .setSmallIcon(R.drawable.ic_water)
            .setContentTitle(context.getString(R.string.water_reminder_title))
            .setContentText(context.getString(R.string.water_count, count, goal))
            .setDeleteIntent(pending(intent(ACTION_WATER_SILENCED), REQUEST_WATER_DELETED))
            .addAction(0, context.getString(R.string.medicine_later), pending(intent(ACTION_WATER_LATER), REQUEST_WATER_LATER))
            .addAction(0, context.getString(R.string.water_drank), pending(intent(ACTION_DRANK), REQUEST_DRANK))
            .build()
        drunkBefore = count
        _waterRinging.value = true
        if (!speak(SpokenReminder(SpokenKind.WATER, ID_WATER_ALARM, n, WATER_MS))) {
            _waterRinging.value = false
            return false
        }
        manager.cancel(ID_WATER)
        if (Push.canOpenOverOtherApps(context)) runCatching { context.startActivity(screen) }
        return true
    }

    private fun waterAgain(inMs: Long) =
        set(LocalDateTime.now().plusNanos(inMs * 1_000_000), pending(intent(ACTION_WATER), REQUEST_WATER_AGAIN), clock = false)

    fun waterLater() {
        quietWater()
        waterAgain(LATER_MS)
    }

    /** Swiped away: quiet until the next reminder. */
    fun quietWater() {
        _waterRinging.value = false
        hush(SpokenKind.WATER)
    }

    // ---- The voice -------------------------------------------------------------------------------------------------

    private fun spokenBuilder(full: PendingIntent) = NotificationCompat.Builder(context, CHANNEL_SPOKEN)
        .setCategory(NotificationCompat.CATEGORY_ALARM)
        .setPriority(NotificationCompat.PRIORITY_MAX)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        .setOngoing(true)
        .setContentIntent(full)
        .setFullScreenIntent(full, true)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)

    private fun speak(what: SpokenReminder): Boolean {
        speaking = what
        val begun = runCatching { ContextCompat.startForegroundService(context, Intent(context, SpokenReminderService::class.java)) }.isSuccess
        if (!begun) speaking = null
        return begun
    }

    private fun hush(kind: SpokenKind) {
        if (speaking?.kind != kind) return
        speaking = null
        SpokenReminderService.stop()
    }

    /** Android did not let the voice begin (after a restart, for one): the reminder comes as a notification with a sound instead. */
    internal fun voiceRefused() {
        val kind = speaking?.kind
        speaking = null
        when (kind) {
            SpokenKind.MEDICINE -> {
                val dose = _ringing.value ?: return
                val due = repository.state.value.own.due(dose.day, dose.minute)
                if (due.isNotEmpty() && mayNotify()) soundMedicine(dose, due, once = false)
            }
            SpokenKind.WATER -> {
                _waterRinging.value = false
                val own = repository.state.value.own
                ReminderTimes.waterDue(own, LocalDateTime.now())?.let { if (mayNotify()) notify(ID_WATER, waterNotification(own.drinksOn(LocalDate.now()), it, silent = false)) }
            }
            null -> Unit
        }
    }

    /** Nobody answered in time. */
    internal fun spokenOut() {
        when (speaking?.kind) {
            SpokenKind.MEDICINE -> silenced()
            SpokenKind.WATER -> {
                quietWater()
                val own = repository.state.value.own
                ReminderTimes.waterDue(own, LocalDateTime.now())?.let { if (mayNotify()) notify(ID_WATER, waterNotification(own.drinksOn(LocalDate.now()), it, silent = true)) }
            }
            null -> SpokenReminderService.stop()
        }
    }

    /** Android wants a notification even from a service that finds nothing left to say. */
    internal fun nothing(): Notification = NotificationCompat.Builder(context, CHANNEL_WATER)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(context.getString(R.string.app_name))
        .setSilent(true)
        .build()

    /** Someone set a reminder for the user (D-40): said without who or what, as it may show on a locked phone. */
    fun given() {
        if (!mayNotify()) return
        val n = NotificationCompat.Builder(context, CHANNEL_WATER)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(context.getString(R.string.given_notification))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(open(if (repository.state.value.own.medicines.any { it.by != null }) SCREEN_MEDICINE else SCREEN_WATER))
            .build()
        notify(ID_GIVEN, n)
    }

    fun drank() {
        quietWater()
        alarms.cancel(pending(intent(ACTION_WATER), REQUEST_WATER_AGAIN))
        manager.cancel(ID_WATER)
        repository.drink()
    }

    // ---- Medicine --------------------------------------------------------------------------------------------------

    private fun medicineScreen(dose: DoseTime) = Intent(context, MedicineAlarmActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
        .putDose(dose)

    private fun medicineBuilder(dose: DoseTime, due: List<Medicine>) =
        spokenBuilder(PendingIntent.getActivity(context, REQUEST_ALARM_SCREEN, medicineScreen(dose), FLAGS))
            .setSmallIcon(R.drawable.ic_medicine)
            .setContentTitle(context.getString(R.string.medicine_reminder_title))
            .setContentText(due.joinToString(", ", transform = ::label))
            .setDeleteIntent(pending(intent(ACTION_SILENCED), REQUEST_DELETED))
            .addAction(0, context.getString(R.string.medicine_later), pending(answer(ACTION_LATER, dose), REQUEST_LATER))
            .addAction(0, context.getString(R.string.medicine_taken), pending(answer(ACTION_TAKEN, dose), REQUEST_TAKEN))

    /** Without the voice: the alarm sound, as loud as the voice (owner 2026-12-24) and repeated until it is answered, unless [once]. */
    private fun soundMedicine(dose: DoseTime, due: List<Medicine>, once: Boolean) {
        val n = medicineBuilder(dose, due).setChannelId(CHANNEL_MEDICINE).setTimeoutAfter(RING_MS)
            .addExtras(Bundle().apply { Intent().putDose(dose).extras?.let { putAll(it) } })
            .build()
        if (!once) {
            n.flags = n.flags or Notification.FLAG_INSISTENT
            FullAlarmVolume.raise(context)
        }
        notify(ID_MEDICINE, n)
    }

    /** [mayServe] false: Android does not allow the voice's service now, so it is not tried. */
    fun ring(dose: DoseTime, attempt: Int, mayServe: Boolean = true) {
        val due = repository.state.value.own.due(dose.day, dose.minute)
        if (due.isEmpty()) {
            schedule()
            return
        }
        if (mayNotify()) {
            if (_waterRinging.value) {
                quietWater()
                waterAgain(WAIT_MS)
            }
            _ringing.value = dose
            val calling = inCall()
            if (calling || !mayServe || !speak(SpokenReminder(SpokenKind.MEDICINE, ID_MEDICINE, medicineBuilder(dose, due).build(), RING_MS))) {
                // During a call it sounds once.
                soundMedicine(dose, due, once = calling)
            }
            // Android opens the full screen by itself only on a locked or dark phone (as for calls, see Push).
            if (Push.canOpenOverOtherApps(context)) runCatching { context.startActivity(medicineScreen(dose)) }
        }
        if (attempt < MAX_RINGS) ringAgain(dose, AGAIN_MS, attempt + 1)
        schedule()
    }

    private fun ringAgain(dose: DoseTime, inMs: Long, attempt: Int) {
        set(LocalDateTime.now().plusNanos(inMs * 1_000_000), pending(medicineIntent(dose, attempt).setAction(ACTION_AGAIN), REQUEST_AGAIN), clock = true)
    }

    fun answer(dose: DoseTime, status: DoseStatus) {
        quiet()
        repository.setDoses(repository.state.value.own.due(dose.day, dose.minute).map { it.id }, dose.day, dose.minute, status)
    }

    fun later(dose: DoseTime) {
        quiet()
        ringAgain(dose, LATER_MS, 1)
    }

    /** The alarm screen was opened, perhaps by a new run of the app: it stays while there is something to answer. */
    fun opened(dose: DoseTime) {
        if (repository.state.value.own.due(dose.day, dose.minute).isNotEmpty()) _ringing.value = dose
    }

    /** Swiped away, or [RING_MS] over: it is quiet now, and rings again at the time set when it began. */
    fun silenced() {
        _ringing.value = null
        hush(SpokenKind.MEDICINE)
        volumeBack()
    }

    /** After [soundMedicine]; the voice puts the volume back itself when it ends. */
    private fun volumeBack() {
        if (speaking == null) FullAlarmVolume.putBack(context)
    }

    private fun quiet() {
        alarms.cancel(pending(intent(ACTION_AGAIN), REQUEST_AGAIN))
        _ringing.value = null
        hush(SpokenKind.MEDICINE)
        manager.cancel(ID_MEDICINE)
        volumeBack()
    }

    /**
     * After the phone was off: a dose of the last hour that nobody answered rings now. From Android 15 a restarted phone
     * refuses the voice's service (type mediaPlayback) and closes the app for trying, so there the alarm sound rings.
     */
    fun afterBoot() {
        schedule()
        ReminderTimes.missedDose(repository.state.value.own, LocalDateTime.now())?.let { ring(it, 1, mayServe = Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) }
    }

    fun stopAll() {
        quiet()
        quietWater()
        alarms.cancel(pending(intent(ACTION_WATER), REQUEST_WATER_AGAIN))
        manager.cancel(ID_WATER)
        schedule()
    }

    // ---- Helpers ---------------------------------------------------------------------------------------------------

    private fun label(m: Medicine) = if (m.dose.isBlank()) m.name else "${m.name} (${m.dose})"

    private fun mayNotify() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    @Suppress("MissingPermission") // every caller asks mayNotify() first
    private fun notify(id: Int, n: Notification) = manager.notify(id, n)

    private fun intent(action: String) = Intent(context, ReminderReceiver::class.java).setAction(action)

    private fun medicineIntent(dose: DoseTime, attempt: Int) = intent(ACTION_MEDICINE).putDose(dose).putExtra(EXTRA_ATTEMPT, attempt)

    private fun answer(action: String, dose: DoseTime) = intent(action).putDose(dose)

    private fun pending(what: Intent, request: Int) = PendingIntent.getBroadcast(context, request, what, FLAGS)

    private fun open(screen: String) = PendingIntent.getActivity(
        context,
        if (screen == SCREEN_WATER) REQUEST_OPEN_WATER else REQUEST_OPEN_MEDICINE,
        Intent(context, MainActivity::class.java).putExtra(EXTRA_SCREEN, screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        FLAGS,
    )

    companion object {
        const val RING_MS = 5 * 60_000L
        const val AGAIN_MS = 10 * 60_000L
        const val LATER_MS = 10 * 60_000L
        const val MAX_RINGS = 3
        const val WATER_MS = 60_000L

        /** Until water is said when medicine is being said. */
        const val WAIT_MS = 2 * 60_000L

        /** On an intent for [MainActivity]: the reminder screen to open. */
        const val EXTRA_SCREEN = "open_reminder"
        const val SCREEN_WATER = "water"
        const val SCREEN_MEDICINE = "medicine"

        internal const val ACTION_WATER = "app.vaultchat.reminder.WATER"
        internal const val ACTION_DRANK = "app.vaultchat.reminder.DRANK"
        internal const val ACTION_WATER_LATER = "app.vaultchat.reminder.WATER_LATER"
        internal const val ACTION_WATER_SILENCED = "app.vaultchat.reminder.WATER_SILENCED"
        internal const val ACTION_MEDICINE = "app.vaultchat.reminder.MEDICINE"
        internal const val ACTION_AGAIN = "app.vaultchat.reminder.AGAIN"
        internal const val ACTION_TAKEN = "app.vaultchat.reminder.TAKEN"
        internal const val ACTION_LATER = "app.vaultchat.reminder.LATER"
        internal const val ACTION_SILENCED = "app.vaultchat.reminder.SILENCED"
        internal const val EXTRA_ATTEMPT = "attempt"
        private const val EXTRA_DAY = "day"
        private const val EXTRA_MINUTE = "minute"

        private const val CHANNEL_WATER = "water_reminders"
        private const val CHANNEL_MEDICINE = "medicine_alarms"
        private const val CHANNEL_SPOKEN = "spoken_reminders"
        private const val ID_WATER = NotificationIds.WATER
        private const val ID_MEDICINE = NotificationIds.MEDICINE
        private const val ID_GIVEN = NotificationIds.GIVEN
        private const val ID_WATER_ALARM = NotificationIds.WATER_ALARM
        internal const val ID_NOTHING = NotificationIds.NOTHING_TO_SAY
        private const val REQUEST_WATER = 1
        private const val REQUEST_DRANK = 2
        private const val REQUEST_MEDICINE = 3
        private const val REQUEST_AGAIN = 4
        private const val REQUEST_TAKEN = 5
        private const val REQUEST_LATER = 6
        private const val REQUEST_DELETED = 7
        private const val REQUEST_ALARM_SCREEN = 8
        private const val REQUEST_WATER_AGAIN = 9
        private const val REQUEST_WATER_LATER = 10
        private const val REQUEST_WATER_DELETED = 11
        private const val REQUEST_WATER_SCREEN = 12
        private const val REQUEST_OPEN_WATER = 3711
        private const val REQUEST_OPEN_MEDICINE = 3712
        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        fun Intent.putDose(dose: DoseTime): Intent = putExtra(EXTRA_DAY, dose.day.toString()).putExtra(EXTRA_MINUTE, dose.minute)

        fun Intent.dose(): DoseTime? {
            val day = getStringExtra(EXTRA_DAY)?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
            return getIntExtra(EXTRA_MINUTE, -1).takeIf { it in 0..1439 }?.let { DoseTime(day, it) }
        }
    }
}

/** The reminders' alarms and the buttons on their notifications. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as VaultChatApplication).container
        // Signed out: an alarm set before does nothing.
        if (container.authRepository.currentUser() == null) return
        val reminders = container.reminders
        val dose = with(Reminders) { intent.dose() }
        when (intent.action) {
            Reminders.ACTION_WATER -> reminders.remindWater()
            Reminders.ACTION_DRANK -> reminders.drank()
            Reminders.ACTION_WATER_LATER -> {
                reminders.waterLater()
                return
            }
            Reminders.ACTION_WATER_SILENCED -> {
                reminders.quietWater()
                return
            }
            Reminders.ACTION_MEDICINE, Reminders.ACTION_AGAIN -> if (dose != null) reminders.ring(dose, intent.getIntExtra(Reminders.EXTRA_ATTEMPT, 1))
            Reminders.ACTION_TAKEN -> if (dose != null) reminders.answer(dose, DoseStatus.TAKEN)
            Reminders.ACTION_LATER -> if (dose != null) reminders.later(dose)
            Reminders.ACTION_SILENCED -> {
                reminders.silenced()
                return
            }
            else -> return
        }
        // Keep the app alive a moment so what was pressed reaches the server; if not, it is sent when the app opens next.
        val done = goAsync()
        container.applicationScope.launch {
            withTimeoutOrNull(8_000) { container.wellness.sync() }
            done.finish()
        }
    }
}

/** Android forgets alarms when it restarts, and they move with the clock: set them again. */
class ReminderBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as VaultChatApplication).container
        if (container.authRepository.currentUser() == null) return
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED -> {
                container.reminders.afterBoot()
                container.clock.schedule()
                container.emiReminders.afterBoot()
            }
            Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> {
                container.reminders.schedule()
                container.clock.schedule()
                container.emiReminders.schedule()
            }
        }
    }
}
