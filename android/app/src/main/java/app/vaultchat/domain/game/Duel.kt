package app.vaultchat.domain.game

import app.vaultchat.domain.realtime.RealtimeSignal
import app.vaultchat.domain.realtime.RealtimeSignals
import app.vaultchat.domain.realtime.pollWithSignals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.random.Random

enum class GameStatus { INVITED, PLAYING, OVER }

/** A game as the server describes it to this user (docs/14 §13). */
data class GameInfo(
    val id: String,
    val connectionId: String,
    val status: GameStatus,
    val invitedByYou: Boolean,
    val seed: Int,
    val yourHp: Int,
    val peerHp: Int,
    val peerUsername: String,
    /** Lives each has left (10 at the start, owner 2026-12-04); health at 0 costs one and refills. */
    val yourLives: Int = LIVES,
    val peerLives: Int = LIVES,
    /** True: you won; false: they won; null: running, or ended without a winner (a draw too). */
    val youWon: Boolean?,
    /** "won", "time", "left", "declined", "cancelled", "expired", "idle", or null. */
    val endReason: String?,
    /** What the loser owes the winner (D-34): "party", "date", "gift" or "empty"; null otherwise. */
    val treat: String? = null,
) {
    companion object {
        /** Lives per player per game (the server's GAME.livesPerPlayer). */
        const val LIVES = 10
    }
}

sealed interface GameResult<out T> {
    data class Ok<T>(val value: T) : GameResult<T>
    /** [code]: the API error code, null for no connection. */
    data class Failed(val code: String?) : GameResult<Nothing>
}

/** The server side of the game (backend/src/routes/games.ts): inviting, accepting and leaving. */
interface GameRepository {
    suspend fun current(connectionId: String): GameResult<GameInfo?>
    suspend fun invite(connectionId: String): GameResult<GameInfo>
    suspend fun accept(gameId: String): GameResult<GameInfo>
    suspend fun leave(gameId: String): GameResult<GameInfo>
}

/** Sends this phone's game frames over the live connection (docs/14 §10); false when it is not connected. */
fun interface GameLink {
    fun send(type: String, data: Map<String, Any>): Boolean
}

enum class DuelPhase { LOADING, WAITING_FOR_PEER, INVITED, COUNTDOWN, PLAYING, OVER, FAILED }

/** The two sticks as the screen reads them: x to the right, y upwards, each -1..1. */
data class Sticks(
    val moveX: Double = 0.0,
    val moveY: Double = 0.0,
    val aimX: Double = 0.0,
    val aimY: Double = 0.0,
    /** The right stick is held. */
    val aiming: Boolean = false,
)

/** A bullet struck something at [at]: a block ([side] null) or a soldier, for the sparks and the damage numbers. */
data class Impact(val at: Vec, val atMs: Long, val side: Side? = null, val part: HitPart? = null, val damage: Int = 0)

data class DuelState(
    val phase: DuelPhase = DuelPhase.LOADING,
    val game: GameInfo? = null,
    val arena: Arena? = null,
    /** This phone's soldier: the inviter starts on the left. */
    val mySide: Side = Side.LEFT,
    val myHp: Int = MAX_HP,
    val peerHp: Int = MAX_HP,
    val myLives: Int = GameInfo.LIVES,
    val peerLives: Int = GameInfo.LIVES,
    val peerUsername: String = "",
    val me: Soldier = Soldier(Arena.SPAWN_X, 0.0),
    /** Aim in radians (0: right, π/2: up). */
    val myAim: Double = 0.0,
    val peer: Soldier = Soldier(Arena.WIDTH - Arena.SPAWN_X, 0.0),
    val peerAim: Double = PI,
    val peerWeapon: Weapon = Weapon.PISTOL,
    val weapon: Weapon = Weapon.PISTOL,
    /** Rounds left in each gun's magazine. */
    val ammo: Map<Weapon, Int> = Weapon.entries.associateWith { it.magazine },
    /** Reloading [weapon] until then; 0 when not. */
    val reloadUntilMs: Long = 0,
    val myLastShotMs: Long = 0,
    val peerLastShotMs: Long = 0,
    val bullets: List<Bullet> = emptyList(),
    val impacts: List<Impact> = emptyList(),
    /** Down after losing a life until then (then back at the start). */
    val myDownUntilMs: Long = 0,
    val peerDownUntilMs: Long = 0,
    val countdownEndsAtMs: Long = 0,
    /** When the time is up (this phone's clock). */
    val roundEndsAtMs: Long = 0,
    val youWon: Boolean? = null,
    val endReason: String? = null,
) {
    fun myDown(nowMs: Long) = nowMs < myDownUntilMs
    fun peerDown(nowMs: Long) = nowMs < peerDownUntilMs

    companion object {
        const val MAX_HP = 100
    }
}

/**
 * One Jet Duel on this phone (D-33, guns and jetpacks since 2026-12-05): real time. This phone moves its own soldier
 * and flies its own bullets; it sends where it is about 15 times a second and each shot as it leaves the gun, and
 * claims a hit when one of its bullets strikes the other soldier. The server keeps the health and the lives and tells
 * both phones. The other soldier is drawn from its last reported place, carried forward by its speed.
 */
class DuelController(
    private val repo: GameRepository,
    private val signals: RealtimeSignals?,
    private val link: GameLink?,
    private val scope: CoroutineScope,
    val nowMs: () -> Long,
    private val random: Random = Random.Default,
) {
    private val _state = MutableStateFlow(DuelState())
    val state: StateFlow<DuelState> = _state.asStateFlow()

    private var connectionId: String? = null
    private var seq = 0
    private var watcher: Job? = null
    private var listener: Job? = null
    private var started = false
    private var lastFrameMs = 0L
    private var lastSentMs = 0L
    /** The other soldier's last report: where, how fast, and when it arrived. */
    private var peerReport: Soldier? = null
    private var peerReportMs = 0L
    /** Waiting to come back at the start after losing a life. */
    private var respawnPending = false

    /** Opens the game on [connectionId]: [invite] sends a new invite unless one is already running. */
    fun start(connectionId: String, invite: Boolean) {
        if (started) return
        started = true
        this.connectionId = connectionId
        scope.launch {
            val existing = (repo.current(connectionId) as? GameResult.Ok)?.value
            val game = when {
                existing != null && existing.status != GameStatus.OVER -> existing
                invite -> when (val r = repo.invite(connectionId)) {
                    is GameResult.Ok -> r.value
                    is GameResult.Failed -> return@launch fail()
                }
                else -> existing ?: return@launch fail()
            }
            apply(game)
            listen()
            watch(connectionId)
        }
    }

    /** Accepts the invite on screen. */
    fun accept() {
        val game = _state.value.game ?: return
        if (game.status != GameStatus.INVITED || game.invitedByYou) return
        scope.launch {
            when (val r = repo.accept(game.id)) {
                is GameResult.Ok -> apply(r.value)
                is GameResult.Failed -> refresh()
            }
        }
    }

    /** Invites the same person again after a game ended. */
    fun rematch() {
        val id = connectionId ?: return
        val s = _state.value
        if (s.phase != DuelPhase.OVER && s.phase != DuelPhase.FAILED) return
        scope.launch {
            when (val r = repo.invite(id)) {
                is GameResult.Ok -> apply(r.value)
                // They invited first: join theirs.
                is GameResult.Failed -> refresh()
            }
            if (watcher?.isActive != true) watch(id)
        }
    }

    /** Leaves (or declines, or withdraws the invite); the other person wins a running game. */
    fun leave() {
        val game = _state.value.game ?: return
        if (game.status == GameStatus.OVER) return
        scope.launch { (repo.leave(game.id) as? GameResult.Ok)?.let { apply(it.value) } }
    }

    /** Switches between the pistol and the rifle (a reload in progress stops). */
    fun switchWeapon() {
        _state.update { s ->
            val next = if (s.weapon == Weapon.PISTOL) Weapon.RIFLE else Weapon.PISTOL
            s.copy(weapon = next, reloadUntilMs = if (s.ammo.getValue(next) == 0) nowMs() + next.reloadMs else 0)
        }
    }

    /** Reloads the gun in hand, unless it is full or already reloading. */
    fun reload() {
        val now = nowMs()
        _state.update { s ->
            if (s.reloadUntilMs > now || s.ammo.getValue(s.weapon) == s.weapon.magazine) s else s.copy(reloadUntilMs = now + s.weapon.reloadMs)
        }
    }

    /** Milliseconds of reloading left; 0 when the gun is ready. */
    fun reloadLeftMs(): Long = (_state.value.reloadUntilMs - nowMs()).coerceAtLeast(0)

    /**
     * One frame: moves this soldier by the [sticks], fires while the right stick is pushed far, moves the bullets and
     * the other soldier, and sends this soldier's place now and then. Called by the screen every frame.
     */
    fun frame(sticks: Sticks) {
        val now = nowMs()
        val dt = if (lastFrameMs == 0L) 1.0 / 60 else ((now - lastFrameMs) / 1000.0).coerceIn(0.0, 0.1)
        val previous = if (lastFrameMs == 0L) now else lastFrameMs
        lastFrameMs = now
        val begin = _state.value
        if (begin.phase == DuelPhase.COUNTDOWN && now >= begin.countdownEndsAtMs) _state.update { it.copy(phase = DuelPhase.PLAYING) }
        val s0 = _state.value
        val arena = s0.arena ?: return
        val live = s0.phase == DuelPhase.COUNTDOWN || s0.phase == DuelPhase.PLAYING

        var s = s0
        if (live) {
            // Back at the start after losing a life, with full tanks and magazines.
            if (respawnPending && now >= s.myDownUntilMs) {
                respawnPending = false
                val at = arena.spawn(s.mySide)
                s = s.copy(me = Soldier(at.x, at.y, onGround = true), ammo = Weapon.entries.associateWith { it.magazine }, reloadUntilMs = 0)
            }
            val down = s.myDown(now)
            // A soldier who is down lies still (it still falls to the ground).
            val me = (if (down) s.me.copy(vx = 0.0) else s.me).step(dt, if (down) 0.0 else sticks.moveX, !down && sticks.moveY > FLY_STICK, arena)
            val aim = when {
                down -> s.myAim
                sticks.aiming && hypot(sticks.aimX, sticks.aimY) > AIM_STICK -> atan2(sticks.aimY, sticks.aimX)
                // Without aiming, the soldier faces the way it walks.
                sticks.moveX > 0.3 && abs(s.myAim) > PI / 2 -> 0.0
                sticks.moveX < -0.3 && abs(s.myAim) < PI / 2 -> PI
                else -> s.myAim
            }
            s = s.copy(me = me, myAim = aim)
            // A finished reload fills the magazine.
            if (s.reloadUntilMs in 1..now) s = s.copy(reloadUntilMs = 0, ammo = s.ammo + (s.weapon to s.weapon.magazine))
            if (s.phase == DuelPhase.PLAYING && !down && sticks.aiming && hypot(sticks.aimX, sticks.aimY) > FIRE_STICK) s = fire(s, now)
        }
        s = s.copy(peer = peerNow(s, now, dt))
        s = moveBullets(s, previous, now)
        s = s.copy(impacts = s.impacts.filter { now - it.atMs < KEEP_IMPACT_MS })
        _state.value = s

        if (live && now - lastSentMs >= SEND_EVERY_MS) {
            lastSentMs = now
            val game = s.game ?: return
            val me = s.me
            var flags = 0
            if (me.flying) flags = flags or FLAG_FLYING
            if (s.weapon == Weapon.RIFLE) flags = flags or FLAG_RIFLE
            if (me.onGround) flags = flags or FLAG_GROUND
            link?.send("game.move", mapOf("gameId" to game.id, "x" to round2(me.x), "y" to round2(me.y), "vx" to round2(me.vx), "vy" to round2(me.vy), "aim" to round2(s.myAim), "f" to flags))
        }
    }

    private fun fire(s: DuelState, now: Long): DuelState {
        val game = s.game ?: return s
        val weapon = s.weapon
        val ammo = s.ammo.getValue(weapon)
        if (s.reloadUntilMs > now || now - s.myLastShotMs < weapon.gapMs) return s
        if (ammo <= 0) return s.copy(reloadUntilMs = now + weapon.reloadMs)
        val from = Soldier.muzzle(s.me.feet, s.myAim)
        // A barrel poking into a wall stops the bullet at once (moveBullets).
        val angle = s.myAim + (random.nextDouble() * 2 - 1) * weapon.spread
        val n = ++seq
        val bullet = Bullet(n, mine = true, weapon = weapon, from = from, angle = angle, startMs = now)
        link?.send("game.fire", mapOf("gameId" to game.id, "seq" to n, "x" to round2(from.x), "y" to round2(from.y), "angle" to round4(angle), "weapon" to weapon.wire))
        val left = ammo - 1
        return s.copy(
            bullets = (s.bullets + bullet).takeLast(MAX_BULLETS),
            ammo = s.ammo + (weapon to left),
            myLastShotMs = now,
            // An empty magazine reloads by itself.
            reloadUntilMs = if (left == 0) now + weapon.reloadMs else s.reloadUntilMs,
        )
    }

    /** Moves each bullet from where it was at [fromMs] to where it is at [toMs]; one that strikes something stops. */
    private fun moveBullets(s: DuelState, fromMs: Long, toMs: Long): DuelState {
        val arena = s.arena ?: return s
        val game = s.game
        val kept = ArrayList<Bullet>(s.bullets.size)
        val impacts = s.impacts.toMutableList()
        for (b in s.bullets) {
            val t0 = (fromMs - b.startMs).coerceAtLeast(0) / 1000.0
            val t1 = ((toMs - b.startMs) / 1000.0).coerceAtMost(b.weapon.lifeS)
            if (t0 >= b.weapon.lifeS) continue
            val a = b.at(t0)
            val z = b.at(t1)
            val wall = arena.firstBlock(a, z)
            // My bullets strike the other soldier; theirs strike mine (only the sparks: the server says the damage).
            val targetSide = if (b.mine) s.mySide.other else s.mySide
            val target = if (b.mine) s.peer.feet else s.me.feet
            val targetDown = if (b.mine) s.peerDown(toMs) else s.myDown(toMs)
            val hit = if (targetDown || s.phase != DuelPhase.PLAYING) null else Soldier.hitTest(target, a, z)
            when {
                hit != null && (wall == null || hit.first <= wall) -> {
                    val at = a + (z - a) * hit.first
                    val part = hit.second
                    impacts += Impact(at, toMs, targetSide, part, if (b.mine) b.weapon.damage(part) else 0)
                    if (b.mine && game != null) link?.send("game.hit", mapOf("gameId" to game.id, "seq" to b.seq, "part" to part.wire))
                }
                wall != null -> impacts += Impact(a + (z - a) * wall, toMs)
                t1 >= b.weapon.lifeS -> Unit
                else -> kept += b
            }
        }
        return s.copy(bullets = kept, impacts = impacts.takeLast(MAX_IMPACTS))
    }

    /** The other soldier: its last report carried forward a little, eased in so it does not jump. */
    private fun peerNow(s: DuelState, now: Long, dt: Double): Soldier {
        val report = peerReport ?: return s.peer
        val ahead = ((now - peerReportMs) / 1000.0).coerceAtMost(MAX_AHEAD_S)
        val tx = (report.x + report.vx * ahead).coerceIn(0.0, Arena.WIDTH)
        val ty = (report.y + report.vy * ahead).coerceIn(0.0, Arena.HEIGHT)
        val shown = s.peer
        if (hypot(tx - shown.x, ty - shown.y) > SNAP_M) return report.copy(x = tx, y = ty)
        val k = (dt * EASE).coerceAtMost(1.0)
        return report.copy(x = shown.x + (tx - shown.x) * k, y = shown.y + (ty - shown.y) * k)
    }

    private fun listen() {
        val live = signals ?: return
        listener?.cancel()
        listener = scope.launch {
            live.signals.collect { signal ->
                val game = _state.value.game ?: return@collect
                when (signal) {
                    is RealtimeSignal.GameMove -> if (signal.gameId == game.id) {
                        peerReport = Soldier(signal.x, signal.y, signal.vx, signal.vy, onGround = signal.f and FLAG_GROUND != 0, flying = signal.f and FLAG_FLYING != 0)
                        peerReportMs = nowMs()
                        _state.update { it.copy(peerAim = signal.aim, peerWeapon = if (signal.f and FLAG_RIFLE != 0) Weapon.RIFLE else Weapon.PISTOL) }
                    }
                    is RealtimeSignal.GameFire -> if (signal.gameId == game.id) {
                        val now = nowMs()
                        val bullet = Bullet(signal.seq, mine = false, weapon = Weapon.fromWire(signal.weapon), from = Vec(signal.x, signal.y), angle = signal.angle, startMs = now)
                        _state.update {
                            if (it.bullets.any { b -> !b.mine && b.seq == signal.seq }) it
                            else it.copy(bullets = (it.bullets + bullet).takeLast(MAX_BULLETS), peerLastShotMs = now, peerAim = signal.angle)
                        }
                    }
                    is RealtimeSignal.GameHit -> if (signal.gameId == game.id) {
                        if (signal.target == "you") setMine(signal.hp, signal.lives) else setPeer(signal.hp, signal.lives)
                    }
                    else -> Unit
                }
            }
        }
    }

    /** This user's health and lives from the server; a lost life puts the soldier down for a moment. */
    private fun setMine(hp: Int, lives: Int) {
        val now = nowMs()
        _state.update { s ->
            val lost = lives < s.myLives && lives > 0 && s.phase != DuelPhase.OVER
            if (lost) respawnPending = true
            s.copy(myHp = hp, myLives = lives, myDownUntilMs = if (lost) now + RESPAWN_MS else s.myDownUntilMs)
        }
    }

    private fun setPeer(hp: Int, lives: Int) {
        val now = nowMs()
        _state.update { s ->
            val lost = lives < s.peerLives && lives > 0 && s.phase != DuelPhase.OVER
            s.copy(peerHp = hp, peerLives = lives, peerDownUntilMs = if (lost) now + RESPAWN_MS else s.peerDownUntilMs)
        }
    }

    private fun watch(connectionId: String) {
        watcher?.cancel()
        watcher = scope.launch {
            pollWithSignals(
                signals = signals,
                matches = { it is RealtimeSignal.GameChanged && it.connectionId == connectionId },
                pollMs = POLL_MS,
                signalledPollMs = SIGNALLED_POLL_MS,
            ) {
                // Kept up after the end too, so a new invite on this connection ("Play again") shows here.
                refresh()
                true
            }
        }
    }

    private suspend fun refresh() {
        val id = connectionId ?: return
        val r = repo.current(id) as? GameResult.Ok ?: return
        val game = r.value
        if (game != null) {
            apply(game)
        } else if (_state.value.game != null) {
            // The server forgot the game (it ended a while ago, or the server restarted).
            _state.update { it.copy(phase = DuelPhase.OVER, endReason = it.endReason ?: "expired") }
        }
    }

    private fun apply(game: GameInfo) {
        val now = nowMs()
        val before = _state.value
        val fresh = before.game?.id != game.id
        if (fresh) {
            peerReport = null
            respawnPending = false
            seq = 0
        }
        _state.update { s ->
            // A new game on the same connection (after the last one ended) starts clean.
            val base = if (fresh) DuelState(phase = s.phase) else s
            val arena = if (fresh || s.arena == null) Arena.fromSeed(game.seed) else s.arena
            val mySide = if (game.invitedByYou) Side.LEFT else Side.RIGHT
            val phase = when (game.status) {
                GameStatus.INVITED -> if (game.invitedByYou) DuelPhase.WAITING_FOR_PEER else DuelPhase.INVITED
                GameStatus.PLAYING -> when (s.phase) {
                    DuelPhase.PLAYING -> DuelPhase.PLAYING
                    DuelPhase.COUNTDOWN -> if (now >= s.countdownEndsAtMs) DuelPhase.PLAYING else DuelPhase.COUNTDOWN
                    else -> DuelPhase.COUNTDOWN
                }
                GameStatus.OVER -> DuelPhase.OVER
            }
            // The countdown runs here from when this phone first saw the game start, so it never ends before the
            // server's (which started first); no clocks need to agree.
            val starting = phase == DuelPhase.COUNTDOWN && (fresh || s.phase != DuelPhase.COUNTDOWN)
            val countdownEnds = if (starting) now + COUNTDOWN_MS else base.countdownEndsAtMs
            val spawnMe = arena.spawn(mySide)
            val spawnPeer = arena.spawn(mySide.other)
            val placed = fresh || base.game?.status == GameStatus.INVITED && game.status == GameStatus.PLAYING
            // A life lost while a signal was missed still puts the soldier down.
            val myLost = !fresh && game.yourLives < s.myLives && game.yourLives > 0 && game.status == GameStatus.PLAYING
            val peerLost = !fresh && game.peerLives < s.peerLives && game.peerLives > 0 && game.status == GameStatus.PLAYING
            if (myLost) respawnPending = true
            base.copy(
                phase = phase,
                game = game,
                arena = arena,
                mySide = mySide,
                myHp = game.yourHp,
                peerHp = game.peerHp,
                myLives = game.yourLives,
                peerLives = game.peerLives,
                peerUsername = game.peerUsername,
                me = if (placed) Soldier(spawnMe.x, spawnMe.y, onGround = true) else base.me,
                myAim = if (placed) (if (mySide == Side.LEFT) 0.0 else PI) else base.myAim,
                peer = if (placed) Soldier(spawnPeer.x, spawnPeer.y, onGround = true) else base.peer,
                peerAim = if (placed) (if (mySide == Side.LEFT) PI else 0.0) else base.peerAim,
                myDownUntilMs = if (myLost) now + RESPAWN_MS else base.myDownUntilMs,
                peerDownUntilMs = if (peerLost) now + RESPAWN_MS else base.peerDownUntilMs,
                countdownEndsAtMs = countdownEnds,
                roundEndsAtMs = if (starting) countdownEnds + ROUND_MS else base.roundEndsAtMs,
                youWon = game.youWon,
                endReason = game.endReason,
            )
        }
    }

    private fun fail() {
        _state.update { it.copy(phase = DuelPhase.FAILED) }
    }

    /** Called when the screen goes away. A running game is left (the other person wins). */
    fun close() {
        leave()
        listener?.cancel()
        watcher?.cancel()
    }

    companion object {
        const val COUNTDOWN_MS = 3_200L
        /** The server's GAME.roundMs. */
        const val ROUND_MS = 6 * 60_000L
        /** A little longer than the server's GAME.respawnMs (2.5 s). */
        const val RESPAWN_MS = 2_600L
        /** The left stick pushed up this far flies. */
        const val FLY_STICK = 0.45
        /** The right stick turns the gun from this far, and fires from [FIRE_STICK]. */
        const val AIM_STICK = 0.2
        const val FIRE_STICK = 0.55
        const val SEND_EVERY_MS = 66L
        const val MAX_BULLETS = 48
        const val MAX_IMPACTS = 24
        const val KEEP_IMPACT_MS = 900L
        const val MAX_AHEAD_S = 0.25
        const val SNAP_M = 4.0
        const val EASE = 14.0
        const val POLL_MS = 2_000L
        const val SIGNALLED_POLL_MS = 10_000L
        const val FLAG_FLYING = 1
        const val FLAG_RIFLE = 2
        const val FLAG_GROUND = 4

        private fun round2(v: Double) = Math.round(v * 100) / 100.0
        private fun round4(v: Double) = Math.round(v * 10_000) / 10_000.0
    }
}
