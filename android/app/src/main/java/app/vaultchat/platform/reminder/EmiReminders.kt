package app.vaultchat.platform.reminder

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.vaultchat.MainActivity
import app.vaultchat.R
import app.vaultchat.VaultChatApplication
import app.vaultchat.data.finance.EmiStore
import app.vaultchat.data.finance.LoansRepository
import app.vaultchat.data.finance.SavedEmis
import app.vaultchat.domain.finance.EmiPlan
import app.vaultchat.domain.finance.EmiTimes
import app.vaultchat.domain.finance.Money
import app.vaultchat.platform.NotificationIds
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Reminds of an EMI the day before and on its day (D-42, owner 2026-12-23), from the phone's own copy, so also with the
 * app closed and without a network. A locked phone shows neither the loan's name nor the amount.
 */
class EmiReminders(context: Context, private val repository: LoansRepository) {
    private val context = context.applicationContext
    private val alarms = this.context.getSystemService(AlarmManager::class.java)
    private val manager = NotificationManagerCompat.from(this.context)

    init {
        this.context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, this.context.getString(R.string.channel_emi), NotificationManager.IMPORTANCE_HIGH),
        )
    }

    /** Sets the next reminder; replaces the one set before. */
    fun schedule() {
        val now = LocalDateTime.now()
        val plans = repository.reminders
        val what = PendingIntent.getBroadcast(context, REQUEST, Intent(context, EmiReceiver::class.java).setAction(ACTION), FLAGS)
        val at = EmiTimes.next(plans, now)
        if (at == null) {
            alarms.cancel(what)
        } else {
            val ms = at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, what) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, ms, what)
        }
        // Marked as paid: the reminder still showing has nothing more to say.
        if (EmiTimes.due(plans, now.toLocalDate()).isEmpty) manager.cancel(ID)
    }

    fun remind() {
        val today = LocalDate.now()
        val due = EmiTimes.due(repository.reminders, today)
        if (!due.isEmpty && mayNotify()) {
            repository.rung = today.toString()
            fun line(label: Int, emi: Pair<EmiPlan, Long>) = context.getString(label, emi.first.name, Money.text(emi.second))
            val lines = due.today.map { line(R.string.emi_line_today, it) } + due.tomorrow.map { line(R.string.emi_line_tomorrow, it) }
            val title = context.getString(if (due.tomorrow.isEmpty()) R.string.emi_today else if (due.today.isEmpty()) R.string.emi_tomorrow else R.string.emi_both)
            val open = PendingIntent.getActivity(
                context,
                REQUEST,
                Intent(context, MainActivity::class.java).putExtra(Reminders.EXTRA_SCREEN, SCREEN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                FLAGS,
            )
            fun base() = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_finance)
                .setContentTitle(title)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
            val n = base()
                .setContentText(lines.joinToString(" · "))
                .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(base().build())
                .setAutoCancel(true)
                .setContentIntent(open)
                .build()
            @Suppress("MissingPermission") // asked just above
            manager.notify(ID, n)
        }
        schedule()
    }

    /** After the phone was off: a reminder of today that could not come at its time comes now. */
    fun afterBoot() {
        val now = LocalDateTime.now()
        if (now.hour >= EmiTimes.HOUR && repository.rung != now.toLocalDate().toString()) remind() else schedule()
    }

    private fun mayNotify() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    companion object {
        /** In [Reminders.EXTRA_SCREEN]. */
        const val SCREEN = "emi"
        private const val ACTION = "app.vaultchat.reminder.EMI"
        private const val CHANNEL = "emi_reminders"
        private const val ID = NotificationIds.EMI
        private const val REQUEST = 3713
        private const val FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    }
}

class EmiReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val container = (context.applicationContext as VaultChatApplication).container
        // Signed out: an alarm set before does nothing.
        if (container.authRepository.currentUser() != null) container.emiReminders.remind()
    }
}

/** In the app's private storage, left out of backups like all app data. */
class PrefsEmiStore(context: Context) : EmiStore {
    private val prefs = context.applicationContext.getSharedPreferences("emis", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    override fun load(): SavedEmis? = try {
        prefs.getString(KEY, null)?.let { json.decodeFromString(SavedEmis.serializer(), it) }
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    override fun save(value: SavedEmis?) {
        val text = value?.let { json.encodeToString(SavedEmis.serializer(), it) }
        prefs.edit().apply { if (text == null) remove(KEY) else putString(KEY, text) }.apply()
    }

    private companion object {
        const val KEY = "saved"
    }
}
