package app.vaultchat.ui.home

import app.vaultchat.ui.treat.TreatBadges
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Offset
import android.Manifest
import android.annotation.SuppressLint
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.filled.Close
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import app.vaultchat.ui.components.SkeletonRow
import app.vaultchat.ui.components.VaultIconButton
import app.vaultchat.ui.theme.Motion
import app.vaultchat.ui.theme.Radii
import app.vaultchat.ui.theme.Sizes
import app.vaultchat.ui.theme.Spacing
import app.vaultchat.ui.theme.panel
import app.vaultchat.ui.theme.screenBackground
import app.vaultchat.ui.components.pressScale
import app.vaultchat.ui.components.staggeredAppear
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ripple
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import app.vaultchat.ui.components.AppIcons
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vaultchat.R
import app.vaultchat.VaultChatApplication
import app.vaultchat.domain.connection.Connection
import app.vaultchat.ui.about.LastCrashCard
import app.vaultchat.domain.permissions.PermissionStatus
import app.vaultchat.domain.permissions.AppPermission
import app.vaultchat.ui.permissions.rememberPermissionRequest
import app.vaultchat.platform.push.Push
import app.vaultchat.ui.about.UpdateBanner
import app.vaultchat.ui.components.BannerKind
import app.vaultchat.ui.components.EmptyState
import app.vaultchat.ui.components.InitialsAvatar
import app.vaultchat.ui.components.PrimaryButton
import app.vaultchat.ui.components.StatusBanner
import app.vaultchat.ui.profile.MyAvatarButton
import androidx.compose.foundation.border
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import app.vaultchat.ui.components.SnapStyle

/**
 * Home: the chat list (D-21: one row per connected person). Calls start from a chat's header.
 * There is deliberately no profile screen, no photos and no user search: the search box only
 * filters this user's own chats by name.
 */
@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onSignedOut: () -> Unit,
    onPasswordChangeRequired: () -> Unit,
    onOpenInbox: () -> Unit,
    onChat: (connection: Connection) -> Unit,
    /** Swipe right on the chat list opens the snap camera (D-27, as in Snapchat). */
    onOpenCamera: () -> Unit = {},
    /** The camera button on a chat row: a snap for that person. */
    onSnapTo: (Connection) -> Unit = {},
    /** The Map tab: connected people's latest locations (D-06 as widened 2026-11-19). */
    /** How many chats have something new, for the red count on the bar's Chat tab. */
    onChatBadge: (Int) -> Unit = {},
    /** The user's own password change (owner 2026-11-23), from the avatar sheet. */
    onChangePassword: () -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val updater = (context.applicationContext as VaultChatApplication).container.appUpdater

    LifecycleResumeEffect(viewModel) {
        viewModel.start()
        // Also on return from Android's "install unknown apps" setting.
        updater.check()
        onPauseOrDispose { viewModel.stop() }
    }
    LaunchedEffect(state.navigation) {
        when (state.navigation) {
            HomeNavigation.LOGIN -> onSignedOut()
            HomeNavigation.CHANGE_PASSWORD -> onPasswordChangeRequired()
            null -> Unit
        }
    }

    // Swipe right anywhere on Home opens the snap camera (owner, 2026-11-19).
    // A drag that starts at the very left edge is Android's Back gesture, so it does not open the camera (UI/UX audit).
    val swipeOpenPx = with(LocalDensity.current) { 96.dp.toPx() }
    val backEdgePx = with(LocalDensity.current) { 24.dp.toPx() }
    var swipe by remember { mutableFloatStateOf(0f) }
    var fromEdge by remember { mutableStateOf(false) }
    Surface(
        modifier = Modifier.fillMaxSize().pointerInput(Unit) {
            detectHorizontalDragGestures(
                onDragStart = { start -> swipe = 0f; fromEdge = start.x < backEdgePx },
                onDragEnd = { if (!fromEdge && swipe > swipeOpenPx) onOpenCamera() },
                onDragCancel = { swipe = 0f },
            ) { _, dx -> swipe += dx }
        },
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize().screenBackground().safeDrawingPadding()) {
            var searching by rememberSaveable { mutableStateOf(false) }
            val listState = rememberLazyListState()
            Header(
                onConnect = onOpenInbox,
                onChangePassword = onChangePassword,
                searching = searching || state.query.isNotEmpty(),
                onSearch = {
                    if (searching || state.query.isNotEmpty()) {
                        viewModel.setQuery("")
                        searching = false
                    } else {
                        searching = true
                    }
                },
            )
            UpdateBanner(updater, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            LastCrashCard(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            AskBatteryExemptionOnce()
            AskNotificationPermissionOnce()
            AskFullScreenCallsOnce()
            AskBackgroundLocation()
            if (state.offline) {
                StatusBanner(
                    kind = BannerKind.WARNING,
                    title = stringResource(R.string.server_unreachable),
                    actionLabel = stringResource(R.string.action_retry),
                    onAction = viewModel::refresh,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            if (state.loading && state.chats.isEmpty()) {
                // Placeholder rows while the first list loads, so the screen does not jump.
                Column(modifier = Modifier.weight(1f)) { repeat(4) { SkeletonRow() } }
            } else if (state.chats.isEmpty()) {
                EmptyState(
                    modifier = Modifier.weight(1f),
                    title = stringResource(R.string.home_not_connected_title),
                    body = stringResource(R.string.home_not_connected_body),
                    action = { PrimaryButton(stringResource(R.string.home_connect), onOpenInbox) },
                )
            } else {
                AnimatedVisibility(
                    visible = searching || state.query.isNotEmpty(),
                    // The search field springs open under the header (owner 2026-11-22: iOS-like motion).
                    enter = expandVertically(spring(dampingRatio = 0.82f, stiffness = 420f)) + fadeIn(tween(Motion.MEDIUM)),
                    exit = shrinkVertically(spring(dampingRatio = 1f, stiffness = 520f)) + fadeOut(tween(Motion.FAST)),
                ) {
                    SearchField(state.query, viewModel::setQuery)
                }
                FilterRow(state.filter, unread = state.chats.count { it.unreadCount > 0 }, onSelect = viewModel::setFilter)
                Box(modifier = Modifier.weight(1f)) {
                    ChatList(state.visibleChats, onChat, onSnap = onSnapTo, listState = listState, modifier = Modifier.fillMaxSize())
                }
            }
            // The bar itself is drawn over the tab screens by the NavHost, so it stays still between tabs.
            val badge = state.chats.count { it.unreadCount > 0 || it.pendingSnaps > 0 }
            LaunchedEffect(badge) { onChatBadge(badge) }
            BottomBarSpace()
        }
    }
}

/**
 * Snapchat-style header (owner 2026-12-04, from a Snapchat screenshot): the user's own avatar and a round search button
 * on the left, "Chat" in the middle, and a yellow round button on the right to connect with someone new by QR (was the
 * floating "Connect" button). Search only filters this user's own chats; there is no user search (D-21).
 */
@Composable
private fun Header(searching: Boolean, onSearch: () -> Unit, onConnect: () -> Unit, onChangePassword: () -> Unit) {
    Box(modifier = Modifier.fillMaxWidth().padding(start = Spacing.sm, end = Spacing.md, top = Spacing.sm, bottom = Spacing.xs)) {
        Row(modifier = Modifier.align(Alignment.CenterStart), verticalAlignment = Alignment.CenterVertically) {
            // The user's own avatar; tapping it picks a built-in one (D-32, owner 2026-11-23).
            MyAvatarButton(size = 44, onChangePassword = onChangePassword)
            CircleButton(
                onClick = onSearch,
                label = stringResource(if (searching) R.string.home_search_close else R.string.home_search_hint),
                background = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Icon(if (searching) Icons.Filled.Close else Icons.Filled.Search, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(24.dp))
            }
        }
        Text(
            stringResource(R.string.tab_chat),
            fontSize = 22.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            modifier = Modifier.align(Alignment.Center).semantics { heading() },
        )
        CircleButton(
            onClick = onConnect,
            label = stringResource(R.string.home_connect_new),
            background = SnapStyle.Connect,
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            Icon(AppIcons.PersonAdd, contentDescription = null, tint = SnapStyle.OnConnect, modifier = Modifier.size(24.dp))
        }
    }
}

/**
 * A 44 dp round button in Snapchat's header style, inside a 48 dp tap area (Android's smallest touch target, UI/UX
 * audit 2026-12-13): the circle looks the same, the finger has a little more room.
 */
@Composable
private fun CircleButton(onClick: () -> Unit, label: String, background: Color, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .padding(horizontal = 2.dp)
            .size(Sizes.touch)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
    ) {
        Box(Modifier.size(44.dp).clip(CircleShape).background(background), contentAlignment = Alignment.Center) { content() }
    }
}

/** A tonal circle holding one icon. */
@Composable
fun RoundIconButton(onClick: () -> Unit, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Box(modifier = modifier.padding(4.dp).size(44.dp).panel(CircleShape), contentAlignment = Alignment.Center) {
        IconButton(onClick = onClick) { content() }
    }
}

/**
 * Battery optimisation (Doze, App Standby) can hold back call wake-ups and stop the app in the
 * background. Android's own "let this app run in the background" dialog is shown once, the first
 * time Home opens while the app is optimised; the app itself shows no banner for it (owner choice).
 */
// BatteryLife: Play's policy on this dialog does not apply; the app is sideloaded (docs/10 §6).
@SuppressLint("BatteryLife")
@Composable
private fun AskBatteryExemptionOnce() {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        val prefs = (context.applicationContext as VaultChatApplication).container.permissionPreferences
        val power = context.getSystemService(PowerManager::class.java) ?: return@LaunchedEffect
        if (prefs.batteryExemptionAsked() || power.isIgnoringBatteryOptimizations(context.packageName)) return@LaunchedEffect
        prefs.markBatteryExemptionAsked()
        val ask = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
        // Phones without the dialog are left alone: the setting stays reachable in Android's battery settings.
        try {
            context.startActivity(ask)
        } catch (_: ActivityNotFoundException) {
        }
    }
}

/**
 * Android 13+: the incoming-call notification needs the notification permission (D-24 as changed by the
 * owner on 2026-11-12: calls only). Asked once, and only in builds that can receive pushes.
 */
@Composable
internal fun AskNotificationPermissionOnce() {
    if (!Push.CALL_NOTIFICATIONS || !Push.configured) return
    val context = LocalContext.current
    val prefs = (context.applicationContext as VaultChatApplication).container.permissionPreferences
    val request = rememberPermissionRequest(AppPermission.NOTIFICATIONS, prefs)
    LaunchedEffect(Unit) {
        if (request.status != PermissionStatus.Granted && !prefs.wasRequested(AppPermission.NOTIFICATIONS)) request.request()
    }
}

/**
 * Incoming calls full screen (owner request 2026-11-13). Explained once, then Android's own settings page
 * is opened: "Display over other apps" (the call opens full screen while the phone is in use) and, on
 * Android 14+ when it is off, "full-screen notifications" (locked or dark phone).
 */
@Composable
private fun AskFullScreenCallsOnce() {
    if (!Push.CALL_NOTIFICATIONS || !Push.configured) return
    val context = LocalContext.current
    val prefs = (context.applicationContext as VaultChatApplication).container.permissionPreferences
    var show by remember {
        mutableStateOf(!prefs.fullScreenCallsAsked() && (!Push.canOpenOverOtherApps(context) || !Push.canUseFullScreenCalls(context)))
    }
    if (!show) return
    fun open(action: String) {
        try {
            context.startActivity(Intent(action, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            // The phone has no such page; the setting stays reachable in Android's app settings.
        }
    }
    AlertDialog(
        onDismissRequest = { prefs.markFullScreenCallsAsked(); show = false },
        title = { Text(stringResource(R.string.full_screen_calls_title)) },
        text = { Text(stringResource(R.string.full_screen_calls_body)) },
        confirmButton = {
            TextButton(onClick = {
                prefs.markFullScreenCallsAsked()
                show = false
                if (!Push.canUseFullScreenCalls(context)) open("android.settings.MANAGE_APP_USE_FULL_SCREEN_INTENT")
                if (!Push.canOpenOverOtherApps(context)) open(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
            }) { Text(stringResource(R.string.full_screen_calls_open)) }
        },
        dismissButton = {
            TextButton(onClick = { prefs.markFullScreenCallsAsked(); show = false }) { Text(stringResource(R.string.full_screen_calls_later)) }
        },
    )
}

/**
 * Asks for "Allow all the time" so the Map stays current while Vault is closed (owner, 2026-11-19; D-06).
 * Not required to use the app; asked again at most once a day until allowed.
 */
@Composable
private fun AskBackgroundLocation() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
    val context = LocalContext.current
    val sharing = (context.applicationContext as VaultChatApplication).container.locationSharing
    val prefs = remember { context.getSharedPreferences("location_sharing", android.content.Context.MODE_PRIVATE) }
    val dayMs = 24 * 60 * 60_000L
    var show by remember {
        mutableStateOf(
            sharing.hasPermission() && !sharing.hasBackgroundPermission() &&
                System.currentTimeMillis() - prefs.getLong("background_asked_at", 0L) > dayMs,
        )
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { sharing.onAppOpened() }
    if (!show) return
    fun asked() {
        prefs.edit().putLong("background_asked_at", System.currentTimeMillis()).apply()
        show = false
    }
    AlertDialog(
        onDismissRequest = { asked() },
        title = { Text(stringResource(R.string.background_location_title)) },
        text = { Text(stringResource(R.string.background_location_body)) },
        confirmButton = {
            TextButton(onClick = {
                asked()
                // Android 11 and later open the app's location settings, where "Allow all the time" is chosen.
                launcher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            }) { Text(stringResource(R.string.background_location_allow)) }
        },
        dismissButton = { TextButton(onClick = { asked() }) { Text(stringResource(R.string.full_screen_calls_later)) } },
    )
}

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit) {
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        singleLine = true,
        placeholder = { Text(stringResource(R.string.home_search_hint)) },
        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
        trailingIcon = if (query.isNotEmpty()) {
            { IconButton(onClick = { onQuery("") }) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.home_search_clear)) } }
        } else {
            null
        },
        shape = RoundedCornerShape(Radii.input),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent,
            unfocusedBorderColor = Color.Transparent,
            focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = Spacing.screen, vertical = Spacing.xs)
            .panel(RoundedCornerShape(Radii.input)),
    )
}

/** Snapchat-style filter chips: All, and Unread with a black count pill ("9+" above nine). */
@Composable
private fun FilterRow(selected: ChatFilter, unread: Int, onSelect: (ChatFilter) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.md, vertical = Spacing.xs),
        horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(stringResource(R.string.home_filter_all), selected == ChatFilter.ALL, count = null) { onSelect(ChatFilter.ALL) }
        FilterChip(
            stringResource(R.string.home_filter_unread),
            selected == ChatFilter.UNREAD,
            count = unread.takeIf { it > 0 }?.let { if (it > 9) "9+" else it.toString() },
        ) { onSelect(ChatFilter.UNREAD) }
    }
}

@Composable
private fun FilterChip(label: String, isSelected: Boolean, count: String?, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (isSelected) SnapStyle.Accent.copy(alpha = 0.18f) else Color.Transparent)
            .semantics { selected = isSelected }
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Text(label, fontSize = 16.sp, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold, color = colors.onSurface)
        if (count != null) {
            Text(
                count,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = colors.surface,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(colors.onSurface)
                    .padding(horizontal = 7.dp, vertical = 1.dp),
            )
        }
    }
}

@Composable
private fun ChatList(
    chats: List<Connection>,
    onChat: (Connection) -> Unit,
    onSnap: (Connection) -> Unit,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    if (chats.isEmpty()) {
        Box(modifier = modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.TopCenter) {
            Text(stringResource(R.string.home_no_matches), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(top = Spacing.xs, bottom = Spacing.sm),
    ) {
        itemsIndexed(chats, key = { _, it -> it.id }) { index, chat ->
            // Rows cascade in one after another, and spring to their new place when the order changes (a new
            // message moves a chat up) or the filter changes (owner 2026-11-22: iOS-like motion).
            Box(
                modifier = Modifier
                    .animateItem(placementSpec = spring(dampingRatio = 0.8f, stiffness = 380f, visibilityThreshold = IntOffset.VisibilityThreshold))
                    .staggeredAppear(index),
            ) {
                ChatRow(chat, onClick = { onChat(chat) }, onSnap = { onSnap(chat) })
            }
        }
    }
}

/**
 * A chat-list row in Snapchat's style (owner 2026-12-04, from a Snapchat screenshot; was Google Messages-like): a large
 * avatar, the name, and a status line with a small coloured square, "New Snap" (red), "New Chat" (green) or
 * "Tap to chat" (an empty square), then " · 5h"; the 🔥 streak after the name and a camera button for a snap on the
 * right. The list has no message text to preview (the chat list API carries counts and times only).
 */
@Composable
private fun ChatRow(chat: Connection, onClick: () -> Unit, onSnap: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val snap = chat.pendingSnaps > 0
    val unread = chat.unreadCount > 0
    val fresh = snap || unread
    val accent = when {
        snap -> SnapStyle.Red
        unread -> SnapStyle.Accent
        else -> colors.onSurfaceVariant
    }
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 76.dp)
                .clickable(onClick = onClick)
                .padding(start = Spacing.md, end = Spacing.xs, top = Spacing.sm, bottom = Spacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            InitialsAvatar(chat.peerUsername, size = 58.dp, highlighted = snap, avatar = chat.peerAvatar)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        chat.peerUsername,
                        fontSize = 18.sp,
                        fontWeight = if (fresh) FontWeight.Bold else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    // Snap streak (D-27): days in a row on which both sent a snap.
                    if (chat.streak > 0) Text(" ${chat.streak}\uD83D\uDD25", fontSize = 14.sp, maxLines = 1)
                }
                // Party/Date/Gift buckets with this person (D-34): done/total, once a duel has filled one.
                if (chat.treats.any) TreatBadges(chat.treats)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val square = Modifier.size(13.dp).clip(RoundedCornerShape(3.dp))
                    Box(modifier = if (fresh) square.background(accent) else square.border(1.5.dp, accent, RoundedCornerShape(3.dp)))
                    val status = when {
                        snap -> pluralStringResource(R.plurals.home_new_snaps, chat.pendingSnaps, chat.pendingSnaps)
                        unread -> pluralStringResource(R.plurals.home_new_messages, chat.unreadCount, chat.unreadCount)
                        else -> stringResource(R.string.home_tap_to_chat)
                    }
                    Text(
                        status,
                        fontSize = 15.sp,
                        color = accent,
                        fontWeight = if (fresh) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 7.dp).weight(1f, fill = false),
                    )
                    chat.lastMessageAtEpochMs?.let {
                        Text(" \u00B7 ${compactTime(it)}", fontSize = 15.sp, color = colors.onSurfaceVariant, maxLines = 1)
                    }
                }
            }
            VaultIconButton(AppIcons.PhotoCamera, stringResource(R.string.snap_button), onSnap, tint = colors.onSurfaceVariant)
        }
        HorizontalDivider(thickness = 0.5.dp, color = colors.outlineVariant.copy(alpha = 0.7f))
    }
}

/** Snapchat's short age of the last message: "now", "12m", "5h", "2d", "1w", "1y". */
private fun compactTime(epochMs: Long, now: Long = System.currentTimeMillis()): String {
    val minutes = (now - epochMs).coerceAtLeast(0L) / 60_000L
    val hour = 60L
    val day = 24 * hour
    val week = 7 * day
    val year = 365 * day
    return when {
        minutes < 1 -> "now"
        minutes < hour -> "${minutes}m"
        minutes < day -> "${minutes / hour}h"
        minutes < week -> "${minutes / day}d"
        minutes < year -> "${minutes / week}w"
        else -> "${minutes / year}y"
    }
}
