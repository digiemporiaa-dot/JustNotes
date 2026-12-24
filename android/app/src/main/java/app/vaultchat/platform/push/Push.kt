package app.vaultchat.platform.push

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import app.vaultchat.BuildConfig
import app.vaultchat.MainActivity
import app.vaultchat.R
import app.vaultchat.VaultChatApplication
import app.vaultchat.data.push.PushTokenApi
import app.vaultchat.platform.NotificationIds
import app.vaultchat.platform.call.CallRinger
import app.vaultchat.platform.call.TalkPlayer
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

object Push {
    /**
     * D-24 as changed by the owner on 2026-11-12: an **incoming call** is announced by a notification, so
     * it rings with the app closed (needs Firebase; see android/README.md). Nothing else is.
     */
    const val CALL_NOTIFICATIONS = true

    /**
     * D-24 as changed by the owner on 2026-11-13: a new message is announced too, as "New message" only
     * (no sender, no text). Not while the person is in that chat, and at most one a minute (server).
     */
    const val MESSAGE_NOTIFICATIONS = true

    /**
     * Vault is on screen (set by MainActivity). The app then notices the call itself, so the push shows no
     * notification on top of the call screen.
     */
    @Volatile
    var appInFront = false

    /**
     * The notes screens are shown (Just Notes, D-31). Nothing there shows new messages, so a new message is still
     * announced ("New notes added") while the app is open on the notes (owner 2026-11-23).
     */
    @Volatile
    var onNotesScreen = false

    /** Rings with the phone's ringtone. A new channel: Android never changes the sound of one that exists. */
    const val CHANNEL_CALLS = "calls_ringing"
    /** Android requires a notification for the call's foreground service; this channel keeps it minimised. */
    const val CHANNEL_ONGOING = "ongoing_call_quiet"
    const val CHANNEL_MESSAGES = "messages"
    /** Channels from earlier builds; removed so nothing is left in the phone's notification settings. */
    private val OLD_CHANNELS = listOf("ongoing_call", "calls")
    const val EXTRA_INCOMING_CALL_ID = "app.vaultchat.INCOMING_CALL_ID"
    private const val INCOMING_NOTIFICATION_ID = NotificationIds.INCOMING_CALL
    private const val MESSAGE_NOTIFICATION_ID = NotificationIds.MESSAGE

    /** True when the build carries Firebase identifiers (docs/10-notifications.md). */
    val configured: Boolean
        get() = BuildConfig.FCM_PROJECTID.isNotEmpty() && BuildConfig.FCM_APPID.isNotEmpty() &&
            BuildConfig.FCM_APIKEY.isNotEmpty() && BuildConfig.FCM_SENDERID.isNotEmpty()

    /** Called once from Application.onCreate. Without identifiers, push stays off. */
    fun init(context: Context) {
        createChannels(context)
        if (!configured || FirebaseApp.getApps(context).isNotEmpty()) return
        FirebaseApp.initializeApp(
            context,
            FirebaseOptions.Builder()
                .setProjectId(BuildConfig.FCM_PROJECTID)
                .setApplicationId(BuildConfig.FCM_APPID)
                .setApiKey(BuildConfig.FCM_APIKEY)
                .setGcmSenderId(BuildConfig.FCM_SENDERID)
                .build(),
        )
    }

    /** After sign-in: enable FCM (auto-init is off until then) and register the token. */
    suspend fun registerAfterLogin(api: PushTokenApi) {
        if (!configured) return
        if (!CALL_NOTIFICATIONS) {
            // A token from an earlier build is deleted, so the server's pushes go nowhere.
            forgetOnDevice()
            return
        }
        val messaging = FirebaseMessaging.getInstance()
        messaging.isAutoInitEnabled = true
        val token = suspendCancellableCoroutine<String?> { cont ->
            messaging.token.addOnCompleteListener { task -> cont.resume(if (task.isSuccessful) task.result else null) }
        } ?: return
        api.register(token)
    }

    /** On logout: the server forgets the token with the session; the device deletes it too. */
    fun forgetOnDevice() {
        if (!configured) return
        val messaging = FirebaseMessaging.getInstance()
        messaging.isAutoInitEnabled = false
        messaging.deleteToken()
    }

    private fun createChannels(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        OLD_CHANNELS.forEach(manager::deleteNotificationChannel)
        if (CALL_NOTIFICATIONS) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_CALLS, context.getString(R.string.channel_calls), NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(Settings.System.DEFAULT_RINGTONE_URI, CallRinger.ATTRIBUTES)
                    enableVibration(true)
                    vibrationPattern = CallRinger.PATTERN
                },
            )
        } else {
            manager.deleteNotificationChannel(CHANNEL_CALLS)
        }
        if (MESSAGE_NOTIFICATIONS) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_MESSAGES, context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_DEFAULT),
            )
        } else {
            manager.deleteNotificationChannel(CHANNEL_MESSAGES)
        }
        // Minimised: no sound, no status-bar icon, folded at the bottom of the shade.
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ONGOING, context.getString(R.string.channel_ongoing_call), NotificationManager.IMPORTANCE_MIN),
        )
    }

    /** "New notes added" only (owner 2026-11-23): no sender, no text, no preview (docs/07 §4, docs/10 §2). */
    fun showNewMessage(context: Context, textRes: Int = R.string.chat_new_message) {
        // Nothing while the chats are on screen: the chat list already shows the unread message. On the notes
        // screens nothing does, so it is announced there too.
        if (!MESSAGE_NOTIFICATIONS || (appInFront && !onNotesScreen)) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openPending = PendingIntent.getActivity(context, MESSAGE_NOTIFICATION_ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(context, CHANNEL_MESSAGES)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(context.getString(textRes))
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(openPending)
            .build()
        NotificationManagerCompat.from(context).notify(MESSAGE_NOTIFICATION_ID, notification)
    }

    fun cancelMessageNotification(context: Context) {
        NotificationManagerCompat.from(context).cancel(MESSAGE_NOTIFICATION_ID)
    }

    /**
     * Incoming-call notification. Generic text only: the push carries no name or content, and
     * nothing sensitive appears on the lock screen.
     */
    fun showIncomingCall(context: Context, callId: String) {
        if (!CALL_NOTIFICATIONS || appInFront) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val open = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_INCOMING_CALL_ID, callId)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openPending = PendingIntent.getActivity(context, callId.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val decline = Intent(context, DeclineCallReceiver::class.java).putExtra(EXTRA_INCOMING_CALL_ID, callId)
        val declinePending = PendingIntent.getBroadcast(context, callId.hashCode(), decline, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val caller = Person.Builder().setName(context.getString(R.string.call_incoming)).setImportant(true).build()

        val notification = NotificationCompat.Builder(context, CHANNEL_CALLS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(context.getString(R.string.call_incoming))
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(true)
            .setTimeoutAfter(60_000)
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller, declinePending, openPending))
            .setFullScreenIntent(openPending, true)
            .setContentIntent(openPending)
            .build()
        // Rings on, not just once, until it is answered, declined, over or a minute old.
        notification.flags = notification.flags or Notification.FLAG_INSISTENT
        // By call id, so the end of an older call cannot silence this one.
        NotificationManagerCompat.from(context).notify(callId, INCOMING_NOTIFICATION_ID, notification)
        // Owner request 2026-11-13: the call opens full screen, not as a small pop-up. Android shows the
        // full-screen notification only on a locked or dark phone; while the phone is in use it allows an
        // app to open its own screen only with "Display over other apps", so with that the call is opened
        // directly. Without it (or if the phone refuses) the notification above remains.
        if (canOpenOverOtherApps(context)) runCatching { context.startActivity(open) }
    }

    /** "Display over other apps" is granted (needed to open the call screen while the phone is in use). */
    fun canOpenOverOtherApps(context: Context): Boolean = Settings.canDrawOverlays(context)

    /** Android 14+ can withhold full-screen notifications from an app; true when Vault may use them. */
    fun canUseFullScreenCalls(context: Context): Boolean =
        Build.VERSION.SDK_INT < 34 || context.getSystemService(NotificationManager::class.java).canUseFullScreenIntent()

    /** Stops announcing call [callId], or every call when null (the call screen is open now). */
    fun cancelIncomingCall(context: Context, callId: String? = null) {
        val manager = NotificationManagerCompat.from(context)
        if (callId != null) return manager.cancel(callId, INCOMING_NOTIFICATION_ID)
        for (n in manager.activeNotifications) if (n.id == INCOMING_NOTIFICATION_ID) manager.cancel(n.tag, n.id)
    }
}

/** Receives FCM data messages: {t: "call" | "talk" | "call_end", id} {t: "msg"} and {t: "wellness"}. */
class VaultChatMessagingService : FirebaseMessagingService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onMessageReceived(message: RemoteMessage) {
        val id = message.data["id"]
        when (message.data["t"]) {
            "call" -> if (id != null) Push.showIncomingCall(applicationContext, id)
            // Walkie-talkie (D-26): played aloud at once, no notification to tap.
            "talk" -> if (id != null && container().authRepository.currentUser() != null) TalkPlayer.play(applicationContext, id)
            "call_end" -> Push.cancelIncomingCall(applicationContext, id)
            "msg" -> Push.showNewMessage(applicationContext)
            // A snap (D-27): "New snap", no sender or picture.
            "snap" -> Push.showNewMessage(applicationContext, R.string.snap_new_notification)
            // Someone set, changed or removed a reminder for this user (D-40): read it now, so it rings with the app closed.
            // This runs on Firebase's own thread, which may take some seconds.
            "wellness" -> container().let { c ->
                if (c.authRepository.currentUser() != null) runBlocking { withTimeoutOrNull(15_000) { c.wellness.sync() } }
            }
            "game" -> Push.showNewMessage(applicationContext, R.string.game_invite_notification)
        }
    }

    private fun container() = (application as VaultChatApplication).container

    override fun onNewToken(token: String) {
        val container = container()
        // Only a signed-in session can own a token; otherwise it is registered at next login.
        if (container.authRepository.currentUser() != null) {
            scope.launch { container.pushTokenApi.register(token) }
        }
    }
}

/** "Decline" on the incoming-call notification, without opening the app. */
class DeclineCallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(Push.EXTRA_INCOMING_CALL_ID) ?: return
        Push.cancelIncomingCall(context, id)
        val pending = goAsync()
        val container = (context.applicationContext as VaultChatApplication).container
        CoroutineScope(Dispatchers.IO).launch {
            try {
                container.callRepository.decline(id)
            } finally {
                pending.finish()
            }
        }
    }
}
