package app.vaultchat.ui.game

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vaultchat.R
import app.vaultchat.domain.game.DuelController
import app.vaultchat.domain.game.DuelPhase
import app.vaultchat.domain.game.DuelState
import app.vaultchat.domain.game.GameLink
import app.vaultchat.domain.game.GameRepository
import app.vaultchat.domain.game.Side
import app.vaultchat.domain.game.Soldier
import app.vaultchat.domain.game.Sticks
import app.vaultchat.domain.game.Vec
import app.vaultchat.domain.game.Weapon
import app.vaultchat.domain.realtime.RealtimeSignals
import app.vaultchat.ui.game.arrow3d.DuelGlState
import app.vaultchat.ui.game.arrow3d.DuelGlView
import app.vaultchat.ui.game.arrow3d.MIN_FRAME_NS
import app.vaultchat.ui.game.arrow3d.supports3d
import app.vaultchat.ui.game.jet3d.JetScene
import app.vaultchat.ui.game.jet3d.JetSnapshot
import app.vaultchat.ui.game.jet3d.TrooperLook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/**
 * Holds one Jet Duel across screen rotation. Its scope is not the ViewModel's: leaving the game when the screen
 * closes must still reach the server after the ViewModel is gone.
 */
class GameViewModel(repo: GameRepository, signals: RealtimeSignals?, link: GameLink?, connectionId: String, invite: Boolean) : ViewModel() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val controller = DuelController(repo, signals, link, scope, { SystemClock.elapsedRealtime() })

    init {
        controller.start(connectionId, invite)
    }

    override fun onCleared() {
        controller.close()
    }
}

/**
 * Jet Duel (Arrow Duel, D-33; guns and jetpacks since owner 2026-12-05): an original live shooter with a paired person,
 * played sideways on a big map that follows this player. Left thumb: walk, push up to fly. Right thumb: aim, push far
 * to shoot.
 */
@Composable
fun GameScreen(viewModel: GameViewModel, peerName: String, acceptOnOpen: Boolean, onClose: () -> Unit, onBuckets: () -> Unit = {}) {
    val controller = viewModel.controller
    // Without what changes every frame: the cards, buttons and texts are then not made again 60 times a second.
    val steady = remember(controller) { controller.state.map { it.steady() }.distinctUntilChanged() }
    val state by steady.collectAsStateWithLifecycle(remember(controller) { controller.steadyNow() })
    val actions = remember(controller, onClose, onBuckets) { GameActions(controller::accept, controller::rematch, controller::leave, onClose, onBuckets) }
    GameFrame(state.phase, peerName, acceptOnOpen, actions) { close ->
        ArenaField(controller, state, peerName)
        Hud(controller, state, peerName, onClose = close)
        GameOverlay(
            WORDS, state.phase, controller, controller.nowMs, state.countdownEndsAtMs, peerName,
            GameResult(state.endReason, state.youWon, state.game?.treat, scoreText(state)), actions,
        )
    }
}

/** The two thumb sticks as the fingers hold them (read by the game every frame, not drawn from Compose state). */
private class Thumbs {
    var leftId: PointerId? = null
    var leftOrigin = Offset.Zero
    var left = Offset.Zero
    var rightId: PointerId? = null
    var rightOrigin = Offset.Zero
    var right = Offset.Zero

    fun sticks() = Sticks(moveX = left.x.toDouble(), moveY = left.y.toDouble(), aimX = right.x.toDouble(), aimY = right.y.toDouble(), aiming = rightId != null)
}

/** The arena, redrawn every frame around this player's trooper; the left and right halves of the screen are the sticks. */
@Composable
private fun ArenaField(controller: DuelController, state: DuelState, peerName: String) {
    val arena = state.arena ?: return
    val gameId = state.game?.id
    val thumbs = remember(gameId) { Thumbs() }
    var frameNanos by remember { mutableLongStateOf(0L) }
    val camera = remember(gameId) { doubleArrayOf(Double.NaN, Double.NaN) }
    val walk = remember(gameId) { doubleArrayOf(0.0, 0.0) }
    val text = rememberTextMeasurer()
    val haptics = LocalHapticFeedback.current
    val headshot = stringResource(R.string.game_headshot)
    val stickRadius = with(LocalDensity.current) { 64.dp.toPx() }
    var lastHp by remember(gameId) { mutableStateOf(state.myHp) }
    // The 3D view (owner 2026-12-24) where the phone can draw it; the 2D drawing while it loads, and where it cannot.
    val context = LocalContext.current
    var use3d by remember { mutableStateOf(supports3d(context)) }
    val gl = remember(gameId) { DuelGlState<JetSnapshot>() }
    var sceneReady by remember(gameId) { mutableStateOf(false) }
    /** When the game ended, so that the one without lives falls then. */
    val overAt = remember(gameId) { longArrayOf(0L) }
    DisposableEffect(gl) {
        val main = Handler(Looper.getMainLooper())
        gl.onFailed = { main.post { use3d = false } }
        onDispose { gl.onFailed = null }
    }
    LaunchedEffect(gl, arena, use3d) {
        if (!use3d || (gl.scene as? JetScene)?.arena === arena) return@LaunchedEffect
        withContext(Dispatchers.Default) { gl.load(JetScene(arena, ArenaView.VISIBLE_H.toFloat())) }
        sceneReady = true
    }
    val three = use3d && sceneReady

    LaunchedEffect(gameId) {
        var last = 0L
        while (true) {
            withFrameNanos { now ->
                if (last != 0L && now - last < MIN_FRAME_NS) return@withFrameNanos
                val dt = if (last == 0L) 1.0 / 60 else ((now - last) / 1e9).coerceIn(0.0, 0.05)
                last = now
                controller.frame(thumbs.sticks())
                val s = controller.state.value
                walk[0] += abs(s.me.vx) * dt * 2.6
                walk[1] += abs(s.peer.vx) * dt * 2.6
                frameNanos = now
            }
        }
    }
    LaunchedEffect(state.myHp) {
        if (state.myHp < lastHp) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        lastHp = state.myHp
    }

    if (use3d) DuelGlView(gl, Modifier.fillMaxSize())
    Canvas(
        Modifier.fillMaxSize().pointerInput(gameId) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    for (change in event.changes) {
                        val id = change.id
                        val pos = change.position
                        if (change.pressed && !change.previousPressed) {
                            if (pos.x < size.width / 2f && thumbs.leftId == null) {
                                thumbs.leftId = id
                                thumbs.leftOrigin = pos
                            } else if (pos.x >= size.width / 2f && thumbs.rightId == null) {
                                thumbs.rightId = id
                                thumbs.rightOrigin = pos
                            }
                        }
                        when {
                            id == thumbs.leftId && change.pressed ->
                                thumbs.left = clampUnit((pos.x - thumbs.leftOrigin.x) / stickRadius, (thumbs.leftOrigin.y - pos.y) / stickRadius)
                            id == thumbs.leftId -> {
                                thumbs.leftId = null
                                thumbs.left = Offset.Zero
                            }
                            id == thumbs.rightId && change.pressed ->
                                thumbs.right = clampUnit((pos.x - thumbs.rightOrigin.x) / stickRadius, (thumbs.rightOrigin.y - pos.y) / stickRadius)
                            id == thumbs.rightId -> {
                                thumbs.rightId = null
                                thumbs.right = Offset.Zero
                            }
                        }
                        change.consume()
                    }
                }
            }
        },
    ) {
        // Reading the frame time redraws this every frame.
        if (frameNanos == -1L) return@Canvas
        val s = controller.state.value
        val now = controller.nowMs()
        val timeS = now / 1000.0
        // The camera eases after this player, a little ahead of the aim.
        val target = s.me.feet + Vec(cos(s.myAim) * 2.5, 1.2 + sin(s.myAim) * 1.2)
        if (camera[0].isNaN()) {
            camera[0] = target.x
            camera[1] = target.y
        } else {
            camera[0] += (target.x - camera[0]) * 0.12
            camera[1] += (target.y - camera[1]) * 0.12
        }
        val shake = cameraShake(s, now)
        val still = ArenaView.of(size.width, size.height, Vec(camera[0], camera[1]))
        val view = ArenaView(still.width, still.height, still.camX + shake.x, still.camY + shake.y, still.scale)
        if (s.phase != DuelPhase.OVER) overAt[0] = 0L else if (overAt[0] == 0L) overAt[0] = now
        if (three) {
            gl.show(JetSnapshot(now, view.camX.toFloat(), view.camY.toFloat(), listOf(look(s, false, now, walk[1], overAt[0]), look(s, true, now, walk[0], overAt[0])), s.bullets, s.impacts))
            drawNameTag(view, s.peer.feet, peerName, DuelColors.Peer, text)
            if (thumbs.rightId != null && !s.myDown(now) && s.phase != DuelPhase.OVER) drawAimGuide(view, arena, s.me, s.myAim)
            drawImpacts(view, s.impacts, now, text, headshot, effects = false)
        } else {
            drawBackdrop(view, timeS)
            drawBlocks(view, arena, timeS)
            val peerWeapon = s.peerWeapon
            drawSoldier(view, s.peer, s.peerAim, DuelColors.Peer, peerWeapon, s.peerDown(now) || (s.phase == DuelPhase.OVER && s.peerLives == 0), timeS, walk[1], now - s.peerLastShotMs)
            drawNameTag(view, s.peer.feet, peerName, DuelColors.Peer, text)
            drawSoldier(view, s.me, s.myAim, DuelColors.Me, s.weapon, s.myDown(now) || (s.phase == DuelPhase.OVER && s.myLives == 0), timeS, walk[0], now - s.myLastShotMs)
            drawBullets(view, s.bullets, now, DuelColors.Me, DuelColors.Peer)
            drawImpacts(view, s.impacts, now, text, headshot)
        }
        drawDanger(lastHit(s, s.mySide)?.let { now - it }, s.phase == DuelPhase.PLAYING && s.myHp in 1..30, now)
        drawPeerPointer(view, s.peer.feet, DuelColors.Peer)

        if (s.phase == DuelPhase.PLAYING || s.phase == DuelPhase.COUNTDOWN) {
            // The sticks: where the thumbs are, or faint at rest in the bottom corners.
            val rest = stickRadius * 1.6f
            drawStick(if (thumbs.leftId != null) thumbs.leftOrigin else Offset(rest, size.height - rest), stickRadius, thumbs.left, thumbs.leftId != null, DuelColors.Me)
            drawStick(if (thumbs.rightId != null) thumbs.rightOrigin else Offset(size.width - rest, size.height - rest), stickRadius, thumbs.right, thumbs.rightId != null, DuelColors.Gold)
        }
    }
}

/** [steady] of the state right now, to begin with. */
private fun DuelController.steadyNow(): DuelState = state.value.steady()

/**
 * The state without what moves every frame (the arena reads that by itself as it draws), the fuel in steps too small to
 * see: the rest of the screen is made again only when something on it changes (owner 2026-12-25, "60 frame krna hai smooth").
 */
private fun DuelState.steady() = copy(
    me = Soldier(0.0, 0.0, fuel = Math.round(me.fuel * 40) / 40.0),
    peer = Soldier(0.0, 0.0),
    myAim = 0.0,
    peerAim = 0.0,
    myLastShotMs = 0,
    peerLastShotMs = 0,
    bullets = emptyList(),
    impacts = emptyList(),
)

/** One trooper for the 3D view, copied from the state on the main thread. */
private fun look(s: DuelState, mine: Boolean, now: Long, walk: Double, overAt: Long): TrooperLook {
    val downUntil = if (mine) s.myDownUntilMs else s.peerDownUntilMs
    val lost = s.phase == DuelPhase.OVER && (if (mine) s.myLives else s.peerLives) == 0
    val side = if (mine) s.mySide else s.mySide.other
    return TrooperLook(
        soldier = if (mine) s.me else s.peer,
        aim = if (mine) s.myAim else s.peerAim,
        weapon = if (mine) s.weapon else s.peerWeapon,
        mine = mine,
        walk = walk,
        sinceShotMs = now - (if (mine) s.myLastShotMs else s.peerLastShotMs),
        downForMs = when {
            lost -> now - overAt
            now < downUntil -> (DuelController.RESPAWN_MS - (downUntil - now)).coerceAtLeast(0)
            else -> null
        },
        sinceBackMs = if (downUntil in 1..now) now - downUntil else Long.MAX_VALUE,
        sinceHitMs = lastHit(s, side)?.let { now - it } ?: Long.MAX_VALUE,
    )
}

/** When a bullet last struck the trooper on [side]; null if none did lately. */
private fun lastHit(s: DuelState, side: Side): Long? = s.impacts.lastOrNull { it.side == side }?.atMs

/** The picture jolts when this player is struck and a little with each of their shots; metres. */
private fun cameraShake(s: DuelState, now: Long): Vec {
    val struck = lastHit(s, s.mySide)?.let { (1.0 - (now - it) / 260.0).coerceIn(0.0, 1.0) } ?: 0.0
    val shot = (1.0 - (now - s.myLastShotMs) / 90.0).coerceIn(0.0, 1.0)
    return Vec(sin(now * 0.09) * 0.14, cos(now * 0.113) * 0.11) * (struck * struck) - Vec(cos(s.myAim), sin(s.myAim)) * (0.05 * shot)
}

/** Health, lives and fuel, the time left, and the gun buttons. */
@Composable
private fun Hud(controller: DuelController, state: DuelState, peerName: String, onClose: () -> Unit) {
    if (state.arena == null) return
    val now = ticking(controller, controller.nowMs)
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            IconButton(onClick = onClose, modifier = Modifier.size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.3f))) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.game_close), tint = Color.White)
            }
            Spacer(Modifier.width(10.dp))
            TrooperCard(stringResource(R.string.game_you), state.myHp, state.myLives, state.me.fuel, DuelColors.Me, Modifier.weight(1f))
            TimeBadge(state, now, Modifier.padding(horizontal = 12.dp))
            TrooperCard(peerName, state.peerHp, state.peerLives, null, DuelColors.Peer, Modifier.weight(1f), alignEnd = true)
        }
        if (state.phase == DuelPhase.PLAYING || state.phase == DuelPhase.COUNTDOWN) {
            Row(Modifier.align(Alignment.BottomCenter), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                GunButton(controller, state, now)
                val reloading = state.reloadUntilMs > now
                val reloadLabel = stringResource(R.string.game_reload)
                Box(
                    Modifier.size(48.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.35f))
                        .border(1.5.dp, Color.White.copy(alpha = 0.5f), CircleShape).clickable { controller.reload() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(if (reloading) "…" else "R", color = Color.White, fontWeight = FontWeight.Black, fontSize = 16.sp,
                        modifier = Modifier.semantics { contentDescription = reloadLabel })
                }
            }
            if (state.myDown(now)) {
                Text(
                    stringResource(R.string.game_respawn),
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.Center).clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.4f)).padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
    }
}

/** The gun in hand with its rounds; tap to switch between the pistol and the rifle. */
@Composable
private fun GunButton(controller: DuelController, state: DuelState, now: Long) {
    val weapon = state.weapon
    val name = stringResource(if (weapon == Weapon.PISTOL) R.string.game_pistol else R.string.game_rifle)
    val switchLabel = stringResource(R.string.game_switch_weapon)
    val reloadLeft = (state.reloadUntilMs - now).coerceAtLeast(0)
    Row(
        Modifier.clip(RoundedCornerShape(24.dp)).background(Color.Black.copy(alpha = 0.35f))
            .border(1.5.dp, DuelColors.Gold.copy(alpha = 0.7f), RoundedCornerShape(24.dp))
            .clickable(onClickLabel = switchLabel) { controller.switchWeapon() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Canvas(Modifier.size(width = 44.dp, height = 22.dp)) {
            // The gun's outline, pointing right.
            val h = size.height
            val body = if (weapon == Weapon.RIFLE) size.width else size.width * 0.6f
            drawRoundRect(Color.White, topLeft = Offset(0f, h * 0.2f), size = androidx.compose.ui.geometry.Size(body, h * 0.3f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(h * 0.08f))
            drawRoundRect(Color.White, topLeft = Offset(if (weapon == Weapon.RIFLE) body * 0.3f else 0f, h * 0.45f), size = androidx.compose.ui.geometry.Size(h * 0.28f, h * 0.5f), cornerRadius = androidx.compose.ui.geometry.CornerRadius(h * 0.06f))
        }
        Column {
            Text(name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Text(
                if (reloadLeft > 0) stringResource(R.string.game_reload) + " ${"%.1f".format(reloadLeft / 1000.0)}s" else "${state.ammo.getValue(weapon)} / ${weapon.magazine}",
                color = if (reloadLeft > 0) DuelColors.Gold else Color.White.copy(alpha = 0.85f),
                fontSize = 12.sp,
            )
        }
        Text("⇄", color = DuelColors.Gold, fontSize = 18.sp, fontWeight = FontWeight.Black)
    }
}

/** Minutes and seconds left in the round. */
@Composable
private fun TimeBadge(state: DuelState, now: Long, modifier: Modifier) {
    val left = if (state.roundEndsAtMs == 0L) DuelController.ROUND_MS else (state.roundEndsAtMs - maxOf(now, state.countdownEndsAtMs)).coerceAtLeast(0)
    val secs = ceil(left / 1000.0).toInt()
    val label = stringResource(R.string.game_time_left)
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.32f)).padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) { contentDescription = label },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text("%d:%02d".format(secs / 60, secs % 60), color = if (secs <= 30) Color(0xFFFF8A80) else Color.White, fontWeight = FontWeight.Bold, fontSize = 17.sp)
    }
}

/** A trooper's lives and health, and the fuel of the own one's jetpack. */
@Composable
private fun TrooperCard(name: String, hp: Int, lives: Int, fuel: Double?, color: Color, modifier: Modifier, alignEnd: Boolean = false) = HealthCard(
    name, lives, hp / DuelState.MAX_HP.toFloat(), color, background = Color(0x992B1D4E), modifier, alignEnd,
    count = { Text("$hp", color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp) },
    below = {
        if (fuel != null) {
            // The jetpack's fuel.
            Spacer(Modifier.height(4.dp))
            val fuelLabel = stringResource(R.string.game_fuel)
            Box(
                Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Color.Black.copy(alpha = 0.35f))
                    .semantics { contentDescription = fuelLabel },
            ) {
                Box(Modifier.fillMaxHeight().fillMaxWidth(fuel.toFloat().coerceIn(0f, 1f)).clip(RoundedCornerShape(3.dp)).background(Brush.horizontalGradient(listOf(DuelColors.Flame, DuelColors.Gold))))
            }
        }
    },
)

private val WORDS = GameWords(title = R.string.game_title, howTo = R.string.game_how_to, invited = R.string.game_invited)

/** What decided the game when the time was up. */
@Composable
private fun scoreText(state: DuelState): String? = when {
    state.endReason != "time" -> null
    state.myLives != state.peerLives -> stringResource(R.string.game_by_lives, state.myLives, state.peerLives)
    else -> stringResource(R.string.game_by_health, state.myHp, state.peerHp)
}
