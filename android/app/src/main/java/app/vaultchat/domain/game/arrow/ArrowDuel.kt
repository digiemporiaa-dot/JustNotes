package app.vaultchat.domain.game.arrow

import app.vaultchat.domain.game.DuelPhase
import app.vaultchat.domain.game.GameInfo
import app.vaultchat.domain.game.GameKind
import app.vaultchat.domain.game.GameLink
import app.vaultchat.domain.game.GameRepository
import app.vaultchat.domain.game.GameResult
import app.vaultchat.domain.game.GameStatus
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

/** The server side of Arrow Duel (backend/src/routes/games.ts): the shared calls plus each shot and each landing. */
interface ArrowGameRepository : GameRepository {
    /** An arrow left this archer's bow at [from] (its place on the field: archers move since 2026-12-06). */
    suspend fun shot(gameId: String, seq: Int, vx: Double, vy: Double, kind: ArrowKind, from: Vec): GameResult<Unit>

    /**
     * How the other archer's arrow [seq] ended for this archer: struck in [part], [HitPart.SPLASH] by a bomb close by,
     * or [HitPart.MISS] (dodged, or it never came near). This phone tells it, as it knows where its archer really was.
     */
    suspend fun struck(gameId: String, seq: Int, part: HitPart): GameResult<GameInfo>
}

/**
 * An arrow on the field: whose, and when it left the bow (the controller's clock). [checked] is the last point of its
 * flight already checked against the archer it flies at; [done] once it struck, burst or landed.
 */
data class LiveArrow(
    val seq: Int,
    val shooter: Side,
    val flight: Flight,
    val startMs: Long,
    val mine: Boolean,
    val kind: ArrowKind = ArrowKind.NORMAL,
    val checked: Int = 0,
    val done: Boolean = false,
)

/** An arrow struck an archer at [atMs] (drives the ragdoll on screen). */
data class HitMark(val side: Side, val part: HitPart, val at: Vec, val push: Vec, val atMs: Long, val kind: ArrowKind = ArrowKind.NORMAL)

data class DuelState(
    val phase: DuelPhase = DuelPhase.LOADING,
    val game: GameInfo? = null,
    val field: Field? = null,
    /** This phone's archer: the inviter stands on the left. */
    val mySide: Side = Side.LEFT,
    /** This phone's archer: where it is, how it moves, its jetpack (owner 2026-12-06). */
    val me: Mover = Mover(Vec(0.0, 0.0)),
    /** Where the other archer is drawn: its last report, carried forward a little. */
    val peerFeet: Vec = Vec(0.0, 0.0),
    val peerFlying: Boolean = false,
    /** Down after losing a life until then: the archer cannot walk or fly meanwhile. */
    val myDownUntilMs: Long = 0,
    val myHp: Int = MAX_HP,
    val peerHp: Int = MAX_HP,
    val myLives: Int = GameInfo.LIVES,
    val peerLives: Int = GameInfo.LIVES,
    val myArrows: Int = GameInfo.ARROWS,
    val peerArrows: Int = GameInfo.ARROWS,
    val peerUsername: String = "",
    val arrows: List<LiveArrow> = emptyList(),
    val hits: List<HitMark> = emptyList(),
    val countdownEndsAtMs: Long = 0,
    val reloadedAtMs: Long = 0,
    /** The arrow the next shot uses; a special one goes back to normal after it is shot. */
    val selected: ArrowKind = ArrowKind.NORMAL,
    /** When each special arrow was last shot (its own wait, [ArrowKind.cooldownMs]). */
    val usedAtMs: Map<ArrowKind, Long> = emptyMap(),
    /** An ice arrow froze this phone's bow until then. */
    val frozenUntilMs: Long = 0,
    val youWon: Boolean? = null,
    val endReason: String? = null,
) {
    companion object {
        const val MAX_HP = 100
    }
}

/**
 * One Arrow Duel on this phone (D-33): real time, both archers shoot whenever their bow is ready. Since 2026-12-06
 * (owner) the archers walk a little and rise on a jetpack to dodge: this phone moves its own archer with the stick
 * ([steer], [tick]) and sends where it is about 15 times a second; the other archer is drawn where it last said it was.
 * Each arrow goes to the other phone as its start and two numbers and is flown on both; the phone of the archer it flies
 * at checks it against where that archer really is and tells the server (struck or missed), which keeps the health.
 */
class DuelController(
    private val repo: ArrowGameRepository,
    private val signals: RealtimeSignals?,
    private val link: GameLink?,
    private val scope: CoroutineScope,
    val nowMs: () -> Long,
) {
    private val _state = MutableStateFlow(DuelState())
    val state: StateFlow<DuelState> = _state.asStateFlow()

    private var connectionId: String? = null
    private var seq = 0
    private var watcher: Job? = null
    private var listener: Job? = null
    private var started = false
    /** Shots sent to the server and not yet answered; while 0 the server's arrow count is taken as it is. */
    private var shotsInFlight = 0
    /** The stick: walking along the world's x (-1..1) and the jetpack. */
    private var walk = 0.0
    private var up = false
    private var lastTickMs = 0L
    private var lastSentMs = 0L
    private var sentFeet: Vec? = null
    private var peerReport: Mover? = null
    private var peerReportMs = 0L

    /** Opens the game on [connectionId]: [invite] sends a new invite unless one is already running. */
    fun start(connectionId: String, invite: Boolean) {
        if (started) return
        started = true
        this.connectionId = connectionId
        scope.launch {
            val existing = (repo.current(connectionId) as? GameResult.Ok)?.value
            val game = when {
                // The other game (Jet Duel) is running on this chat: one game at a time.
                existing != null && existing.status != GameStatus.OVER && existing.kind != GameKind.ARROW -> return@launch fail()
                existing != null && existing.status != GameStatus.OVER -> existing
                invite -> when (val r = repo.invite(connectionId, GameKind.ARROW)) {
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
            when (val r = repo.invite(id, GameKind.ARROW)) {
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

    /**
     * The stick, in the world's directions: [walkX] -1..1 (towards larger x is +1) and [jet] for the jetpack. Read by
     * [tick].
     */
    fun steer(walkX: Double, jet: Boolean) {
        walk = if (walkX.isFinite()) walkX.coerceIn(-1.0, 1.0) else 0.0
        up = jet
    }

    /** Milliseconds the bow still needs before it can shoot again (reload or ice); 0 when ready. */
    fun reloadLeftMs(): Long = (maxOf(_state.value.reloadedAtMs, _state.value.frozenUntilMs) - nowMs()).coerceAtLeast(0)

    /** Milliseconds before [kind] can be used again; 0 when ready. */
    fun cooldownLeftMs(kind: ArrowKind): Long {
        val used = _state.value.usedAtMs[kind] ?: return 0
        return (used + kind.cooldownMs - nowMs()).coerceAtLeast(0)
    }

    /** Picks the arrow for the next shot; a special one only once its wait is over. Tapping it again picks normal. */
    fun select(kind: ArrowKind) {
        val next = if (_state.value.selected == kind) ArrowKind.NORMAL else kind
        if (next != ArrowKind.NORMAL && cooldownLeftMs(next) > 0) return
        _state.update { it.copy(selected = next) }
    }

    /**
     * Shoots with the bow drawn by [pullX], [pullY] (world directions, length 0..1, see [Arrow.launch]). Returns false
     * when the bow is not ready or the game is not running.
     */
    fun shoot(pullX: Double, pullY: Double): Boolean {
        val s = _state.value
        val game = s.game ?: return false
        val field = s.field ?: return false
        val now = nowMs()
        if (s.phase == DuelPhase.COUNTDOWN && now >= s.countdownEndsAtMs) _state.update { it.copy(phase = DuelPhase.PLAYING) }
        if (_state.value.phase != DuelPhase.PLAYING || now < s.reloadedAtMs || now < s.frozenUntilMs || s.myArrows <= 0) return false
        if (pullX * pullX + pullY * pullY < MIN_PULL * MIN_PULL) return false
        val kind = if (cooldownLeftMs(s.selected) > 0) ArrowKind.NORMAL else s.selected
        val v = Arrow.launch(pullX, pullY, kind)
        val n = ++seq
        val from = field.launchPoint(s.mySide, s.me.feet)
        val flight = Arrow.fly(field, from, v, kind = kind)
        val arrow = LiveArrow(n, s.mySide, flight, now, mine = true, kind = kind)
        _state.update {
            it.copy(
                arrows = (it.arrows + arrow).takeLast(MAX_ARROWS),
                myArrows = it.myArrows - 1,
                reloadedAtMs = now + RELOAD_MS,
                selected = ArrowKind.NORMAL,
                usedAtMs = if (kind == ArrowKind.NORMAL) it.usedAtMs else it.usedAtMs + (kind to now),
            )
        }
        shotsInFlight++
        scope.launch {
            val sent = repo.shot(game.id, n, v.x, v.y, kind, from)
            shotsInFlight--
            if (sent is GameResult.Failed) {
                // The server did not take it (too soon after a slow earlier shot, or no connection): the other phone
                // never sees it, so it is taken back here too and the arrow is not used up.
                _state.update {
                    it.copy(
                        arrows = it.arrows.filterNot { a -> a.mine && a.seq == n },
                        myArrows = it.myArrows + 1,
                        usedAtMs = if (kind == ArrowKind.NORMAL) it.usedAtMs else it.usedAtMs - kind,
                    )
                }
                refresh()
            }
            // How it ends is told by the other phone, which knows where its archer really was.
        }
        return true
    }

    /** The aim line while drawing: the first part of the flight only, so aiming still takes skill. */
    fun preview(pullX: Double, pullY: Double): Flight? {
        val s = _state.value
        val field = s.field ?: return null
        val kind = if (cooldownLeftMs(s.selected) > 0) ArrowKind.NORMAL else s.selected
        return Arrow.fly(field, field.launchPoint(s.mySide, s.me.feet), Arrow.launch(pullX, pullY, kind), maxTime = PREVIEW_S, kind = kind)
    }

    /**
     * Called every frame: ends the countdown on time, moves this archer by the stick and sends where it is, carries the
     * other archer forward, checks the arrows in the air against the archer each flies at, and drops old arrows and marks.
     */
    fun tick() {
        val now = nowMs()
        val dt = if (lastTickMs == 0L) 0.0 else ((now - lastTickMs) / 1000.0).coerceIn(0.0, MAX_STEP_S)
        lastTickMs = now
        val before = _state.value
        val field = before.field
        if (before.phase == DuelPhase.COUNTDOWN && now >= before.countdownEndsAtMs) _state.update { it.copy(phase = DuelPhase.PLAYING) }
        if (field == null) return
        val playing = _state.value.phase == DuelPhase.PLAYING
        val down = now < before.myDownUntilMs
        val me = if (playing) ArcherMove.step(field, before.mySide, before.me, if (down) 0.0 else walk, up && !down, dt) else before.me
        val peerFeet = peerAt(field, before, now, dt)
        val reports = mutableListOf<Pair<LiveArrow, HitPart>>()
        val marks = mutableListOf<HitMark>()
        val arrows = before.arrows.map { a -> if (a.done) a else check(field, a, now, me.feet, peerFeet, reports, marks) }
        _state.update { s ->
            s.copy(
                me = me,
                peerFeet = peerFeet,
                arrows = arrows.filter { now - it.startMs < (it.flight.duration * 1000).toLong() + KEEP_LANDED_MS },
                hits = (s.hits + marks).filter { now - it.atMs < KEEP_HIT_MS }.takeLast(MAX_HITS),
            )
        }
        if (playing) sendPlace(me, now)
        val game = before.game ?: return
        for ((arrow, part) in reports) {
            scope.launch { (repo.struck(game.id, arrow.seq, part) as? GameResult.Ok)?.let { apply(it.value) } }
        }
    }

    /**
     * Moves [arrow] on to [now]: if it reaches the archer it flies at (this phone's own for the other person's arrows,
     * the other archer as drawn here for this phone's), it stops there. The other person's arrows are told to the server
     * through [reports] (struck, burst close by, or missed); this phone's own only show here.
     */
    private fun check(field: Field, arrow: LiveArrow, now: Long, myFeet: Vec, peerFeet: Vec, reports: MutableList<Pair<LiveArrow, HitPart>>, marks: MutableList<HitMark>): LiveArrow {
        val flight = arrow.flight
        val last = flight.points.size - 1
        val upTo = (((now - arrow.startMs) / 1000.0) / Arrow.DT).toInt().coerceIn(0, last)
        if (upTo <= arrow.checked) return arrow
        val target = arrow.shooter.other
        val feet = if (arrow.mine) peerFeet else myFeet
        val struck = Arrow.strike(field, flight, arrow.checked, upTo, feet)
        if (struck != null) {
            val (index, part) = struck
            val at = flight.points[index]
            marks += HitMark(target, part, at, flight.headingAt(index * Arrow.DT), now, arrow.kind)
            if (!arrow.mine) reports += arrow to part
            return arrow.copy(flight = flight.cut(index, FlightEnd.Hit(target, part, at)), checked = index, done = true)
        }
        if (upTo < last) return arrow.copy(checked = upTo)
        // Landed without striking: a bomb still hurts close by.
        val at = flight.points[last]
        val burst = arrow.kind == ArrowKind.BOMB && Arrow.blasts(at, feet)
        if (burst) marks += HitMark(target, HitPart.SPLASH, at, flight.headingAt(flight.duration), now, arrow.kind)
        if (!arrow.mine) reports += arrow to if (burst) HitPart.SPLASH else HitPart.MISS
        return arrow.copy(checked = last, done = true)
    }

    /** The other archer as drawn: its last report carried forward by its speed for a moment, eased towards. */
    private fun peerAt(field: Field, s: DuelState, now: Long, dt: Double): Vec {
        val report = peerReport ?: return s.peerFeet
        val age = ((now - peerReportMs) / 1000.0).coerceIn(0.0, CARRY_S)
        val zone = field.zone(s.mySide.other)
        val x = (report.feet.x + report.vx * age).coerceIn(zone.start, zone.endInclusive)
        val y = (report.feet.y + report.vy * age).coerceIn(if (report.onGround) report.feet.y else 0.0, field.ceiling(s.mySide.other))
        val k = if (dt <= 0.0) 1.0 else (dt * EASE_PER_S).coerceAtMost(1.0)
        return Vec(s.peerFeet.x + (x - s.peerFeet.x) * k, s.peerFeet.y + (y - s.peerFeet.y) * k)
    }

    /** Sends this archer's place about 15 times a second while it moves, and now and then while it stands. */
    private fun sendPlace(me: Mover, now: Long) {
        val game = _state.value.game ?: return
        val moved = sentFeet != me.feet
        if (now - lastSentMs < SEND_MS || (!moved && now - lastSentMs < IDLE_SEND_MS)) return
        val flags = (if (me.flying) FLAG_FLYING else 0) or (if (me.onGround) FLAG_GROUND else 0)
        val data = mapOf<String, Any>(
            "gameId" to game.id, "x" to me.feet.x, "y" to me.feet.y, "vx" to me.vx, "vy" to me.vy, "aim" to 0.0, "f" to flags,
        )
        if (link?.send("game.move", data) == true) {
            lastSentMs = now
            sentFeet = me.feet
        }
    }

    private fun listen() {
        val live = signals ?: return
        listener?.cancel()
        listener = scope.launch {
            live.signals.collect { signal ->
                val game = _state.value.game ?: return@collect
                when (signal) {
                    is RealtimeSignal.GameShot -> if (signal.gameId == game.id) {
                        val from = if (signal.x != null && signal.y != null) Vec(signal.x, signal.y) else null
                        peerShot(signal.seq, signal.vx, signal.vy, ArrowKind.fromWire(signal.kind), from)
                    }
                    is RealtimeSignal.GameMove -> if (signal.gameId == game.id) {
                        val f = signal.f
                        peerReport = Mover(Vec(signal.x, signal.y), signal.vx, signal.vy, onGround = f and FLAG_GROUND != 0, flying = f and FLAG_FLYING != 0)
                        peerReportMs = nowMs()
                        _state.update { it.copy(peerFlying = f and FLAG_FLYING != 0) }
                    }
                    // "you": this archer was struck (its own phone told the server); "peer": this phone's arrow struck.
                    is RealtimeSignal.GameHit -> if (signal.gameId == game.id) {
                        if (signal.target == "you") {
                            val ice = ArrowKind.fromWire(signal.kind) == ArrowKind.ICE
                            val now = nowMs()
                            _state.update {
                                it.copy(
                                    myHp = signal.hp,
                                    myLives = signal.lives,
                                    frozenUntilMs = if (ice) now + ArrowKind.FREEZE_MS else it.frozenUntilMs,
                                    myDownUntilMs = if (signal.lives < it.myLives) now + DOWN_MS else it.myDownUntilMs,
                                )
                            }
                        } else {
                            _state.update { it.copy(peerHp = signal.hp, peerLives = signal.lives) }
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun peerShot(n: Int, vx: Double, vy: Double, kind: ArrowKind, from: Vec?) {
        val s = _state.value
        val field = s.field ?: return
        if (s.arrows.any { !it.mine && it.seq == n }) return
        val now = nowMs()
        // An older phone sends no start: its archer never moves, so the arrow leaves from its pillar.
        val flight = Arrow.fly(field, from ?: field.launchPoint(s.mySide.other), Vec(vx, vy), kind = kind)
        _state.update {
            it.copy(
                arrows = (it.arrows + LiveArrow(n, s.mySide.other, flight, now, mine = false, kind = kind)).takeLast(MAX_ARROWS),
                peerArrows = (it.peerArrows - 1).coerceAtLeast(0),
            )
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
        // A Jet Duel on the same chat is not shown here.
        if (game != null && game.kind != GameKind.ARROW) return
        if (game != null) {
            apply(game)
        } else if (_state.value.game != null) {
            // The server forgot the game (it ended a while ago, or the server restarted).
            _state.update { it.copy(phase = DuelPhase.OVER, endReason = it.endReason ?: "expired") }
        }
    }

    private fun apply(game: GameInfo) {
        val now = nowMs()
        if (_state.value.game?.id != game.id) {
            peerReport = null
            sentFeet = null
        }
        _state.update { s ->
            // A new game on the same connection (after the last one ended) starts clean.
            val fresh = s.game?.id != game.id
            val field = if (fresh || s.field == null) Field.fromSeed(game.seed) else s.field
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
            val countdownEnds = if (phase == DuelPhase.COUNTDOWN && s.phase != DuelPhase.COUNTDOWN) now + COUNTDOWN_MS else s.countdownEndsAtMs
            s.copy(
                phase = phase,
                game = game,
                field = field,
                mySide = mySide,
                me = if (fresh || s.field == null) Mover(field.feet(mySide)) else s.me,
                peerFeet = if (fresh || s.field == null) field.feet(mySide.other) else s.peerFeet,
                myDownUntilMs = if (!fresh && game.yourLives < s.myLives && game.yourLives > 0) now + DOWN_MS else s.myDownUntilMs,
                myHp = game.yourHp,
                peerHp = game.peerHp,
                myLives = game.yourLives,
                peerLives = game.peerLives,
                // The server's count, but never more than this phone has seen shot (a shot may be on its way).
                myArrows = if (fresh || shotsInFlight == 0) game.yourArrows else minOf(s.myArrows, game.yourArrows),
                peerArrows = if (fresh) game.peerArrows else minOf(s.peerArrows, game.peerArrows),
                peerUsername = game.peerUsername,
                arrows = if (fresh) emptyList() else s.arrows,
                hits = if (fresh) emptyList() else s.hits,
                countdownEndsAtMs = countdownEnds,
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
        /** A little longer than the server's minimum gap between shots (900 ms). */
        const val RELOAD_MS = 1_100L
        const val COUNTDOWN_MS = 3_200L
        const val PREVIEW_S = 0.3
        const val MIN_PULL = 0.12
        const val MAX_ARROWS = 24
        const val MAX_HITS = 12
        const val KEEP_LANDED_MS = 6_000L
        const val KEEP_HIT_MS = 2_500L
        /** The archer is down this long after losing a life (the screen's fall and stand-up). */
        const val DOWN_MS = 1_600L
        /** Longest frame step moved at once. */
        const val MAX_STEP_S = 0.05
        /** Place updates while moving, and while standing still. */
        const val SEND_MS = 66L
        const val IDLE_SEND_MS = 1_000L
        /** The other archer's last report is carried forward by its speed at most this long. */
        const val CARRY_S = 0.25
        const val EASE_PER_S = 14.0
        /** Flags in game.move's f (the same bits as Jet Duel's flying and on-the-ground). */
        const val FLAG_FLYING = 1
        const val FLAG_GROUND = 4
        const val POLL_MS = 2_000L
        const val SIGNALLED_POLL_MS = 10_000L
    }
}
