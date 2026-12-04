package app.vaultchat.domain.game

import app.vaultchat.domain.realtime.RealtimeSignal
import app.vaultchat.domain.realtime.RealtimeSignals
import app.vaultchat.domain.realtime.pollWithSignals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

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
    /** Arrows each still has to shoot (100 at the start, owner 2026-12-04). */
    val yourArrows: Int = ARROWS,
    val peerArrows: Int = ARROWS,
    /** True: you won; false: they won; null: running, or ended without a winner (a draw too). */
    val youWon: Boolean?,
    /** "won", "arrows", "left", "declined", "cancelled", "expired", "idle", or null. */
    val endReason: String?,
    /** What the loser owes the winner (D-34): "party", "date" or "gift"; null otherwise. */
    val treat: String? = null,
) {
    companion object {
        /** Arrows per archer per game (the server's GAME.arrowsPerPlayer). */
        const val ARROWS = 100

        /** Lives per archer per game (the server's GAME.livesPerPlayer). */
        const val LIVES = 10
    }
}

sealed interface GameResult<out T> {
    data class Ok<T>(val value: T) : GameResult<T>
    /** [code]: the API error code, null for no connection. */
    data class Failed(val code: String?) : GameResult<Nothing>
}

/** The server side of Arrow Duel (backend/src/routes/games.ts). */
interface GameRepository {
    suspend fun current(connectionId: String): GameResult<GameInfo?>
    suspend fun invite(connectionId: String): GameResult<GameInfo>
    suspend fun accept(gameId: String): GameResult<GameInfo>
    suspend fun leave(gameId: String): GameResult<GameInfo>
    suspend fun shot(gameId: String, seq: Int, vx: Double, vy: Double, kind: ArrowKind): GameResult<Unit>
    suspend fun hit(gameId: String, seq: Int, part: HitPart): GameResult<GameInfo>
}

enum class DuelPhase { LOADING, WAITING_FOR_PEER, INVITED, COUNTDOWN, PLAYING, OVER, FAILED }

/** An arrow on the field: whose, and when it left the bow (the controller's clock). */
data class LiveArrow(val seq: Int, val shooter: Side, val flight: Flight, val startMs: Long, val mine: Boolean, val kind: ArrowKind = ArrowKind.NORMAL)

/** An arrow struck an archer at [atMs] (drives the ragdoll on screen). */
data class HitMark(val side: Side, val part: HitPart, val at: Vec, val push: Vec, val atMs: Long, val kind: ArrowKind = ArrowKind.NORMAL)

data class DuelState(
    val phase: DuelPhase = DuelPhase.LOADING,
    val game: GameInfo? = null,
    val field: Field? = null,
    /** This phone's archer: the inviter stands on the left. */
    val mySide: Side = Side.LEFT,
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
 * One Arrow Duel on this phone (D-33): real time, both archers shoot whenever their bow is ready. This phone flies its
 * own arrows and, when one strikes the other archer, tells the server, which keeps the health points; the other
 * person's arrows arrive as two numbers and are flown again here, so both phones see the same flight.
 */
class DuelController(
    private val repo: GameRepository,
    private val signals: RealtimeSignals?,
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
        val flight = Arrow.fly(field, s.mySide, v, kind = kind)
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
            val sent = repo.shot(game.id, n, v.x, v.y, kind)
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
                return@launch
            }
            delay((flight.duration * 1000).toLong())
            // A miss is told too, so the game ends as soon as the last arrows have landed.
            val part = landed(flight, kind) ?: HitPart.MISS
            (repo.hit(game.id, n, part) as? GameResult.Ok)?.let { apply(it.value) }
        }
        return true
    }

    /** The aim line while drawing: the first part of the flight only, so aiming still takes skill. */
    fun preview(pullX: Double, pullY: Double): Flight? {
        val s = _state.value
        val field = s.field ?: return null
        val kind = if (cooldownLeftMs(s.selected) > 0) ArrowKind.NORMAL else s.selected
        return Arrow.fly(field, s.mySide, Arrow.launch(pullX, pullY, kind), maxTime = PREVIEW_S, kind = kind)
    }

    /** Ends the countdown on time, and drops arrows that landed long ago and old hit marks (called every frame). */
    fun tick() {
        val now = nowMs()
        _state.update { s ->
            s.copy(
                phase = if (s.phase == DuelPhase.COUNTDOWN && now >= s.countdownEndsAtMs) DuelPhase.PLAYING else s.phase,
                arrows = s.arrows.filter { now - it.startMs < (it.flight.duration * 1000).toLong() + KEEP_LANDED_MS },
                hits = s.hits.filter { now - it.atMs < KEEP_HIT_MS },
            )
        }
    }

    private fun listen() {
        val live = signals ?: return
        listener?.cancel()
        listener = scope.launch {
            live.signals.collect { signal ->
                val game = _state.value.game ?: return@collect
                when (signal) {
                    is RealtimeSignal.GameShot -> if (signal.gameId == game.id) peerShot(signal.seq, signal.vx, signal.vy, ArrowKind.fromWire(signal.kind))
                    is RealtimeSignal.GameHit -> if (signal.gameId == game.id) {
                        val ice = ArrowKind.fromWire(signal.kind) == ArrowKind.ICE
                        _state.update { it.copy(myHp = signal.hp, myLives = signal.lives ?: it.myLives, frozenUntilMs = if (ice) nowMs() + ArrowKind.FREEZE_MS else it.frozenUntilMs) }
                    }
                    else -> Unit
                }
            }
        }
    }

    private fun peerShot(n: Int, vx: Double, vy: Double, kind: ArrowKind) {
        val s = _state.value
        val field = s.field ?: return
        if (s.arrows.any { !it.mine && it.seq == n }) return
        val now = nowMs()
        val flight = Arrow.fly(field, s.mySide.other, Vec(vx, vy), kind = kind)
        _state.update {
            it.copy(
                arrows = (it.arrows + LiveArrow(n, s.mySide.other, flight, now, mine = false, kind = kind)).takeLast(MAX_ARROWS),
                peerArrows = (it.peerArrows - 1).coerceAtLeast(0),
            )
        }
        if (flight.end is FlightEnd.Hit || flight.end is FlightEnd.Blast) {
            scope.launch {
                delay((flight.duration * 1000).toLong())
                landed(flight, kind)
            }
        }
    }

    /** Marks where a landed arrow struck (for the ragdoll and effects); returns the part to claim, if any. */
    private fun landed(flight: Flight, kind: ArrowKind): HitPart? {
        val (side, part, at) = when (val end = flight.end) {
            is FlightEnd.Hit -> Triple(end.side, end.part, end.at)
            is FlightEnd.Blast -> Triple(end.side, HitPart.SPLASH, end.at)
            else -> return null
        }
        val push = flight.headingAt(flight.duration)
        _state.update { it.copy(hits = (it.hits + HitMark(side, part, at, push, nowMs(), kind)).takeLast(MAX_HITS)) }
        return part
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
        _state.update { s ->
            // A new game on the same connection (after the last one ended) starts clean.
            val fresh = s.game?.id != game.id
            val field = if (fresh || s.field == null) Field.fromSeed(game.seed) else s.field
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
                mySide = if (game.invitedByYou) Side.LEFT else Side.RIGHT,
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
        const val POLL_MS = 2_000L
        const val SIGNALLED_POLL_MS = 10_000L
    }
}
