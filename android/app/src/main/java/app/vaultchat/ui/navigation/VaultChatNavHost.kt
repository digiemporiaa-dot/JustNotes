package app.vaultchat.ui.navigation

import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavHostController
import androidx.navigation.NavBackStackEntry
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import app.vaultchat.AppContainer
import android.app.Application
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.Alignment
import app.vaultchat.ui.home.BottomTab
import app.vaultchat.ui.home.VaultBottomBar
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vaultchat.domain.call.CallResult
import app.vaultchat.platform.push.Push
import app.vaultchat.ui.lock.ChatLockScreen
import app.vaultchat.domain.realtime.RealtimeSignal
import app.vaultchat.platform.clock.ClockAlarms
import app.vaultchat.platform.reminder.EmiReminders
import app.vaultchat.platform.reminder.Reminders
import app.vaultchat.ui.finance.FinanceScreen
import app.vaultchat.ui.finance.FinanceViewModel
import app.vaultchat.ui.finance.LoansScreen
import app.vaultchat.ui.finance.LoansViewModel
import app.vaultchat.ui.wellness.ClockScreen
import app.vaultchat.ui.wellness.MedicineScreen
import app.vaultchat.ui.wellness.WaterScreen
import app.vaultchat.ui.wellness.WellnessCards
import app.vaultchat.data.network.ApiResult
import app.vaultchat.domain.connection.Connection
import app.vaultchat.platform.call.TalkPlayer
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.compose.currentBackStackEntryAsState
import app.vaultchat.domain.call.CallInfo
import app.vaultchat.domain.call.CallKind
import app.vaultchat.domain.call.CallPhase
import app.vaultchat.domain.call.CallStatus
import app.vaultchat.domain.chat.flushPendingLeave
import app.vaultchat.ui.about.UpgradeRequiredScreen
import app.vaultchat.ui.call.CallScreen
import app.vaultchat.ui.snap.SnapCameraScreen
import app.vaultchat.ui.map.MapScreen
import app.vaultchat.ui.snap.SnapViewerScreen
import app.vaultchat.domain.snap.SnapResult
import app.vaultchat.domain.connection.ConnResult
import app.vaultchat.domain.realtime.pollWithSignals
import app.vaultchat.ui.call.CallEntryGuard
import app.vaultchat.ui.call.CallSession
import app.vaultchat.ui.call.MiniCall
import app.vaultchat.ui.call.TalkDialog
import app.vaultchat.ui.chat.ChatScreen
import app.vaultchat.ui.game.GameInviteWatcher
import app.vaultchat.ui.game.arrow.ArrowGameScreen
import app.vaultchat.ui.game.arrow.ArrowGameViewModel
import app.vaultchat.ui.treat.TreatsScreen
import app.vaultchat.ui.treat.TreatsViewModel
import app.vaultchat.domain.game.GameKind
import app.vaultchat.domain.treat.TreatCounts
import app.vaultchat.domain.treat.TreatResult
import app.vaultchat.ui.game.GameScreen
import app.vaultchat.ui.game.GameViewModel
import app.vaultchat.ui.chat.ChatViewModel
import app.vaultchat.ui.call.IncomingCallWatcher
import app.vaultchat.ui.call.LockedPhoneCover
import app.vaultchat.ui.connect.InboxScreen
import app.vaultchat.ui.connect.InboxViewModel
import app.vaultchat.ui.connect.ScanQrScreen
import app.vaultchat.ui.connect.ScanQrViewModel
import app.vaultchat.ui.connect.ShowQrScreen
import app.vaultchat.ui.connect.ShowQrViewModel
import app.vaultchat.ui.home.HomeScreen
import app.vaultchat.ui.notes.NoteEditorScreen
import app.vaultchat.ui.notes.NoteEditorViewModel
import app.vaultchat.ui.notes.NotesScreen
import app.vaultchat.ui.notes.NotesViewModel
import app.vaultchat.ui.home.HomeViewModel
import app.vaultchat.ui.login.LoginOutcome
import app.vaultchat.ui.login.LoginScreen
import app.vaultchat.ui.login.LoginViewModel
import app.vaultchat.ui.password.ChangePasswordScreen
import app.vaultchat.ui.password.ChangePasswordViewModel
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import app.vaultchat.domain.location.LocationBlock
import app.vaultchat.ui.location.LocationRequiredScreen
import kotlinx.serialization.Serializable
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import app.vaultchat.ui.theme.Motion

@Serializable
data object LoginRoute

/** The chat list, with the Map and the camera behind it. Reached only by tapping the "Just Notes" title (D-31). */
@Serializable
data object HomeRoute

/** Just Notes: the screen the app opens on (D-31). */
@Serializable
data object NotesRoute

/** One note; [id] is null for a new one. */
@Serializable
data class NoteEditorRoute(val id: String? = null, val checklist: Boolean = false)

/** The two reminder modules (D-37), opened from the notes. */
@Serializable
data object WaterRoute

@Serializable
data object MedicineRoute

/** The clock alarms (D-38). */
@Serializable
data object ClockRoute

/** The month's finance (D-39). */
@Serializable
data object FinanceRoute

/** Loans, EMIs and the plan to be debt free (D-42). */
@Serializable
data object LoansRoute

@Serializable
data class ChangePasswordRoute(val forced: Boolean)

@Serializable
data object InboxRoute


@Serializable
data object ShowQrRoute

@Serializable
data object ScanQrRoute

@Serializable
data class ChatRoute(
    val conversationId: String,
    /** The name shown: the user's nickname for the person, else their username (D-32). */
    val peerUsername: String,
    val connectionId: String,
    val username: String = "",
    val nickname: String? = null,
    val peerAvatar: String? = null,
)

private fun Connection.chatRoute() = ChatRoute(conversationId, peerUsername, id, username, nickname, peerAvatar)

/** Taking a snap (D-27); opened by swiping right on the chat list, the recipients are picked at Send. */
@Serializable
data class SnapCameraRoute(
    /** Ticked in the "Send to…" list when the camera was opened from that person's row or chat. */
    val preselect: String? = null,
)

/** The Map tab: connected people's latest locations (D-06 as widened by the owner, 2026-11-19). */
@Serializable
data object MapRoute

/** Viewing waiting snaps, oldest first; [ids] is comma-separated. */
@Serializable
data class SnapViewerRoute(val ids: String)

/**
 * A game with the person on [connectionId] (D-33): [kind] "arrow" (Arrow Duel) or "jet" (Jet Duel); [invite] sends an
 * invite (from the chat menu), [accept] takes theirs (from the invite dialog).
 */
@Serializable
data class GameRoute(val connectionId: String, val peerUsername: String, val invite: Boolean, val accept: Boolean = false, val kind: String = "jet")

/** The Party/Date/Gift buckets with the person on [connectionId] (D-34). */
@Serializable
data class TreatsRoute(val connectionId: String, val peerUsername: String)

/** Outgoing: [connectionId] set, [callId] null. Incoming: [callId] set. */
@Serializable
data class CallRoute(
    val video: Boolean,
    val peerUsername: String,
    val connectionId: String? = null,
    val callId: String? = null,
)

/**
 * Camera, snaps and calls open full screen: they grow into place with a soft spring and fade in, and shrink
 * away (owner 2026-11-22: premium motion).
 */
private fun riseIn(): EnterTransition =
    fadeIn(tween(Motion.MEDIUM)) + scaleIn(spring(dampingRatio = 0.86f, stiffness = 320f), initialScale = 0.9f)

private fun sinkOut(): ExitTransition =
    fadeOut(tween(Motion.MEDIUM)) + scaleOut(spring(dampingRatio = 1f, stiffness = 420f), targetScale = 0.92f)

/** Map, Chat and Camera: the tabs of the bottom bar, left to right; null for any other screen. */
private fun tabIndex(entry: NavBackStackEntry): Int? {
    val route = entry.destination.route ?: return null
    return when {
        route.contains("MapRoute") -> 0
        route.contains("HomeRoute") -> 1
        route.contains("SnapCameraRoute") -> 2
        else -> null
    }
}

/** Entering a tab from another tab: from the side the tab sits on. Null (the usual motion) otherwise. */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.tabEnter(): EnterTransition? {
    val from = tabIndex(initialState) ?: return null
    val to = tabIndex(targetState) ?: return null
    return tabIn(fromLeft = to < from)
}

private fun AnimatedContentTransitionScope<NavBackStackEntry>.tabExit(): ExitTransition? {
    val from = tabIndex(initialState) ?: return null
    val to = tabIndex(targetState) ?: return null
    return tabOut(toLeft = to > from)
}

/** The screens before the chats lock: the notes and the water and medicine reminders. */
private val NotesRoutes = listOf("NotesRoute", "NoteEditorRoute", "WaterRoute", "MedicineRoute", "ClockRoute", "FinanceRoute", "LoansRoute")

/** The screens behind the chats lock (D-36): the chats and all reached from them, not a call or a game in progress. */
private val LockedRoutes = listOf(
    "HomeRoute", "ChatRoute", "MapRoute", "InboxRoute", "ShowQrRoute", "ScanQrRoute", "SnapCameraRoute", "SnapViewerRoute", "TreatsRoute",
)

/** Opens a tab straight above Chat, so Back (or the Chat tab) always returns to the chat list. */
private fun NavHostController.openTab(route: Any) {
    navigate(route) {
        popUpTo<HomeRoute>()
        launchSingleTop = true
    }
}

/** Between the tabs: a short glide (a sixth of the width) with a fade; the bar stays still. */
private fun tabIn(fromLeft: Boolean): EnterTransition =
    fadeIn(tween(Motion.MEDIUM)) + slideInHorizontally(tween(Motion.MEDIUM, easing = FastOutSlowInEasing)) { if (fromLeft) -it / 6 else it / 6 }

private fun tabOut(toLeft: Boolean): ExitTransition =
    fadeOut(tween(Motion.FAST)) + slideOutHorizontally(tween(Motion.MEDIUM, easing = FastOutSlowInEasing)) { if (toLeft) -it / 6 else it / 6 }

/** The push of a new screen: a critically damped spring, quick to start and soft to land, as on iOS. */
private val PushSpring = spring(dampingRatio = 1f, stiffness = 340f, visibilityThreshold = IntOffset.VisibilityThreshold)

/** Clears the whole back stack, so Back never returns to a screen from the previous state. */
private fun NavHostController.replaceAll(route: Any) {
    navigate(route) {
        popUpTo(graph.id) { inclusive = true }
        launchSingleTop = true
    }
}

/** The chat list over the notes, so Back from the chats returns to the notes. */
private fun NavHostController.openChats() {
    navigate(HomeRoute) {
        popUpTo(NotesRoute)
        launchSingleTop = true
    }
}

@Composable
fun VaultChatNavHost(container: AppContainer) {
    // An outdated build can do nothing but tell the user to update (docs/05 §5, docs/16 §9).
    val upgradeRequired by container.upgradeRequired.collectAsStateWithLifecycle()
    if (upgradeRequired) {
        UpgradeRequiredScreen(container.appVersionApi)
        return
    }
    val navController = rememberNavController()
    // Decided once from the stored session; the Home screen then confirms it with the server.
    val start: Any = remember {
        val user = container.authRepository.currentUser()
        when {
            user == null -> LoginRoute
            user.mustChangePassword -> ChangePasswordRoute(forced = true)
            else -> NotesRoute
        }
    }

    val context = LocalContext.current
    val backStack by navController.currentBackStackEntryAsState()
    val onCallScreen = backStack?.destination?.route?.contains("CallRoute") == true
    // On the notes screens a new message is still announced as "New notes added" (Push.showNewMessage).
    val onNotes = backStack?.destination?.route?.let { r -> NotesRoutes.any { r.contains(it) } } == true
    LaunchedEffect(onNotes) { Push.onNotesScreen = onNotes }
    // Quick hide (owner 2026-11-26): on the chat screens, laying the phone screen-down goes straight back to the notes.
    // Never during a call, and not on the camera, which may well point down.
    val inChats = backStack?.destination?.route?.let { r ->
        listOf("HomeRoute", "ChatRoute", "MapRoute", "InboxRoute", "ShowQrRoute", "ScanQrRoute", "SnapViewerRoute", "GameRoute", "TreatsRoute").any { r.contains(it) }
    } == true
    // The chats lock (D-36, owner 2026-12-21): every chat screen (and the Map, camera and snaps reached from them) is shut
    // until the fingerprint, face or passcode opens it; it shuts again on the notes and whenever the app leaves the screen.
    val chatsUnlocked by container.chatLock.unlocked.collectAsStateWithLifecycle()
    val inLockedArea = backStack?.destination?.route?.let { r -> LockedRoutes.any { r.contains(it) } } == true
    val chatsLocked = inLockedArea && !chatsUnlocked
    val chatsOpen = !chatsLocked
    LaunchedEffect(onNotes) { if (onNotes) container.chatLock.lock() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { container.chatLock.onAppStopped(System.currentTimeMillis()) }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { container.chatLock.onAppStarted(System.currentTimeMillis()) }
    FaceDownWatcher(enabled = inChats) {
        if (!navController.popBackStack<NotesRoute>(inclusive = false)) navController.replaceAll(NotesRoute)
    }
    // Screens of a signed-in user: calls ring and live updates run on all of them (the Map too).
    val signedIn = backStack?.destination?.route?.let { r -> (NotesRoutes + listOf("HomeRoute", "InboxRoute", "ShowQrRoute", "ScanQrRoute", "ChatRoute", "MapRoute", "GameRoute", "TreatsRoute")).any { r.contains(it) } } == true
    // Live change signals while signed in. Not tied to the screen's lifecycle, so an incoming call is
    // still noticed with the screen off while the app is open (owner request 2026-11-03).
    DisposableEffect(signedIn) {
        val job = if (signedIn) container.applicationScope.launch { container.realtime.run() } else null
        onDispose { job?.cancel() }
    }
    // Location sharing (D-06): sent each time the app comes to the front; the app is blocked while it
    // is off. A call in progress is never covered.
    val location by container.locationSharing.state.collectAsStateWithLifecycle()
    LifecycleStartEffect(signedIn) {
        if (signedIn) container.locationSharing.onAppOpened()
        onStopOrDispose { }
    }
    val locationBlocked = signedIn && !onCallScreen && location.block != LocationBlock.NONE
    val scope = rememberCoroutineScope()
    /** Chats with something new, reported by the chat list, for the red count on the bar's Chat tab. */
    var chatBadge by remember { mutableIntStateOf(0) }

    IncomingCallWatcher(
        container.callRepository,
        container.realtime,
        container.applicationScope,
        enabled = signedIn && !onCallScreen && !locationBlocked,
    ) { call ->
        // A walkie-talkie message is played aloud at once; no call screen, no ringing (D-26).
        if (call.kind == CallKind.TALK) {
            TalkPlayer.play(context, call.id)
            return@IncomingCallWatcher
        }
        // Turn the screen on and show over the lock screen (MainActivity watches this), then open the
        // ringing call; its 10 s auto-answer then fires even if the screen was off.
        container.wakeForCall.value = true
        navController.navigate(CallRoute(video = call.kind == CallKind.VIDEO, peerUsername = call.peerUsername, callId = call.id))
    }
    // A game invite (D-33, Arrow Duel or Jet Duel): asked on the chat screens only, never over the notes, a call or a game.
    val onGameScreen = backStack?.destination?.route?.contains("GameRoute") == true
    GameInviteWatcher(container.gameApi, container.realtime, enabled = inChats && !chatsLocked && !onGameScreen && !locationBlocked) { game ->
        navController.navigate(GameRoute(game.connectionId, game.peerUsername, invite = false, accept = true, kind = game.kind.wire))
    }
    // Stop keeping the screen awake once the call screen is gone. Not before it was shown: a call opened
    // from the notification sets the wake first and reaches the call screen a moment later.
    var wasOnCallScreen by remember { mutableStateOf(false) }
    LaunchedEffect(onCallScreen) {
        if (onCallScreen) {
            wasOnCallScreen = true
        } else if (wasOnCallScreen) {
            wasOnCallScreen = false
            container.wakeForCall.value = false
        }
    }

    // Register this device for call wake-ups once signed in (no-op when FCM is not configured), and
    // send a chat exit that a crash or lost network kept from reaching the server.
    LaunchedEffect(signedIn) {
        if (signedIn) {
            flushPendingLeave(container.chatRepository, container.pendingLeaves)
            Push.registerAfterLogin(container.pushTokenApi)
        }
    }

    // Water and medicine (D-37): what this phone still has to send goes out and the others' day is read when the app is
    // opened, and again whenever someone's reminders change.
    LifecycleStartEffect(signedIn) {
        val job = if (!signedIn) null else scope.launch {
            // The EMI days, for the reminders of a loan added on another phone (D-42).
            launch { container.loans.refresh() }
            // Notes written without a network go out as soon as the server can be reached.
            launch { container.realtime.connected.collect { if (it) container.notes.flush() } }
            container.wellness.sync()
            container.realtime.signals.collect { if (it is RealtimeSignal.WellnessChanged) container.wellness.sync() }
        }
        onStopOrDispose { job?.cancel() }
    }
    // A tapped reminder: its screen over the notes, so Back returns to them. Never over a call.
    val pendingReminder by container.pendingReminder.collectAsStateWithLifecycle()
    LaunchedEffect(pendingReminder, signedIn, onCallScreen) {
        val screen = pendingReminder ?: return@LaunchedEffect
        if (!signedIn || onCallScreen) return@LaunchedEffect
        container.pendingReminder.value = null
        val route: Any = when (screen) {
            Reminders.SCREEN_WATER -> WaterRoute
            ClockAlarms.SCREEN -> ClockRoute
            EmiReminders.SCREEN -> LoansRoute
            else -> MedicineRoute
        }
        navController.navigate(route) {
            popUpTo(NotesRoute)
            launchSingleTop = true
        }
    }

    // A tapped incoming-call notification: open the call screen if the call is still ringing.
    val pendingCallId by container.pendingIncomingCallId.collectAsStateWithLifecycle()
    LaunchedEffect(pendingCallId, signedIn) {
        val id = pendingCallId ?: return@LaunchedEffect
        if (!signedIn) return@LaunchedEffect
        container.pendingIncomingCallId.value = null
        Push.cancelIncomingCall(context)
        val call = (container.callRepository.get(id) as? CallResult.Ok)?.value
        if (call != null && call.status == CallStatus.RINGING && !call.isCaller && !onCallScreen) {
            navController.navigate(CallRoute(video = call.kind == CallKind.VIDEO, peerUsername = call.peerUsername, callId = call.id))
        } else if (!onCallScreen) {
            // The call is over (or could not be read): do not stay over the lock screen.
            container.wakeForCall.value = false
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
    NavHost(
        navController = navController,
        startDestination = start,
        // Smooth, iPhone-like screen changes (owner 2026-11-21): a new screen slides in over the old one, which
        // drifts a little to the left and dims; Back plays it in reverse.
        enterTransition = { slideInHorizontally(PushSpring) { it } },
        exitTransition = {
            slideOutHorizontally(PushSpring) { -it / 4 } + fadeOut(tween(Motion.SLOW), targetAlpha = 0.5f)
        },
        popEnterTransition = {
            slideInHorizontally(PushSpring) { -it / 4 } + fadeIn(tween(Motion.SLOW), initialAlpha = 0.5f)
        },
        popExitTransition = { slideOutHorizontally(PushSpring) { it } },
    ) {
        composable<LoginRoute> {
            // Signed out: the chats passcode of this phone is forgotten; the next sign-in chooses one again (D-36).
            LaunchedEffect(Unit) {
                container.chatLock.lock()
                container.passcodeLock.clear()
                container.wellness.clear()
                container.notes.clear()
                container.reminders.stopAll()
                container.clock.stopAll()
                container.loans.clear()
            }
            val viewModel: LoginViewModel = viewModel(
                factory = viewModelFactory { initializer { LoginViewModel(container.authRepository, container.apiClient) { container.temporaryPassword = it } } },
            )
            LoginScreen(
                viewModel = viewModel,
                onLoggedIn = { outcome ->
                    navController.replaceAll(
                        if (outcome == LoginOutcome.CHANGE_PASSWORD) ChangePasswordRoute(forced = true) else NotesRoute,
                    )
                },
            )
        }
        composable<ChangePasswordRoute> { entry ->
            val route = entry.toRoute<ChangePasswordRoute>()
            val viewModel: ChangePasswordViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        // Used once, then forgotten: a later screen never sees the temporary password.
                        val temporary = if (route.forced) container.temporaryPassword else null
                        container.temporaryPassword = null
                        ChangePasswordViewModel(container.authRepository, temporary)
                    }
                },
            )
            ChangePasswordScreen(
                viewModel = viewModel,
                forced = route.forced,
                // A change the user chose returns to where they were; a forced one starts the app afresh.
                onDone = { if (route.forced) navController.replaceAll(NotesRoute) else navController.popBackStack() },
                onSessionEnded = { navController.replaceAll(LoginRoute) },
                onBack = { navController.popBackStack() },
            )
        }
        composable<NotesRoute> {
            val viewModel: NotesViewModel = viewModel(
                factory = viewModelFactory { initializer { NotesViewModel(container.notes, container.realtime) } },
            )
            NotesScreen(
                viewModel = viewModel,
                onOpen = { id -> navController.navigate(NoteEditorRoute(id)) },
                onNewChecklist = { navController.navigate(NoteEditorRoute(checklist = true)) },
                onOpenChats = { navController.openChats() },
                cards = { modifier ->
                    val wellness by container.wellness.state.collectAsStateWithLifecycle()
                    WellnessCards(
                        wellness.own,
                        onWater = { navController.navigate(WaterRoute) { launchSingleTop = true } },
                        onMedicine = { navController.navigate(MedicineRoute) { launchSingleTop = true } },
                        onClock = { navController.navigate(ClockRoute) { launchSingleTop = true } },
                        onFinance = { navController.navigate(FinanceRoute) { launchSingleTop = true } },
                        modifier = modifier,
                    )
                },
                onSessionEnded = { navController.replaceAll(LoginRoute) },
            )
        }
        composable<WaterRoute> { WaterScreen(container.wellness, onBack = { navController.popBackStack() }) }
        composable<FinanceRoute> {
            val viewModel: FinanceViewModel = viewModel(
                factory = viewModelFactory {
                    initializer { FinanceViewModel(container.financeApi, container.realtime.signals.filter { it is RealtimeSignal.FinanceChanged }.map { }, container.loans) }
                },
            )
            FinanceScreen(
                viewModel,
                onBack = { navController.popBackStack() },
                onLoans = { navController.navigate(LoansRoute) { launchSingleTop = true } },
                onSessionEnded = { navController.replaceAll(LoginRoute) },
            )
        }
        composable<LoansRoute> {
            val viewModel: LoansViewModel = viewModel(factory = viewModelFactory { initializer { LoansViewModel(container.loans, container.financeApi) } })
            LoansScreen(viewModel, onBack = { navController.popBackStack() }, onSessionEnded = { navController.replaceAll(LoginRoute) })
        }
        composable<ClockRoute> { ClockScreen(container.wellness, container.clock, onBack = { navController.popBackStack() }) }
        composable<MedicineRoute> { MedicineScreen(container.wellness, onBack = { navController.popBackStack() }) }
        composable<NoteEditorRoute> { entry ->
            val route = entry.toRoute<NoteEditorRoute>()
            val viewModel: NoteEditorViewModel = viewModel(
                factory = viewModelFactory {
                    initializer { NoteEditorViewModel(container.notes, route.id, container.applicationScope, route.checklist, container.realtime) }
                },
            )
            NoteEditorScreen(
                viewModel = viewModel,
                onBack = { navController.popBackStack() },
                onSessionEnded = { navController.replaceAll(LoginRoute) },
            )
        }
        // Chat to and from the Map tab: a short glide and fade, under the still bottom bar (owner 2026-12-04).
        composable<HomeRoute>(
            enterTransition = { tabEnter() },
            exitTransition = { tabExit() },
            popEnterTransition = { tabEnter() },
            popExitTransition = { tabExit() },
        ) {
            // Shut while the chats are locked (D-36): nothing of a chat is built (or marked seen) under the lock.
            if (!chatsOpen) return@composable
            val viewModel: HomeViewModel = viewModel(
                factory = viewModelFactory { initializer { HomeViewModel(container.authRepository, container.connectionRepository, container.realtime) } },
            )
            HomeScreen(
                viewModel = viewModel,
                onSignedOut = { navController.replaceAll(LoginRoute) },
                onPasswordChangeRequired = { navController.replaceAll(ChangePasswordRoute(forced = true)) },
                onOpenInbox = { navController.navigate(InboxRoute) },
                onChat = { c -> navController.navigate(c.chatRoute()) },
                onOpenCamera = { navController.openTab(SnapCameraRoute()) },
                onSnapTo = { c -> navController.navigate(SnapCameraRoute(c.id)) },
                onChatBadge = { chatBadge = it },
                onChangePassword = { navController.navigate(ChangePasswordRoute(forced = false)) },
            )
        }
        composable<ChatRoute> { entry ->
            // Shut while the chats are locked (D-36): nothing of a chat is built (or marked seen) under the lock.
            if (!chatsOpen) return@composable
            val route = entry.toRoute<ChatRoute>()
            val me = container.authRepository.currentUser()
            if (me == null) {
                LaunchedEffect(Unit) { navController.replaceAll(LoginRoute) }
                return@composable
            }
            val viewModel: ChatViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        ChatViewModel(container.chatRepository, container.pendingLeaves, route.conversationId, me.id, container.applicationScope, container.realtime)
                    }
                },
            )
            // Walkie-talkie (D-26): a short dialog over the chat while the message is sent.
            var talking by remember { mutableStateOf(false) }
            if (talking) {
                TalkDialog(
                    repo = container.callRepository,
                    scope = container.applicationScope,
                    connectionId = route.connectionId,
                    peerUsername = route.peerUsername,
                    permissionPreferences = container.permissionPreferences,
                    onClose = { talking = false },
                )
            }
            // Snaps from this person waiting to be opened (D-27): re-read on a live signal, else every 15 s.
            var waitingSnaps by remember { mutableStateOf<List<String>>(emptyList()) }
            LaunchedEffect(route.connectionId) {
                pollWithSignals(container.realtime, { it is RealtimeSignal.SnapChanged }, pollMs = 15_000, signalledPollMs = 60_000) {
                    (container.snapRepository.inbox() as? SnapResult.Ok)?.value?.let { all ->
                        waitingSnaps = all.filter { it.connectionId == route.connectionId }.map { it.id }
                    }
                    true
                }
            }
            // The Party/Date/Gift buckets with this person (D-34), re-read when they change.
            var treatCounts by remember { mutableStateOf(TreatCounts()) }
            LaunchedEffect(route.connectionId) {
                pollWithSignals(container.realtime, { it is RealtimeSignal.TreatChanged && it.connectionId == route.connectionId }, pollMs = 30_000, signalledPollMs = 120_000) {
                    (container.treatApi.list(route.connectionId) as? TreatResult.Ok)?.value?.let { treatCounts = it.counts }
                    true
                }
            }
            ChatScreen(
                onTalk = { talking = true },
                onSnap = { navController.navigate(SnapCameraRoute(route.connectionId)) },
                waitingSnaps = waitingSnaps.size,
                onOpenSnaps = { if (waitingSnaps.isNotEmpty()) navController.navigate(SnapViewerRoute(waitingSnaps.joinToString(","))) },
                viewModel = viewModel,
                myUserId = me.id,
                peerUsername = route.peerUsername,
                onBack = { navController.popBackStack() },
                onSessionEnded = { navController.replaceAll(LoginRoute) },
                onCall = { video -> navController.navigate(CallRoute(video = video, peerUsername = route.peerUsername, connectionId = route.connectionId)) },
                peerAvatar = route.peerAvatar,
                realUsername = route.username.ifEmpty { route.peerUsername },
                nickname = route.nickname,
                onSetNickname = { name -> container.profileApi.setNickname(route.connectionId, name) is ApiResult.Ok },
                onGame = { kind -> navController.navigate(GameRoute(route.connectionId, route.peerUsername, invite = true, kind = kind.wire)) },
                treats = treatCounts,
                onTreats = { navController.navigate(TreatsRoute(route.connectionId, route.peerUsername)) },
            )
        }
        composable<TreatsRoute> { entry ->
            // Shut while the chats are locked (D-36): nothing of a chat is built (or marked seen) under the lock.
            if (!chatsOpen) return@composable
            val route = entry.toRoute<TreatsRoute>()
            val viewModel: TreatsViewModel = viewModel(
                factory = viewModelFactory { initializer { TreatsViewModel(container.treatApi, container.realtime, route.connectionId) } },
            )
            TreatsScreen(viewModel, peerName = route.peerUsername, permissionPreferences = container.permissionPreferences, onBack = { navController.popBackStack() })
        }
        composable<GameRoute>(
            enterTransition = { riseIn() },
            popExitTransition = { sinkOut() },
        ) { entry ->
            val route = entry.toRoute<GameRoute>()
            val onClose: () -> Unit = { navController.popBackStack() }
            val onBuckets: () -> Unit = {
                navController.navigate(TreatsRoute(route.connectionId, route.peerUsername)) {
                    popUpTo<GameRoute> { inclusive = true }
                }
            }
            if (GameKind.fromWire(route.kind) == GameKind.ARROW) {
                val viewModel: ArrowGameViewModel = viewModel(
                    factory = viewModelFactory {
                        initializer { ArrowGameViewModel(container.gameApi, container.realtime, container.realtime, route.connectionId, route.invite) }
                    },
                )
                ArrowGameScreen(viewModel, peerName = route.peerUsername, acceptOnOpen = route.accept, onClose = onClose, onBuckets = onBuckets)
            } else {
                val viewModel: GameViewModel = viewModel(
                    factory = viewModelFactory {
                        initializer { GameViewModel(container.gameApi, container.realtime, container.realtime, route.connectionId, route.invite) }
                    },
                )
                GameScreen(viewModel, peerName = route.peerUsername, acceptOnOpen = route.accept, onClose = onClose, onBuckets = onBuckets)
            }
        }
        composable<CallRoute>(
            enterTransition = { riseIn() },
            popExitTransition = { sinkOut() },
        ) { entry ->
            val route = entry.toRoute<CallRoute>()
            val kind = if (route.video) CallKind.VIDEO else CallKind.VOICE
            // The call lives in the app, not in this screen, so it can be minimised and come back.
            val callSession = remember {
                // A call that is still running (coming back from the small picture) is shown again; an ended
                // one is not reused ("Call again" opens this screen before the old one is cleared).
                container.activeCall.value?.takeIf { it.controller.state.value.phase != CallPhase.ENDED }
                    ?: CallSession(context.applicationContext as Application, container.callRepository, container.realtime, container.systemCalls)
                        .also { container.activeCall.value = it }
            }
            LaunchedEffect(callSession) { callSession.minimized = false }
            // When this screen is gone for good (Close, Back, sign-out) the call ends, unless it was minimised.
            val guard: CallEntryGuard = viewModel()
            guard.onGone = { if (!guard.keepCall) container.endCall(callSession) }
            CallScreen(
                onMinimize = {
                    guard.keepCall = true
                    callSession.minimized = true
                    navController.popBackStack()
                },
                // Chat during the call (owner 2026-11-26): minimise, then open this person's chat.
                onOpenChat = {
                    guard.keepCall = true
                    callSession.minimized = true
                    navController.popBackStack()
                    scope.launch {
                        val people = (container.connectionRepository.connections() as? ConnResult.Ok)?.value.orEmpty()
                        val person = people.firstOrNull { it.id == route.connectionId }
                            ?: people.firstOrNull { it.peerUsername == route.peerUsername || it.username == route.peerUsername }
                        if (person != null) navController.navigate(person.chatRoute()) { launchSingleTop = true }
                    }
                },
                viewModel = callSession,
                permissionPreferences = container.permissionPreferences,
                kind = kind,
                incoming = route.callId != null,
                onStart = {
                    val callId = route.callId
                    if (callId != null) {
                        callSession.showIncoming(CallInfo(callId, kind, CallStatus.RINGING, isCaller = false, peerUsername = route.peerUsername))
                    } else if (route.connectionId != null) {
                        callSession.startOutgoing(route.connectionId, kind, route.peerUsername)
                    }
                },
                onClose = { navController.popBackStack() },
                // Only outgoing calls know the connection to call again; incoming ones close instead.
                onCallAgain = route.connectionId?.let { connectionId ->
                    {
                        navController.popBackStack()
                        navController.navigate(CallRoute(video = route.video, peerUsername = route.peerUsername, connectionId = connectionId))
                    }
                },
            )
        }
        // The Map is the tab left of Chat: it glides in from the left and fades, under the still bottom bar.
        composable<MapRoute>(
            enterTransition = { tabEnter() ?: fadeIn(tween(Motion.MEDIUM)) },
            exitTransition = { tabExit() },
            popEnterTransition = { tabEnter() },
            popExitTransition = { tabExit() ?: fadeOut(tween(Motion.MEDIUM)) },
        ) {
            // Shut while the chats are locked (D-36): nothing of a chat is built (or marked seen) under the lock.
            if (!chatsOpen) return@composable
            MapScreen(
                api = container.locationApi,
                // A person's marker opens their chat or calls them (owner, 2026-11-21).
                onOpenChat = { connectionId ->
                    scope.launch {
                        val c = (container.connectionRepository.connections() as? ConnResult.Ok)?.value?.find { it.id == connectionId }
                        if (c != null) navController.navigate(c.chatRoute())
                    }
                },
                onCallPerson = { connectionId, username, video ->
                    navController.navigate(CallRoute(video = video, peerUsername = username, connectionId = connectionId))
                },
            )
        }
        // The camera is the tab right of Chat, in a frame above the still bar (owner 2026-12-04); opened from a chat it
        // still grows into place.
        composable<SnapCameraRoute>(
            enterTransition = { tabEnter() ?: riseIn() },
            exitTransition = { tabExit() },
            popEnterTransition = { tabEnter() },
            popExitTransition = { tabExit() ?: sinkOut() },
        ) { entry ->
            // Shut while the chats are locked (D-36): nothing of a chat is built (or marked seen) under the lock.
            if (!chatsOpen) return@composable
            SnapCameraScreen(
                preselect = entry.toRoute<SnapCameraRoute>().preselect,
                repo = container.snapRepository,
                loadRecipients = { (container.connectionRepository.connections() as? ConnResult.Ok)?.value.orEmpty() },
                permissionPreferences = container.permissionPreferences,
                onClose = { navController.popBackStack() },
            )
        }
        composable<SnapViewerRoute>(
            enterTransition = { riseIn() },
            popExitTransition = { sinkOut() },
        ) { entry ->
            // Shut while the chats are locked (D-36): nothing of a chat is built (or marked seen) under the lock.
            if (!chatsOpen) return@composable
            val route = entry.toRoute<SnapViewerRoute>()
            SnapViewerScreen(
                repo = container.snapRepository,
                snapIds = route.ids.split(",").filter { it.isNotBlank() },
                onClose = { navController.popBackStack() },
            )
        }
        composable<InboxRoute> {
            // Shut while the chats are locked (D-36): nothing of a chat is built (or marked seen) under the lock.
            if (!chatsOpen) return@composable
            val viewModel: InboxViewModel = viewModel(
                factory = viewModelFactory { initializer { InboxViewModel(container.connectionRepository, container.realtime) } },
            )
            InboxScreen(
                viewModel = viewModel,
                onShowQr = { navController.navigate(ShowQrRoute) },
                onScanQr = { navController.navigate(ScanQrRoute) },
                onSessionEnded = { navController.replaceAll(LoginRoute) },
                onBack = { navController.popBackStack() },
            )
        }
        composable<ShowQrRoute> {
            // Shut while the chats are locked (D-36): nothing of a chat is built (or marked seen) under the lock.
            if (!chatsOpen) return@composable
            val viewModel: ShowQrViewModel = viewModel(
                factory = viewModelFactory { initializer { ShowQrViewModel(container.connectionRepository, container.realtime) } },
            )
            ShowQrScreen(
                viewModel = viewModel,
                onConnected = { navController.openChats() },
                onSessionEnded = { navController.replaceAll(LoginRoute) },
                onBack = { navController.popBackStack() },
            )
        }
        composable<ScanQrRoute> {
            // Shut while the chats are locked (D-36): nothing of a chat is built (or marked seen) under the lock.
            if (!chatsOpen) return@composable
            val viewModel: ScanQrViewModel = viewModel(
                factory = viewModelFactory { initializer { ScanQrViewModel(container.connectionRepository, container.realtime) } },
            )
            ScanQrScreen(
                viewModel = viewModel,
                permissionPreferences = container.permissionPreferences,
                onConnected = { navController.openChats() },
                onSessionEnded = { navController.replaceAll(LoginRoute) },
                onBack = { navController.popBackStack() },
            )
        }
    }
    // The bottom bar of the tab screens (Chat, Map), drawn once over them so it stays still while the screen under it
    // changes and only its circle moves (owner 2026-12-04: "bar still ho, bs inner circle switch hua ho").
    val route = backStack?.destination?.route.orEmpty()
    val tab = when {
        route.contains("HomeRoute") -> BottomTab.CHAT
        route.contains("MapRoute") -> BottomTab.MAP
        route.contains("SnapCameraRoute") -> BottomTab.CAMERA
        else -> null
    }
    var shownTab by remember { mutableStateOf(BottomTab.CHAT) }
    LaunchedEffect(tab) { if (tab != null) shownTab = tab }
    AnimatedVisibility(
        visible = tab != null && !locationBlocked && !chatsLocked,
        enter = fadeIn(tween(Motion.MEDIUM)) + slideInVertically(tween(Motion.MEDIUM)) { it / 2 },
        exit = fadeOut(tween(Motion.FAST)) + slideOutVertically(tween(Motion.FAST)) { it / 2 },
        modifier = Modifier.align(Alignment.BottomCenter),
    ) {
        VaultBottomBar(
            selected = tab ?: shownTab,
            onChat = { if (!navController.popBackStack<HomeRoute>(inclusive = false)) navController.navigate(HomeRoute) },
            onCamera = { navController.openTab(SnapCameraRoute()) },
            onMap = { navController.openTab(MapRoute) },
            chatBadge = chatBadge,
            modifier = Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
        )
    }
    if (chatsLocked) {
        val me = container.authRepository.currentUser()
        if (me != null) {
            ChatLockScreen(
                userId = me.id,
                passcode = container.passcodeLock,
                session = container.chatLock,
                onBack = { if (!navController.popBackStack<NotesRoute>(inclusive = false)) navController.replaceAll(NotesRoute) },
                // Forgotten: sign out; signing in again with the account password lets them choose a new one.
                onForgot = {
                    scope.launch {
                        container.passcodeLock.clear()
                        Push.forgetOnDevice()
                        container.authRepository.logout()
                        navController.replaceAll(LoginRoute)
                    }
                },
            )
        }
    }
    // A minimised call: a small floating picture over whatever screen is shown; tap it to go back.
    val activeCall by container.activeCall.collectAsStateWithLifecycle()
    val reopenCall by container.reopenCall.collectAsStateWithLifecycle()
    activeCall?.let { session ->
        LaunchedEffect(reopenCall, onCallScreen) {
            if (!reopenCall) return@LaunchedEffect
            container.reopenCall.value = false
            val call = session.controller.state.value
            if (session.minimized && !onCallScreen && call.phase != CallPhase.ENDED) {
                navController.navigate(CallRoute(video = call.kind == CallKind.VIDEO, peerUsername = call.peerUsername))
            }
        }
        if (session.minimized && !onCallScreen) {
            MiniCall(
                session = session,
                onOpen = { video, peer -> navController.navigate(CallRoute(video = video, peerUsername = peer)) },
                onEnded = { container.endCall(session) },
            )
        }
    }
    if (locationBlocked) {
        LocationRequiredScreen(
            ui = location,
            sharing = container.locationSharing,
            onLogout = {
                scope.launch {
                    Push.forgetOnDevice()
                    container.authRepository.logout()
                    navController.replaceAll(LoginRoute)
                }
            },
        )
    }
    // Over the lock screen nothing but the call is shown.
    val waking by container.wakeForCall.collectAsState()
    LockedPhoneCover(waking = waking && !onCallScreen)
    }
}
