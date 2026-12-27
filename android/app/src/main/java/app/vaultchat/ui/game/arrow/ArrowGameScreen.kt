package app.vaultchat.ui.game.arrow

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.vaultchat.R
import app.vaultchat.ui.components.AppIcons
import app.vaultchat.domain.game.arrow.ArrowKind
import app.vaultchat.domain.game.arrow.DuelController
import app.vaultchat.domain.game.DuelPhase
import app.vaultchat.domain.game.GameLink
import app.vaultchat.domain.game.arrow.DuelState
import app.vaultchat.domain.game.arrow.HitPart
import app.vaultchat.domain.game.arrow.ArrowGameRepository
import app.vaultchat.domain.game.arrow.HitMark
import app.vaultchat.domain.game.arrow.Mover
import app.vaultchat.domain.game.arrow.Side
import app.vaultchat.domain.game.arrow.Vec
import app.vaultchat.domain.realtime.RealtimeSignals
import app.vaultchat.domain.treat.TreatKind
import app.vaultchat.ui.game.arrow3d.ArcherLook
import app.vaultchat.ui.game.arrow3d.DuelGlState
import app.vaultchat.ui.game.arrow3d.DuelGlView
import app.vaultchat.ui.game.arrow3d.MIN_FRAME_NS
import app.vaultchat.ui.game.arrow3d.Ready
import app.vaultchat.ui.game.arrow3d.Scene3d
import app.vaultchat.ui.game.arrow3d.Snapshot3d
import app.vaultchat.ui.game.arrow3d.Zoom
import app.vaultchat.ui.game.arrow3d.supports3d
import app.vaultchat.ui.game.drawDanger
import app.vaultchat.ui.treat.TreatStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil

/**
 * Holds one Arrow Duel across screen rotation. Its scope is not the ViewModel's: leaving the game when the screen
 * closes must still reach the server after the ViewModel is gone.
 */
class ArrowGameViewModel(repo: ArrowGameRepository, signals: RealtimeSignals?, link: GameLink?, connectionId: String, invite: Boolean) : ViewModel() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val controller = DuelController(repo, signals, link, scope) { SystemClock.elapsedRealtime() }

    init {
        controller.start(connectionId, invite)
    }

    override fun onCleared() {
        controller.close()
    }
}

/**
 * Arrow Duel (D-33): an original live archery game with a paired person, played sideways. Drag anywhere to draw the
 * bow (pull back, away from the other archer) and let go to shoot; each archer has 100 arrows. Since 2026-12-06 (owner)
 * the stick in the bottom-left corner walks the archer a few metres and, pushed up, fires its jetpack, to dodge.
 */
@Composable
fun ArrowGameScreen(viewModel: ArrowGameViewModel, peerName: String, acceptOnOpen: Boolean, onClose: () -> Unit, onBuckets: () -> Unit = {}) {
    val controller = viewModel.controller
    // Without what changes every frame: the cards, buttons and texts are then not made again 60 times a second.
    val steady = remember(controller) { controller.state.map { it.steady() }.distinctUntilChanged() }
    val state by steady.collectAsStateWithLifecycle(remember(controller) { controller.steadyNow() })
    val context = LocalContext.current
    LandscapeGameWindow(context)
    // The pictures of the 3D view are made while one waits for the other person, not when the game begins.
    LaunchedEffect(Unit) { if (supports3d(context)) withContext(Dispatchers.Default) { Ready.warm() } }

    // Played from the invite dialog: the invite is accepted as soon as it has loaded.
    var accepted by remember { mutableStateOf(false) }
    LaunchedEffect(state.phase) {
        if (acceptOnOpen && !accepted && state.phase == DuelPhase.INVITED) {
            accepted = true
            controller.accept()
        }
    }

    var confirmLeave by remember { mutableStateOf(false) }
    val running = state.phase == DuelPhase.PLAYING || state.phase == DuelPhase.COUNTDOWN
    fun close() {
        if (running) confirmLeave = true else onClose()
    }
    BackHandler(onBack = ::close)

    Box(Modifier.fillMaxSize().background(DuelColors.SkyTop)) {
        DuelField(controller, state)
        Hud(controller, state, peerName, onClose = ::close)
        Overlay(controller, state, peerName, onClose, onBuckets)
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(stringResource(R.string.game_leave_title)) },
            text = { Text(stringResource(R.string.game_leave_body, peerName)) },
            confirmButton = {
                TextButton(onClick = { confirmLeave = false; controller.leave(); onClose() }) { Text(stringResource(R.string.game_leave_confirm)) }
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

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** [steady] of the state right now, to begin with. */
private fun DuelController.steadyNow(): DuelState = state.value.steady()

/**
 * The state without what moves every frame (the field reads that by itself as it draws): the rest of the screen is made
 * again only when something on it changes (owner 2026-12-25, "60 frame krna hai smooth").
 */
private fun DuelState.steady() = copy(me = Mover(Vec(0.0, 0.0)), peerFeet = Vec(0.0, 0.0), peerFlying = false, arrows = emptyList())

/** The field, the archers and the arrows, redrawn every frame; dragging aims and shoots. */
@Composable
private fun DuelField(controller: DuelController, state: DuelState) {
    val field = state.field ?: return
    val gameId = state.game?.id
    val bodies = remember(gameId) { mapOf(Side.LEFT to ArcherBody(Side.LEFT), Side.RIGHT to ArcherBody(Side.RIGHT)) }
    val seenHits = remember(gameId) { mutableSetOf<HitMark>() }
    var frameNanos by remember { mutableLongStateOf(0L) }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragNow by remember { mutableStateOf(Offset.Zero) }
    // The stick (owner 2026-12-06): -1..1 each way on the screen, y downwards.
    var stick by remember { mutableStateOf(Offset.Zero) }
    val stickInset = with(LocalDensity.current) { 28.dp.toPx() }
    // Pinch to zoom (owner 2026-12-10): two fingers away from the stick stretch and move the picture.
    var zoom by remember(gameId) { mutableStateOf(Zoom.NONE) }
    // Walking animation for the other archer: how far it moved since the last frame.
    val lastPeerX = remember(gameId) { doubleArrayOf(Double.NaN) }
    var peerWalking by remember(gameId) { mutableStateOf(false) }
    val text = rememberTextMeasurer()
    val haptics = LocalHapticFeedback.current
    val headshot = stringResource(R.string.game_headshot)
    val lifeLost = stringResource(R.string.game_life_lost)
    // A lost life (owner 2026-12-04: 10 each): the archer falls, the "−1 life" rises, and it stands up again.
    val livesSeen = remember(gameId) { mutableStateMapOf<Side, Int>() }
    val lifeLostAtMs = remember(gameId) { mutableStateMapOf<Side, Long>() }
    val effects = rememberCoroutineScope()
    var lastHp by remember(gameId) { mutableStateOf(state.myHp) }
    // The 3D view (owner 2026-12-10) where the phone can draw it; the 2D drawing while it loads, and where it cannot.
    val context = LocalContext.current
    var use3d by remember { mutableStateOf(supports3d(context)) }
    val gl = remember(gameId) { DuelGlState<Snapshot3d>() }
    var sceneReady by remember(gameId) { mutableStateOf(false) }
    DisposableEffect(gl) {
        val main = Handler(Looper.getMainLooper())
        gl.onFailed = { main.post { use3d = false } }
        onDispose { gl.onFailed = null }
    }
    LaunchedEffect(gl, field, use3d) {
        if (!use3d || (gl.scene as? Scene3d)?.field == field) return@LaunchedEffect
        withContext(Dispatchers.Default) { gl.load(Scene3d(field)) }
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
                controller.tick()
                val px = controller.state.value.peerFeet.x
                peerWalking = !lastPeerX[0].isNaN() && kotlin.math.abs(px - lastPeerX[0]) > 0.004
                lastPeerX[0] = px
                bodies.values.forEach { it.step(dt, field) }
                frameNanos = now
            }
        }
    }
    // New hits knock the archers; the loser falls.
    LaunchedEffect(state.hits) {
        for (hit in state.hits) if (seenHits.add(hit)) bodies.getValue(hit.side).hit(hit.part, hit.push)
    }
    LaunchedEffect(state.myHp) {
        if (state.myHp < lastHp) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        lastHp = state.myHp
    }
    val mySide = state.mySide
    fun feetOf(side: Side): Vec = controller.state.value.let { if (side == mySide) it.me.feet else it.peerFeet }
    LaunchedEffect(gameId, state.myLives, state.peerLives) {
        for ((side, lives) in listOf(mySide to state.myLives, mySide.other to state.peerLives)) {
            val before = livesSeen[side]
            livesSeen[side] = lives
            if (before == null || lives >= before || lives == 0 || state.phase != DuelPhase.PLAYING) continue
            val body = bodies.getValue(side)
            val push = state.hits.lastOrNull { it.side == side }?.push ?: Vec(if (side == Side.LEFT) -1.0 else 1.0, 0.0)
            body.fall(feetOf(side), defaultAim(side), push, controller.nowMs() / 1000.0)
            lifeLostAtMs[side] = controller.nowMs()
            if (side == mySide) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            effects.launch {
                delay(STAND_UP_MS)
                // Not if the game ended meanwhile: then it stays down.
                if (controller.state.value.phase == DuelPhase.PLAYING) body.reset()
            }
        }
    }
    LaunchedEffect(state.phase, state.myHp, state.peerHp) {
        if (state.phase != DuelPhase.OVER) return@LaunchedEffect
        val t = controller.nowMs() / 1000.0
        for ((side, hp) in listOf(mySide to state.myHp, mySide.other to state.peerHp)) {
            if (hp > 0) continue
            val push = state.hits.lastOrNull { it.side == side }?.push ?: Vec(if (side == Side.LEFT) -1.0 else 1.0, 0.0)
            bodies.getValue(side).fall(feetOf(side), defaultAim(side), push, t)
        }
    }

    Box(Modifier.fillMaxSize()) {
        if (use3d) DuelGlView(gl, Modifier.fillMaxSize())
        Canvas(
            Modifier.fillMaxSize().pointerInput(gameId) {
                // Two fingers at once: one on the stick (bottom-left corner) walks and flies, another draws the bow.
                // Two fingers away from the stick pinch the picture instead (the drawn bow is let down, not shot).
                var stickId: PointerId? = null
                var aimId: PointerId? = null
                val free = LinkedHashMap<PointerId, Offset>()
                var pinching = false
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val w = size.width.toFloat()
                        val h = size.height.toFloat()
                        val base = stickBase(w, h, stickInset)
                        val radius = stickRadius(w, h)
                        // Where the free fingers were, for the pinch.
                        val before = free.values.take(2)
                        for (change in event.changes) {
                            val pos = change.position
                            val down = change.pressed && !change.previousPressed
                            val up = !change.pressed && change.previousPressed
                            when {
                                down && stickId == null && (pos - base).getDistance() <= radius * 2f -> {
                                    stickId = change.id
                                    stick = stickVector(pos, base, radius)
                                }
                                down && change.id != stickId -> {
                                    free[change.id] = pos
                                    if (free.size >= 2) {
                                        pinching = true
                                        aimId = null
                                        dragStart = null
                                    } else if (aimId == null && !pinching) {
                                        aimId = change.id
                                        dragStart = pos
                                        dragNow = pos
                                    }
                                }
                                change.id == stickId && change.pressed -> stick = stickVector(pos, base, radius)
                                change.id == stickId && up -> {
                                    stickId = null
                                    stick = Offset.Zero
                                }
                                change.pressed && change.id in free -> {
                                    free[change.id] = pos
                                    if (change.id == aimId) dragNow = pos
                                }
                                up && change.id in free -> {
                                    free.remove(change.id)
                                    if (free.isEmpty()) pinching = false
                                    if (change.id == aimId) {
                                        aimId = null
                                        val start = dragStart
                                        dragStart = null
                                        if (start != null) {
                                            val view = DuelView.of(w, h, mirror = mySide == Side.RIGHT)
                                            val (px, py) = view.pull(pos.x - start.x, pos.y - start.y)
                                            if (controller.shoot(px, py)) haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                    }
                                }
                            }
                            change.consume()
                        }
                        val after = free.values.take(2)
                        if (pinching && before.size == 2 && after.size == 2) {
                            val from = (before[0] + before[1]) / 2f
                            val to = (after[0] + after[1]) / 2f
                            val spread0 = (before[0] - before[1]).getDistance()
                            val spread1 = (after[0] - after[1]).getDistance()
                            if (spread0 > 1f) zoom = zoom.pinch(w, h, from.x, from.y, to.x, to.y, spread1 / spread0)
                        }
                        // The stick in the world's directions: the screen is mirrored for the archer on the right.
                        val walk = if (kotlin.math.abs(stick.x) < STICK_DEAD) 0.0 else stick.x.toDouble()
                        controller.steer(if (mySide == Side.RIGHT) -walk else walk, stick.y < -STICK_JET)
                    }
                }
            },
        ) {
            // Reading the frame time redraws this every frame.
            if (frameNanos == -1L) return@Canvas
            @Suppress("NAME_SHADOWING")
            val state = controller.state.value
            val now = controller.nowMs()
            val timeS = now / 1000.0
            // Only the drawing jolts, not what the fingers do.
            val shown = if (three) jolt(zoom, state, now, size.height) else zoom
            val view = DuelView.of(size.width, size.height, mirror = mySide == Side.RIGHT, zoom = shown)
            if (!three) {
                val z = zoom
                withTransform({
                    translate(z.tx, z.ty)
                    scale(z.z, z.z, Offset.Zero)
                }) { drawScenery(DuelView.of(size.width, size.height, mirror = mySide == Side.RIGHT), field, timeS) }
            }
            val looks = ArrayList<ArcherLook>(2)

            val start = dragStart
            val pull = start?.let { view.pull(dragNow.x - it.x, dragNow.y - it.y) }
            val power = pull?.let { (px, py) -> kotlin.math.sqrt(px * px + py * py).coerceAtMost(1.0) } ?: 0.0
            for (side in Side.entries) {
                val body = bodies.getValue(side)
                val mine = side == mySide
                val aim = when {
                    mine && pull != null && power >= DuelController.MIN_PULL -> Vec(-pull.first, -pull.second)
                    !mine -> state.arrows.lastOrNull { !it.mine }?.flight?.headingAt(0.0) ?: defaultAim(side)
                    else -> state.arrows.lastOrNull { it.mine }?.flight?.headingAt(0.0) ?: defaultAim(side)
                }
                val drawing = mine && pull != null && power >= DuelController.MIN_PULL
                val feet = feetOf(side)
                val airborne = feet.y > field.standOn(feet.x, feet.y) + 0.05
                val walking = if (mine) kotlin.math.abs(state.me.vx) > 0.1 else peerWalking
                val jet = if (mine) state.me.flying else state.peerFlying
                val pose = body.pose(feet, aim, if (drawing) power else 0.0, timeS, stride = if (walking && !airborne) 1.0 else 0.0, airborne = airborne || jet)
                val frozen = if (mine) now < state.frozenUntilMs else state.hits.any { it.side == side && it.kind == ArrowKind.ICE && now - it.atMs < ArrowKind.FREEZE_MS }
                if (three) {
                    looks += ArcherLook(side, pose, aim, mine, body.fallen, frozen, if (drawing) power else 0.0, if (drawing) state.selected else null, jet)
                } else {
                    drawArcher(view, pose, aim, if (mine) DuelColors.Me else DuelColors.Peer, body.fallen, frozen, drawing, timeS, body.flinch, if (drawing) state.selected else null, jet = jet)
                }
                if (mine && state.phase == DuelPhase.PLAYING && !body.fallen) {
                    val reload = controller.reloadLeftMs()
                    if (reload > 0) {
                        val iced = now < state.frozenUntilMs
                        val total = if (iced) ArrowKind.FREEZE_MS else DuelController.RELOAD_MS
                        drawReload(view, pose[ArcherBody.HEAD], (reload / total.toFloat()).coerceIn(0f, 1f), if (iced) DuelColors.of(ArrowKind.ICE) else Color.White)
                    }
                }
            }
            if (three) {
                gl.show(Snapshot3d(now, mySide == Side.RIGHT, looks, state.arrows, state.hits, shown))
            } else {
                drawArrows(view, state.arrows, now)
            }
            val struck = state.hits.lastOrNull { it.side == mySide && it.part != HitPart.MISS }?.let { now - it.atMs }
            drawDanger(struck, state.phase == DuelPhase.PLAYING && state.myHp in 1..30, now)
            for (hit in state.hits) drawHit(view, hit, now, text, headshot, effects = !three)
            for ((side, at) in lifeLostAtMs) {
                if (now - at < STAND_UP_MS + 600) drawLifeLost(view, feetOf(side), now - at, text, lifeLost)
            }
            if (state.phase == DuelPhase.PLAYING || state.phase == DuelPhase.COUNTDOWN) {
                drawStick(stickBase(size.width, size.height, stickInset), stickRadius(size.width, size.height), stick, state.me.fuel.toFloat())
            }
            if (start != null && pull != null && state.phase == DuelPhase.PLAYING && power >= DuelController.MIN_PULL) {
                drawAim(view, controller.preview(pull.first, pull.second), start, dragNow, power.toFloat(), DuelColors.of(state.selected))
            }
        }
        if (zoom.zoomed) {
            // Back to the whole field.
            Box(
                Modifier.align(Alignment.CenterEnd).safeDrawingPadding().padding(end = 12.dp).size(44.dp)
                    .clip(RoundedCornerShape(22.dp)).background(Color.Black.copy(alpha = 0.45f))
                    .border(1.5.dp, Color.White.copy(alpha = 0.6f), RoundedCornerShape(22.dp))
                    .clickable { zoom = Zoom.NONE },
                contentAlignment = Alignment.Center,
            ) { Text("1×", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp) }
        }
    }
}

/** [zoom] with the picture jolted when this archer is struck or a bomb bursts (2026-12-24). */
private fun jolt(zoom: Zoom, state: DuelState, now: Long, height: Float): Zoom {
    val struck = state.hits.lastOrNull { it.side == state.mySide && it.part != HitPart.MISS }?.let { 1f - (now - it.atMs) / 280f } ?: 0f
    val bomb = state.arrows.filter { it.kind == ArrowKind.BOMB }
        .map { (now - it.startMs) / 1000.0 - it.flight.duration }
        .filter { it in 0.0..0.4 }.maxOfOrNull { 1f - (it / 0.4).toFloat() } ?: 0f
    val k = maxOf(struck, bomb).coerceIn(0f, 1f).let { it * it } * height * 0.012f * zoom.z
    if (k < 0.5f) return zoom
    return zoom.copy(tx = zoom.tx + k * kotlin.math.sin(now * 0.09).toFloat(), ty = zoom.ty + k * kotlin.math.cos(now * 0.113).toFloat())
}

private fun defaultAim(side: Side) = Vec(if (side == Side.LEFT) 0.94 else -0.94, 0.34)

/** The stick's size: about an eighth of the short side. */
private fun stickRadius(width: Float, height: Float) = kotlin.math.min(width, height) * 0.13f

/** The stick's middle, in the bottom-left corner. */
private fun stickBase(width: Float, height: Float, inset: Float): Offset {
    val r = stickRadius(width, height)
    return Offset(inset + r * 1.25f, height - inset - r * 1.25f)
}

/** Where a finger at [pos] holds the stick: -1..1 each way, at most 1 long. */
private fun stickVector(pos: Offset, base: Offset, radius: Float): Offset {
    val v = (pos - base) / radius
    val len = v.getDistance()
    return if (len > 1f) v / len else v
}

/** Below this the stick does not walk; pushed up past [STICK_JET] it fires the jetpack. */
private const val STICK_DEAD = 0.2f
private const val STICK_JET = 0.45f

/** The stick: a ring with the jetpack's fuel around it, the knob where the finger holds it, and an up mark. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStick(base: Offset, radius: Float, stick: Offset, fuel: Float) {
    drawCircle(Color.Black.copy(alpha = 0.34f), radius, base)
    drawCircle(Color.White.copy(alpha = 0.6f), radius, base, style = Stroke(radius * 0.05f))
    // Fuel, clockwise from the top.
    drawArc(
        Color(0xFFFF9F1C).copy(alpha = 0.9f),
        startAngle = -90f,
        sweepAngle = 360f * fuel.coerceIn(0f, 1f),
        useCenter = false,
        topLeft = base - Offset(radius * 1.12f, radius * 1.12f),
        size = androidx.compose.ui.geometry.Size(radius * 2.24f, radius * 2.24f),
        style = Stroke(radius * 0.09f, cap = StrokeCap.Round),
    )
    // A small flame mark at the top: push up to fly.
    val top = base + Offset(0f, -radius * 0.7f)
    drawCircle(Color(0xFFFFD34D).copy(alpha = 0.55f), radius * 0.09f, top)
    drawCircle(Color.White.copy(alpha = 0.55f), radius * 0.42f, base + stick * (radius * 0.6f))
}

/** The server's treat for a won duel whose draw came up empty. */
private const val EMPTY_DRAW = "empty"

/** How long an archer stays down after losing a life. */
private const val STAND_UP_MS = 1_600L

/**
 * The time, read again ten times a second: the countdown and the arrows' waits change with it while the game's state
 * stays the same.
 */
@Composable
private fun ticking(controller: DuelController): Long {
    var now by remember { mutableLongStateOf(controller.nowMs()) }
    LaunchedEffect(controller) {
        while (true) {
            delay(100)
            now = controller.nowMs()
        }
    }
    return now
}

/** Health, arrows left, the wind, and the arrow picker. */
@Composable
private fun Hud(controller: DuelController, state: DuelState, peerName: String, onClose: () -> Unit) {
    if (state.field == null) return
    // Re-reads the arrows' waits as they run down.
    ticking(controller)
    Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            IconButton(onClick = onClose, modifier = Modifier.size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f))) {
                Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.game_close), tint = Color.White)
            }
            Spacer(Modifier.width(10.dp))
            HealthCard(stringResource(R.string.game_you), state.myHp, state.myLives, state.myArrows, DuelColors.Me, Modifier.weight(1f))
            WindBadge(state.field.wind, mirror = state.mySide == Side.RIGHT, modifier = Modifier.padding(horizontal = 12.dp))
            HealthCard(peerName, state.peerHp, state.peerLives, state.peerArrows, DuelColors.Peer, Modifier.weight(1f), alignEnd = true)
        }
        if (state.phase == DuelPhase.PLAYING || state.phase == DuelPhase.COUNTDOWN) {
            Column(Modifier.align(Alignment.BottomCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                if (state.myArrows == 0) {
                    Text(
                        stringResource(R.string.game_out_of_arrows),
                        color = Color.White,
                        fontSize = 13.sp,
                        modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = 0.4f)).padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                } else {
                    ArrowPicker(controller, state)
                }
            }
        }
    }
}

@Composable
private fun HealthCard(name: String, hp: Int, lives: Int, arrows: Int, color: Color, modifier: Modifier, alignEnd: Boolean = false) {
    Column(
        modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xCC2B1D4E)).border(2.dp, color.copy(alpha = 0.7f), RoundedCornerShape(16.dp))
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
            Text(stringResource(R.string.game_arrows_left, arrows), color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp)
        }
        Spacer(Modifier.height(6.dp))
        val fraction = (hp / DuelState.MAX_HP.toFloat()).coerceIn(0f, 1f)
        Box(Modifier.fillMaxWidth().height(12.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = 0.35f)).border(1.5.dp, Color.White.copy(alpha = 0.5f), RoundedCornerShape(6.dp))) {
            Box(
                Modifier.fillMaxHeight().fillMaxWidth(fraction).align(if (alignEnd) Alignment.CenterEnd else Alignment.CenterStart)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Brush.verticalGradient(if (fraction < 0.3f) listOf(Color(0xFFFF8A80), Color(0xFFE53935)) else listOf(Color.White.copy(alpha = 0.55f).compositeOver(color), color))),
            )
        }
        Text("$hp", color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp)
    }
}

@Composable
private fun WindBadge(wind: Double, mirror: Boolean, modifier: Modifier) {
    val toRight = (wind > 0) != mirror
    val arrow = when {
        wind == 0.0 -> "·"
        toRight -> "→"
        else -> "←"
    }
    Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.game_wind), color = Color.White.copy(alpha = 0.75f), fontSize = 11.sp)
        Text("$arrow ${"%.1f".format(kotlin.math.abs(wind))}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp)
    }
}

/** Normal, fire, ice, lightning, axe and bomb; a special one shows its wait as a shrinking shade. */
@Composable
private fun ArrowPicker(controller: DuelController, state: DuelState) {
    Row(
        Modifier.clip(RoundedCornerShape(22.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (kind in ArrowKind.entries) {
            val wait = controller.cooldownLeftMs(kind)
            val selected = state.selected == kind
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.widthIn(min = 48.dp)) {
                Box(
                    Modifier.size(44.dp).clip(CircleShape)
                        .background(DuelColors.of(kind).copy(alpha = if (selected) 0.45f else 0.18f))
                        .border(if (selected) 2.dp else 1.dp, if (selected) Color.White else Color.White.copy(alpha = 0.3f), CircleShape)
                        .clickable { controller.select(kind) },
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.size(34.dp)) {
                        // A small arrow pointing up and right, drawn like the ones on the field.
                        drawArrow(DuelView.icon(size.width, size.height), Vec(0.32, 0.32), Vec(1.0, 1.0), kind, spin = 0.6)
                        if (wait > 0) {
                            drawArc(
                                Color.Black.copy(alpha = 0.6f),
                                startAngle = -90f,
                                sweepAngle = 360f * (wait / kind.cooldownMs.toFloat()),
                                useCenter = true,
                            )
                        }
                    }
                }
                Text(stringResource(kindName(kind)), color = Color.White, fontSize = 10.sp)
            }
        }
    }
}

private fun kindName(kind: ArrowKind): Int = when (kind) {
    ArrowKind.NORMAL -> R.string.game_arrow_normal
    ArrowKind.FIRE -> R.string.game_arrow_fire
    ArrowKind.ICE -> R.string.game_arrow_ice
    ArrowKind.LIGHTNING -> R.string.game_arrow_lightning
    ArrowKind.AXE -> R.string.game_arrow_axe
    ArrowKind.BOMB -> R.string.game_arrow_bomb
}

/** Loading, waiting, the invite, the countdown and the result, over the field. */
@Composable
private fun Overlay(controller: DuelController, state: DuelState, peerName: String, onClose: () -> Unit, onBuckets: () -> Unit) {
    val now = ticking(controller)
    when (state.phase) {
        DuelPhase.PLAYING -> return
        DuelPhase.COUNTDOWN -> {
            val left = ceil((state.countdownEndsAtMs - now) / 1000.0).toInt().coerceAtLeast(1)
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "$left",
                        color = DuelColors.Gold,
                        fontSize = 84.sp,
                        fontWeight = FontWeight.Black,
                        style = TextStyle(shadow = Shadow(DuelColors.Outline, Offset(0f, 6f), 2f)),
                    )
                    Text(stringResource(R.string.arrow_duel_how_to), color = Color.White, fontSize = 15.sp, textAlign = TextAlign.Center)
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
            Text(stringResource(R.string.arrow_duel_title), color = DuelColors.Sun, fontWeight = FontWeight.Black, fontSize = 22.sp)
            when (state.phase) {
                DuelPhase.LOADING -> CircularProgressIndicator(color = Color.White, strokeCap = StrokeCap.Round)
                DuelPhase.WAITING_FOR_PEER -> {
                    Message(stringResource(R.string.game_waiting, peerName))
                    CircularProgressIndicator(color = Color.White, strokeCap = StrokeCap.Round)
                    Choices(secondary = stringResource(R.string.game_cancel) to { controller.leave(); onClose() })
                }
                DuelPhase.INVITED -> {
                    Message(stringResource(R.string.arrow_duel_invited, peerName))
                    Choices(
                        primary = stringResource(R.string.game_play) to { controller.accept() },
                        secondary = stringResource(R.string.game_not_now) to { controller.leave(); onClose() },
                    )
                }
                DuelPhase.FAILED -> {
                    Message(stringResource(R.string.game_failed))
                    Choices(secondary = stringResource(R.string.game_close) to onClose)
                }
                DuelPhase.OVER -> {
                    Text(resultTitle(state, peerName), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 20.sp, textAlign = TextAlign.Center)
                    resultDetail(state, peerName)?.let { Message(it) }
                    // What the loser now owes (D-34), with a way to the buckets.
                    val treat = TreatKind.fromWire(state.game?.treat)
                    if (state.game?.treat == EMPTY_DRAW && state.youWon != null) {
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
                    if (treat != null && state.youWon != null) {
                        val name = stringResource(TreatStyle.name(treat))
                        Row(
                            Modifier.clip(RoundedCornerShape(16.dp)).background(TreatStyle.color(treat).copy(alpha = 0.22f))
                                .clickable(onClick = onBuckets).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(TreatStyle.icon(treat), contentDescription = null, tint = TreatStyle.color(treat), modifier = Modifier.size(26.dp))
                            Text(
                                if (state.youWon == true) stringResource(R.string.game_treat_won, peerName, name) else stringResource(R.string.game_treat_lost, peerName, name),
                                color = Color.White,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(stringResource(R.string.game_open_buckets) + " ›", color = TreatStyle.color(treat), fontSize = 13.sp)
                        }
                    }
                    Choices(
                        primary = stringResource(R.string.game_play_again) to { controller.rematch() },
                        secondary = stringResource(R.string.game_close) to onClose,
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
private fun resultTitle(state: DuelState, peerName: String): String = when (state.endReason) {
    "declined" -> stringResource(R.string.game_declined, peerName)
    "cancelled" -> stringResource(R.string.game_cancelled)
    "expired" -> stringResource(R.string.game_expired, peerName)
    "idle" -> stringResource(R.string.game_idle)
    else -> when (state.youWon) {
        true -> stringResource(R.string.game_you_win)
        false -> stringResource(R.string.game_peer_wins, peerName)
        null -> stringResource(R.string.game_draw)
    }
}

@Composable
private fun resultDetail(state: DuelState, peerName: String): String? = when (state.endReason) {
    "left" -> if (state.youWon == true) stringResource(R.string.game_peer_left, peerName) else stringResource(R.string.game_you_left)
    "arrows" -> if (state.myLives != state.peerLives) stringResource(R.string.arrow_duel_by_lives, state.myLives, state.peerLives)
    else stringResource(R.string.arrow_duel_by_health, state.myHp, state.peerHp)
    else -> null
}
