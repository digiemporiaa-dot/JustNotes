package app.vaultchat.ui.game

import android.content.Context
import android.content.pm.ActivityInfo
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.vaultchat.R
import app.vaultchat.domain.game.DuelPhase
import app.vaultchat.domain.treat.TreatKind
import app.vaultchat.ui.components.AppIcons
import app.vaultchat.ui.findActivity
import app.vaultchat.ui.game.arrow3d.Ready
import app.vaultchat.ui.game.arrow3d.supports3d
import app.vaultchat.ui.treat.TreatStyle
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
/** The words in which the two games differ. */
internal class GameWords(@StringRes val title: Int, @StringRes val howTo: Int, @StringRes val invited: Int)

/** What the buttons around a game do. */
internal class GameActions(
    val accept: () -> Unit,
    val rematch: () -> Unit,
    /** Tells the other person that this one is gone. */
    val leave: () -> Unit,
    val close: () -> Unit,
    /** The Party/Date/Gift buckets (D-34). */
    val openBuckets: () -> Unit,
)

/** How a game ended; all empty while it runs. */
internal class GameResult(
    val endReason: String?,
    val youWon: Boolean?,
    val treat: String?,
    /** How the lives or the health decided it, where they did. */
    val score: String?,
)

/**
 * What both games do around their field: sideways and full screen, the invite accepted when it was played from its dialog, and
 * a question before a running game is left. [content] gets the way to close the game.
 */
@Composable
internal fun GameFrame(phase: DuelPhase, peerName: String, acceptOnOpen: Boolean, actions: GameActions, content: @Composable (close: () -> Unit) -> Unit) {
    val context = LocalContext.current
    LandscapeGameWindow(context)
    // The pictures of the 3D view are made while one waits for the other person, not when the game begins.
    LaunchedEffect(Unit) { if (supports3d(context)) withContext(Dispatchers.Default) { Ready.warm() } }

    // Played from the invite dialog: the invite is accepted as soon as it has loaded.
    var accepted by remember { mutableStateOf(false) }
    LaunchedEffect(phase) {
        if (acceptOnOpen && !accepted && phase == DuelPhase.INVITED) {
            accepted = true
            actions.accept()
        }
    }

    var confirmLeave by remember { mutableStateOf(false) }
    val running = phase == DuelPhase.PLAYING || phase == DuelPhase.COUNTDOWN
    fun close() {
        if (running) confirmLeave = true else actions.close()
    }
    BackHandler(onBack = ::close)

    Box(Modifier.fillMaxSize().background(DuelColors.SkyTop)) {
        content(::close)
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(stringResource(R.string.game_leave_title)) },
            text = { Text(stringResource(R.string.game_leave_body, peerName)) },
            confirmButton = {
                TextButton(onClick = { confirmLeave = false; actions.leave(); actions.close() }) { Text(stringResource(R.string.game_leave_confirm)) }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text(stringResource(R.string.game_keep_playing)) } },
        )
    }
}

/** Sideways, full screen and kept on while the game is shown; put back as it was afterwards. */
@Composable
private fun LandscapeGameWindow(context: Context) {
    val activity = context.findActivity() ?: return
    DisposableEffect(activity) {
        val before = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val insets = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        insets.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        insets.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            insets.show(WindowInsetsCompat.Type.systemBars())
            // Turning the phone re-creates the screen: keep landscape then.
            if (!activity.isChangingConfigurations) {
                activity.requestedOrientation = if (before == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else before
            }
        }
    }
}

/**
 * The time, read again ten times a second: the countdown and the arrows' waits change with it while the game's state
 * stays the same.
 */
@Composable
internal fun ticking(game: Any, nowMs: () -> Long): Long {
    var now by remember { mutableLongStateOf(nowMs()) }
    LaunchedEffect(game) {
        while (true) {
            delay(100)
            now = nowMs()
        }
    }
    return now
}

/** One player's name, lives and health bar. */
@Composable
internal fun HealthCard(
    name: String,
    lives: Int,
    /** Of full health, 0 to 1. */
    health: Float,
    color: Color,
    background: Color,
    modifier: Modifier,
    alignEnd: Boolean,
    /** Beside the lives. */
    count: @Composable () -> Unit,
    /** Under the health bar. */
    below: @Composable () -> Unit,
) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(background).border(2.dp, color.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            Spacer(Modifier.width(8.dp))
            // Lives left, as a heart and a number.
            val livesLabel = stringResource(R.string.game_lives, lives)
            Row(
                Modifier.clip(RoundedCornerShape(10.dp)).background(Color(0x55FF4D6D)).padding(horizontal = 6.dp, vertical = 1.dp)
                    .semantics(mergeDescendants = true) { contentDescription = livesLabel },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(AppIcons.Heart, contentDescription = null, tint = Color(0xFFFF4D6D), modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(3.dp))
                Text("$lives", color = Color.White, fontWeight = FontWeight.Black, fontSize = 12.sp)
            }
            Spacer(Modifier.width(8.dp))
            count()
        }
        Spacer(Modifier.height(6.dp))
        val fraction = health.coerceIn(0f, 1f)
        Box(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.35f)).border(1.5.dp, Color.White.copy(alpha = 0.5f), RoundedCornerShape(6.dp))) {
            Box(
                Modifier.fillMaxHeight().fillMaxWidth(fraction).align(if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Brush.verticalGradient(if (fraction < 0.3f) listOf(Color(0xFFFF8A80), Color(0xFFE53935)) else listOf(Color.White.copy(alpha = 0.55f).compositeOver(color), color))),
            )
        }
        below()
    }
}

/** The server's treat for a won duel whose draw came up empty. */
private const val EMPTY_DRAW = "empty"

/** Loading, waiting, the invite, the countdown and the result, over the field. */
@Composable
internal fun GameOverlay(
    words: GameWords,
    phase: DuelPhase,
    /** The game and its clock, read here: the field must not be made again with every tick. */
    game: Any,
    nowMs: () -> Long,
    countdownEndsAtMs: Long,
    peerName: String,
    result: GameResult,
    actions: GameActions,
) {
    val now = ticking(game, nowMs)
    when (phase) {
        DuelPhase.PLAYING -> return
        DuelPhase.COUNTDOWN -> {
            val left = ceil((countdownEndsAtMs - now) / 1000.0).toInt().coerceAtLeast(1)
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "$left",
                        color = DuelColors.Gold,
                        fontSize = 84.sp,
                        fontWeight = FontWeight.Black,
                        style = TextStyle(shadow = Shadow(DuelColors.Outline, Offset(0f, 6f), 2f)),
                    )
                    Text(stringResource(words.howTo), color = Color.White, fontSize = 15.sp, textAlign = TextAlign.Center)
                }
            }
            return
        }
        else -> Unit
    }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 420.dp).clip(RoundedCornerShape(28.dp))
                .background(Brush.verticalGradient(listOf(Color(0xF23A3F9E), Color(0xF2271F5C))))
                .border(3.dp, DuelColors.Gold.copy(alpha = 0.8f), RoundedCornerShape(28.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(words.title), color = DuelColors.Sun, fontWeight = FontWeight.Black, fontSize = 22.sp)
            when (phase) {
                DuelPhase.LOADING -> CircularProgressIndicator(color = Color.White, strokeCap = StrokeCap.Round)
                DuelPhase.WAITING_FOR_PEER -> {
                    Message(stringResource(R.string.game_waiting, peerName))
                    CircularProgressIndicator(color = Color.White, strokeCap = StrokeCap.Round)
                    Choices(secondary = stringResource(R.string.game_cancel) to { actions.leave(); actions.close() })
                }
                DuelPhase.INVITED -> {
                    Message(stringResource(words.invited, peerName))
                    Choices(
                        primary = stringResource(R.string.game_play) to { actions.accept() },
                        secondary = stringResource(R.string.game_not_now) to { actions.leave(); actions.close() },
                    )
                }
                DuelPhase.FAILED -> {
                    Message(stringResource(R.string.game_failed))
                    Choices(secondary = stringResource(R.string.game_close) to actions.close)
                }
                DuelPhase.OVER -> {
                    Text(resultTitle(result, peerName), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp, textAlign = TextAlign.Center)
                    resultDetail(result, peerName)?.let { Message(it) }
                    // What the loser now owes (D-34), with a way to the buckets.
                    val treat = TreatKind.fromWire(result.treat)
                    if (result.treat == EMPTY_DRAW && result.youWon != null) {
                        // The draw came up empty (a quarter of wins, owner 2026-12-04): nothing is owed.
                        Row(
                            Modifier.clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = 0.12f)).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(AppIcons.Gift, contentDescription = null, tint = Color.White.copy(alpha = 0.5f), modifier = Modifier.size(26.dp))
                            Text(stringResource(R.string.game_treat_empty), color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    if (treat != null && result.youWon != null) {
                        val name = stringResource(TreatStyle.name(treat))
                        Row(
                            Modifier.clip(RoundedCornerShape(16.dp)).background(TreatStyle.color(treat).copy(alpha = 0.22f))
                                .clickable(onClick = actions.openBuckets).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(TreatStyle.icon(treat), contentDescription = null, tint = TreatStyle.color(treat), modifier = Modifier.size(26.dp))
                            Text(
                                if (result.youWon == true) stringResource(R.string.game_treat_won, peerName, name) else stringResource(R.string.game_treat_lost, peerName, name),
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(stringResource(R.string.game_open_buckets) + " ›", color = TreatStyle.color(treat), fontSize = 13.sp)
                        }
                    }
                    Choices(
                        primary = stringResource(R.string.game_play_again) to { actions.rematch() },
                        secondary = stringResource(R.string.game_close) to actions.close,
                    )
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun Message(text: String) {
    Text(text, color = Color.White.copy(alpha = 0.9f), fontSize = 15.sp, textAlign = TextAlign.Center)
}

@Composable
private fun Choices(primary: Pair<String, () -> Unit>? = null, secondary: Pair<String, () -> Unit>) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = secondary.second) { Text(secondary.first, color = Color.White) }
        if (primary != null) {
            Button(
                onClick = primary.second,
                colors = ButtonDefaults.buttonColors(containerColor = DuelColors.Me, contentColor = Color(0xFF10203A)),
            ) { Text(primary.first, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun resultTitle(result: GameResult, peerName: String): String = when (result.endReason) {
    "declined" -> stringResource(R.string.game_declined, peerName)
    "cancelled" -> stringResource(R.string.game_cancelled)
    "expired" -> stringResource(R.string.game_expired, peerName)
    "idle" -> stringResource(R.string.game_idle)
    else -> when (result.youWon) {
        true -> stringResource(R.string.game_you_win)
        false -> stringResource(R.string.game_peer_wins, peerName)
        null -> stringResource(R.string.game_draw)
    }
}

@Composable
private fun resultDetail(result: GameResult, peerName: String): String? = when (result.endReason) {
    "left" -> if (result.youWon == true) stringResource(R.string.game_peer_left, peerName) else stringResource(R.string.game_you_left)
    else -> result.score
}
