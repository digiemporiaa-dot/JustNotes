package app.vaultchat

import app.vaultchat.data.profile.ProfileApi
import app.vaultchat.data.JsonFile
import app.vaultchat.data.notes.NotesApi
import app.vaultchat.data.notes.NotesRepository
import app.vaultchat.data.notes.SavedDrafts
import app.vaultchat.data.notes.SavedNotes
import android.content.Context
import android.os.Build
import app.vaultchat.data.auth.AuthApi
import app.vaultchat.data.auth.AuthorizedCaller
import app.vaultchat.data.call.RemoteCallRepository
import app.vaultchat.data.chat.RemoteChatRepository
import app.vaultchat.data.realtime.RealtimeClient
import app.vaultchat.domain.call.SystemCalls
import app.vaultchat.platform.call.TelecomSystemCalls
import app.vaultchat.domain.chat.ChatRepository
import app.vaultchat.domain.chat.PendingLeaveStore
import app.vaultchat.platform.chat.PrefsPendingLeaveStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import app.vaultchat.data.push.PushTokenApi
import app.vaultchat.data.app.AppVersionApi
import app.vaultchat.data.snap.RemoteSnapRepository
import app.vaultchat.domain.snap.SnapRepository
import app.vaultchat.ui.call.CallSession
import app.vaultchat.data.app.ApkDownloader
import app.vaultchat.platform.update.AppUpdater
import kotlinx.coroutines.flow.MutableStateFlow
import app.vaultchat.data.connection.ConnectionApi
import app.vaultchat.domain.call.CallRepository
import app.vaultchat.data.connection.RemoteConnectionRepository
import app.vaultchat.domain.connection.ConnectionRepository
import app.vaultchat.data.auth.DeviceDto
import app.vaultchat.data.auth.RemoteAuthRepository
import app.vaultchat.data.network.ApiClient
import app.vaultchat.data.network.HttpJson
import app.vaultchat.domain.auth.AuthRepository
import app.vaultchat.platform.KeystoreTokenStore
import app.vaultchat.ui.permissions.PermissionPreferences
import app.vaultchat.data.location.LocationApi
import app.vaultchat.platform.location.LocationSharing
import app.vaultchat.data.game.GameApi

/** Manual dependency container. Small enough that a DI framework would add more than it saves. */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    /** Set when the server says this build is too old (426); the app then shows only the update screen. */
    val upgradeRequired = MutableStateFlow(false)

    private val http = ApiClient.defaultHttpClient(BuildConfig.VERSION_CODE) { upgradeRequired.value = true }

    val apiClient = ApiClient(BuildConfig.API_BASE_URL, http)

    private val httpJson = HttpJson(BuildConfig.API_BASE_URL, http)
    private val authApi = AuthApi(httpJson)
    private val tokenStore = KeystoreTokenStore(appContext)

    /** One caller for all repositories, so token refreshes are serialised app-wide. */
    private val caller = AuthorizedCaller(authApi, tokenStore)

    val authRepository: AuthRepository = RemoteAuthRepository(
        api = authApi,
        store = tokenStore,
        device = DeviceDto(model = Build.MODEL.take(64), appVersionCode = BuildConfig.VERSION_CODE),
        caller = caller,
    )

    val connectionRepository: ConnectionRepository = RemoteConnectionRepository(ConnectionApi(httpJson), caller)

    val callRepository: CallRepository = RemoteCallRepository(httpJson, caller)

    val pushTokenApi = PushTokenApi(httpJson, caller)

    val appVersionApi = AppVersionApi(httpJson)

    val chatRepository: ChatRepository = RemoteChatRepository(httpJson, caller)

    /** Snaps (D-27). */
    val snapRepository: SnapRepository = RemoteSnapRepository(BuildConfig.API_BASE_URL, http, caller)

    /** Party/Date/Gift buckets after Arrow Duel (D-34). */
    val treatApi = app.vaultchat.data.treat.TreatApi(BuildConfig.API_BASE_URL, http, caller)

    /** Live change signals; run by the navigation host while signed in and in front. */
    val realtime = RealtimeClient(BuildConfig.API_BASE_URL, http, caller)

    val pendingLeaves: PendingLeaveStore = PrefsPendingLeaveStore(appContext)

    /** For work that must finish after a screen closes (e.g. the chat exit request). */
    val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Location sharing with the administrator (D-06); the app is used only while it is on. */
    val locationApi = LocationApi(httpJson, caller)

    /** The notes, kept on the phone first and sent when the server can be reached. */
    val notes = NotesRepository(
        NotesApi(httpJson, caller),
        JsonFile(java.io.File(appContext.filesDir, "notes.json"), SavedNotes.serializer()),
        JsonFile(java.io.File(appContext.filesDir, "note-drafts.json"), SavedDrafts.serializer()),
        applicationScope,
        disk = Dispatchers.IO.limitedParallelism(1),
        userId = { authRepository.currentUser()?.id },
    )
    val profileApi = ProfileApi(httpJson, caller)

    /** Monthly finance (D-39). An AI answer can take the server up to five minutes (the local AI, D-43). */
    private val slowJson = HttpJson(BuildConfig.API_BASE_URL, http.newBuilder().readTimeout(300, java.util.concurrent.TimeUnit.SECONDS).callTimeout(310, java.util.concurrent.TimeUnit.SECONDS).build())
    val financeApi = app.vaultchat.data.finance.FinanceApi(httpJson, slowJson, caller)

    /** Loans and EMIs (D-42), and the reminders of them. */
    val loans = app.vaultchat.data.finance.LoansRepository(
        app.vaultchat.data.finance.LoansApi(httpJson, slowJson, caller),
        app.vaultchat.platform.reminder.PrefsEmiStore(appContext),
        userId = { authRepository.currentUser()?.id },
    )
    val emiReminders = app.vaultchat.platform.reminder.EmiReminders(appContext, loans)

    /** Arrow Duel (D-33): live games, held only in the server's memory. */
    val gameApi = GameApi(httpJson, caller)

    /**
     * The temporary password typed at sign-in after an admin reset, held in memory only until the forced password
     * change reads it (owner 2026-11-23: do not ask for it twice).
     */
    @Volatile
    var temporaryPassword: String? = null
    val locationSharing = LocationSharing(appContext, locationApi, applicationScope) { authRepository.currentUser()?.id }

    /** In-app updates (Home shows the Update button after sign-in). */
    val appUpdater = AppUpdater(appContext, appVersionApi, ApkDownloader(BuildConfig.API_BASE_URL, http, caller), applicationScope)

    /** Set when the user taps an incoming-call notification; the navigation host consumes it. */
    val pendingIncomingCallId = MutableStateFlow<String?>(null)

    /** Set true when a call rings while the app is open; MainActivity then turns the screen on. */
    val wakeForCall = MutableStateFlow(false)

    /** The call in progress, if any. It outlives the call screen so the call can be minimised. */
    val activeCall = MutableStateFlow<CallSession?>(null)

    /** The small call window was enlarged: the call screen is opened, also when the call was small inside the app. */
    val reopenCall = MutableStateFlow(false)

    /** A call that ended while the app was away is only forgotten when the app is opened, so its phase counts. */
    private fun callRunning() = activeCall.value?.let { it.controller.state.value.phase != app.vaultchat.domain.call.CallPhase.ENDED } == true

    /** Ends [session] and forgets it (the call screen was closed for good, or the call ended while minimised). */
    fun endCall(session: CallSession) {
        session.dispose()
        if (activeCall.value === session) activeCall.value = null
    }

    /** Daily water and medicine reminders (D-37): the data, and the alarms that ring them. */
    val wellness = app.vaultchat.data.wellness.WellnessRepository(
        app.vaultchat.data.wellness.WellnessApi(httpJson, caller),
        app.vaultchat.platform.reminder.PrefsWellnessStore(appContext),
        applicationScope,
        userId = { authRepository.currentUser()?.id },
    )
    val reminders = app.vaultchat.platform.reminder.Reminders(appContext, wellness, inCall = ::callRunning)

    /** Rings the clock alarms (D-38). */
    val clock = app.vaultchat.platform.clock.ClockAlarms(appContext, wellness, inCall = ::callRunning)

    init {
        wellness.onOwnChanged = {
            reminders.schedule()
            clock.schedule()
        }
        wellness.onGiven = reminders::given
        loans.onChanged = emiReminders::schedule
    }

    /** The reminder screen a tapped notification asked for ([app.vaultchat.platform.reminder.Reminders.EXTRA_SCREEN]). */
    val pendingReminder = MutableStateFlow<String?>(null)

    val permissionPreferences = PermissionPreferences(appContext)

    /** The chats lock (D-36, owner 2026-12-21): the passcode kept on this phone, and whether the chats are open now. */
    val passcodeLock = app.vaultchat.domain.lock.PasscodeLock(
        app.vaultchat.platform.lock.PrefsPasscodeStore(appContext),
        app.vaultchat.platform.lock.KeystorePasscodeHasher(),
        System::currentTimeMillis,
    ) { n -> ByteArray(n).also { java.security.SecureRandom().nextBytes(it) } }
    val chatLock = app.vaultchat.domain.lock.ChatLockSession()

    /** Android's call framework for calls; null unless the build enables it (docs/08-calling.md §10). */
    val systemCalls: SystemCalls? = if (BuildConfig.SYSTEM_CALLS) TelecomSystemCalls(appContext) else null
}
