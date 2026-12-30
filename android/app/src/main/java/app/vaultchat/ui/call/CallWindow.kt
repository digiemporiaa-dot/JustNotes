package app.vaultchat.ui.call

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon as SystemIcon
import android.os.Build
import android.os.SystemClock
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import app.vaultchat.AppContainer
import app.vaultchat.R
import app.vaultchat.domain.call.CallPhase
import app.vaultchat.domain.call.CallWindowRules
import app.vaultchat.platform.HeldLifecycle
import app.vaultchat.platform.call.EndCallReceiver
import app.vaultchat.platform.call.MuteCallReceiver
import app.vaultchat.platform.push.Push
import app.vaultchat.ui.components.AppIcons
import app.vaultchat.ui.components.InitialsAvatar
import app.vaultchat.ui.theme.VaultGreen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** True while only the small call window is shown; the screens behind it then draw no video. */
val LocalCallWindow = compositionLocalOf { false }

/**
 * The running video call in a small window over other apps, as in WhatsApp (owner 2026-12-28). Android's picture-in-picture
 * shrinks the whole activity, so while it is small [CallWindowHost] shows the call and nothing else of the app: not the chat or
 * the notes that were open. For the app's screens this counts as leaving the app ([HeldLifecycle]), so the chats lock.
 */
class CallWindow(private val activity: ComponentActivity, private val container: AppContainer) {
    private val supported = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    /** The app is the small window now. */
    var shown by mutableStateOf(false)
        private set

    /**
     * The app is being left with the call small inside it: the call covers the chat or notes at once. Android shrinks the picture
     * that is on the screen first and tells the app afterwards, so the chat would be seen in the window until then.
     */
    var covered by mutableStateOf(false)
        private set

    /** What the app's screens follow instead of the activity's own lifecycle. */
    val screens = HeldLifecycle(activity.lifecycle)

    private data class Look(val wanted: Boolean, val micOn: Boolean)

    private var look = Look(wanted = false, micOn = true)
    private var closing: Job? = null
    private var ownStartAtMs = 0L

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start() {
        if (!supported) return
        // Also while the activity is stopped, so that an ended call never leaves a window behind.
        activity.lifecycleScope.launch {
            container.activeCall
                .flatMapLatest { call -> call?.controller?.state?.map { Look(CallWindowRules.wanted(it), it.micOn) } ?: flowOf(Look(wanted = false, micOn = true)) }
                .distinctUntilChanged()
                .collect {
                    look = it
                    runCatching { activity.setPictureInPictureParams(params()) }
                    closeWhenOver()
                }
        }
    }

    /** The app itself opened something, such as the gallery: it comes back from there on its own. */
    private fun ownStart() = SystemClock.elapsedRealtime() - ownStartAtMs < OWN_START_MS

    fun onPause() {
        if (supported && look.wanted && !ownStart() && container.activeCall.value?.minimized == true) covered = true
    }

    fun onResume() {
        covered = false
    }

    /** Home was pressed or another app opened. From Android 12 on the system does this itself (see [params]). */
    fun onUserLeaveHint() {
        onPause()
        if (!supported || !look.wanted || Build.VERSION.SDK_INT >= 31 || ownStart()) return
        // Refused when the user has switched the small window off for this app; the call goes on as before.
        runCatching { activity.enterPictureInPictureMode(params()) }
    }

    fun onOwnActivityStarted() {
        ownStartAtMs = SystemClock.elapsedRealtime()
    }

    fun onChanged(small: Boolean) {
        shown = small
        screens.held = small
        // Closed with its ✕ the activity is stopped; the call goes on, with "End call" in the notification.
        val back = !small && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        Push.appInFront = back
        // Enlarged again: to the call, also when it was already small inside the app.
        if (back && look.wanted) container.reopenCall.value = true
        if (!small && !back) covered = false
        closeWhenOver()
    }

    /** The call is over: its end is shown for a moment, then the window goes away. */
    private fun closeWhenOver() {
        closing?.cancel()
        if (!shown || look.wanted) return
        closing = activity.lifecycleScope.launch {
            delay(ENDED_SHOWN_MS)
            if (shown) activity.moveTaskToBack(false)
        }
    }

    private fun params(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder().setAspectRatio(Rational(WIDTH, HEIGHT)).setActions(actions())
        // From the call screen the picture itself shrinks, instead of the app's icon.
        val view = activity.window.decorView
        if (container.activeCall.value?.minimized == false && view.width > 0) {
            val height = minOf(view.height, view.width * HEIGHT / WIDTH)
            val top = (view.height - height) / 2
            builder.setSourceRectHint(Rect(0, top, view.width, top + height))
        }
        if (Build.VERSION.SDK_INT >= 31) builder.setAutoEnterEnabled(look.wanted).setSeamlessResizeEnabled(true)
        return builder.build()
    }

    private fun actions(): List<RemoteAction> {
        if (!look.wanted) return emptyList()
        return listOf(
            action(if (look.micOn) R.drawable.ic_call_mic else R.drawable.ic_call_mic_off, if (look.micOn) R.string.call_mute else R.string.call_unmute, MuteCallReceiver::class.java),
            action(R.drawable.ic_call_end, R.string.call_end, EndCallReceiver::class.java),
        )
    }

    private fun action(icon: Int, label: Int, receiver: Class<out BroadcastReceiver>): RemoteAction {
        val text = activity.getString(label)
        return RemoteAction(
            SystemIcon.createWithResource(activity, icon),
            text,
            text,
            PendingIntent.getBroadcast(activity, 0, Intent(activity, receiver), PendingIntent.FLAG_IMMUTABLE),
        )
    }

    private companion object {
        const val WIDTH = 9
        const val HEIGHT = 16
        const val ENDED_SHOWN_MS = 1_200L
        const val OWN_START_MS = 1_000L
    }
}

/** Shows [content] (the app), or only the call while the app is the small window. */
@Composable
fun CallWindowHost(window: CallWindow, container: AppContainer, content: @Composable () -> Unit) {
    val small = window.shown || window.covered
    val full = remember { arrayOfNulls<Constraints>(1) }
    CompositionLocalProvider(LocalLifecycleOwner provides window.screens, LocalCallWindow provides small) {
        Box(
            // The screens stay as they are for the way back, but are not placed: not drawn, and not read out.
            Modifier.fillMaxSize().layout { screens, constraints ->
                if (!small) full[0] = constraints
                val placeable = screens.measure(full[0] ?: constraints)
                layout(constraints.maxWidth, constraints.maxHeight) { if (!small) placeable.place(0, 0) }
            },
        ) { content() }
    }
    if (small) {
        val session by container.activeCall.collectAsState()
        Box(Modifier.fillMaxSize().background(VaultGreen.Deepest)) { session?.let { CallWindowContent(it) } }
    }
}

@Composable
private fun CallWindowContent(session: CallSession) {
    val state by session.controller.state.collectAsState()
    val remoteVideo by session.media.remoteVideo.collectAsState()
    val audioOnly by session.media.audioOnly.collectAsState()
    val cameraOff by session.media.remoteCameraOff.collectAsState()
    val receiveCap by session.media.receiveCap.collectAsState()
    // In this small picture 360p looks the same; it saves both people's data.
    DisposableEffect(session) {
        session.media.remoteSmall = true
        onDispose { session.media.remoteSmall = session.minimized }
    }
    val running = state.phase == CallPhase.ACTIVE || state.phase == CallPhase.RECONNECTING
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val picture = running && remoteVideo != null && !audioOnly && !cameraOff
        if (picture) VideoView(session.media, remoteVideo, mirror = false, modifier = Modifier.fillMaxSize(), maxHeight = receiveCap)
        val words = when (state.phase) {
            CallPhase.ACTIVE -> null
            CallPhase.RECONNECTING -> R.string.call_reconnecting
            CallPhase.ENDED -> R.string.call_ended
            else -> R.string.call_connecting
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(4.dp)) {
            if (!picture) InitialsAvatar(state.peerUsername.ifEmpty { "?" }, size = 48.dp)
            if (words != null) {
                Text(
                    stringResource(words),
                    color = Color.White,
                    fontSize = 11.sp,
                    maxLines = 1,
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.5f), CircleShape).padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        if (running && !state.micOn) {
            Icon(
                AppIcons.MicOff,
                contentDescription = stringResource(R.string.call_muted),
                tint = Color.White,
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape).padding(4.dp).size(16.dp),
            )
        }
    }
}
