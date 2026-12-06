package app.vaultchat.domain

import app.vaultchat.domain.game.arrow.Arrow
import app.vaultchat.domain.game.arrow.ArrowKind
import app.vaultchat.domain.game.arrow.DuelController
import app.vaultchat.domain.game.DuelPhase
import app.vaultchat.domain.game.arrow.Field
import app.vaultchat.domain.game.arrow.FlightEnd
import app.vaultchat.domain.game.GameInfo
import app.vaultchat.domain.game.GameKind
import app.vaultchat.domain.game.arrow.ArrowGameRepository
import app.vaultchat.domain.game.GameResult
import app.vaultchat.domain.game.GameStatus
import app.vaultchat.domain.game.arrow.HitPart
import app.vaultchat.domain.game.arrow.Rock
import app.vaultchat.domain.game.arrow.Side
import app.vaultchat.domain.game.arrow.Vec
import app.vaultchat.domain.realtime.RealtimeSignal
import app.vaultchat.domain.realtime.RealtimeSignals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ArrowDuelTest {
    /** A pull (bow drawn) that strikes the other archer on [field], found by trying draws in small steps. */
    private fun hittingPull(field: Field, shooter: Side, part: HitPart? = null): Pair<Double, Double> {
        val dir = if (shooter == Side.LEFT) -1.0 else 1.0
        for (i in 10..100) for (j in -60..100) {
            val px = dir * i / 100.0
            val py = -j / 100.0
            val end = Arrow.fly(field, shooter, Arrow.launch(px, py)).end
            if (end is FlightEnd.Hit && (part == null || end.part == part)) return px to py
        }
        error("no hitting shot on this field")
    }

    @Test
    fun `a seed always builds the same field, within the field's limits`() {
        for (seed in listOf(1, 42, 123_456, Int.MAX_VALUE, -7)) {
            val a = Field.fromSeed(seed)
            assertEquals(a, Field.fromSeed(seed))
            assertTrue(a.leftFeet.x in 5.0..8.0 && a.rightFeet.x in 32.0..35.0)
            assertTrue(a.wind in -3.5..3.5)
            assertTrue(a.leftFeet.y in 0.0..6.0 && a.rightFeet.y in 0.0..6.0)
        }
    }

    @Test
    fun `the same launch flies the same way twice, and only the other archer can be hit`() {
        val field = Field.fromSeed(99)
        val (px, py) = hittingPull(field, Side.LEFT)
        val a = Arrow.fly(field, Side.LEFT, Arrow.launch(px, py))
        val b = Arrow.fly(field, Side.LEFT, Arrow.launch(px, py))
        assertEquals(a.points, b.points)
        assertEquals(a.end, b.end)
        assertEquals(Side.RIGHT, (a.end as FlightEnd.Hit).side)
        // Straight down in front of oneself: into the rock, never one's own legs.
        assertTrue(Arrow.fly(field, Side.LEFT, Arrow.launch(0.0, 0.5)).end is FlightEnd.Stuck)
    }

    @Test
    fun `hit parts follow the archer's shape`() {
        val field = Field(Vec(6.0, 2.0), Vec(34.0, 1.0), emptyList(), 0.0)
        assertEquals(HitPart.HEAD, field.partAt(Side.LEFT, Vec(6.0, 2.0 + Field.HEAD_Y)))
        assertEquals(HitPart.BODY, field.partAt(Side.LEFT, Vec(6.1, 3.3)))
        assertEquals(HitPart.LEGS, field.partAt(Side.LEFT, Vec(5.9, 2.5)))
        assertNull(field.partAt(Side.LEFT, Vec(7.0, 3.0)))
        assertNull(field.partAt(Side.RIGHT, Vec(6.0, 3.0)))
    }

    @Test
    fun `a full draw is the top speed, a longer pull no faster`() {
        val full = Arrow.launch(-0.6, -0.8)
        assertEquals(Arrow.MAX_SPEED, kotlin.math.hypot(full.x, full.y), 1e-9)
        val over = Arrow.launch(-1.2, -1.6)
        assertEquals(full.x, over.x, 1e-9)
        assertEquals(full.y, over.y, 1e-9)
        // The arrow flies away from the pull.
        assertTrue(full.x > 0 && full.y > 0)
    }

    private class FakeRepo(var game: GameInfo) : ArrowGameRepository {
        val invites = mutableListOf<GameKind>()
        val shots = mutableListOf<Triple<Int, Double, Double>>()
        val hits = mutableListOf<Pair<Int, HitPart>>()
        var left = false
        /** No game on the chat yet (the next invite makes [game]). */
        var empty = false
        override suspend fun current(connectionId: String): GameResult<GameInfo?> = GameResult.Ok(if (empty) null else game)
        override suspend fun invite(connectionId: String, kind: GameKind): GameResult<GameInfo> {
            invites += kind
            empty = false
            return GameResult.Ok(game)
        }
        override suspend fun accept(gameId: String): GameResult<GameInfo> {
            game = game.copy(status = GameStatus.PLAYING)
            return GameResult.Ok(game)
        }
        override suspend fun leave(gameId: String): GameResult<GameInfo> {
            left = true
            game = game.copy(status = GameStatus.OVER, youWon = false, endReason = "left")
            return GameResult.Ok(game)
        }
        val kinds = mutableListOf<ArrowKind>()
        var refuseShots = false
        override suspend fun shot(gameId: String, seq: Int, vx: Double, vy: Double, kind: ArrowKind): GameResult<Unit> {
            if (refuseShots) return GameResult.Failed("RATE_LIMITED")
            kinds += kind
            shots += Triple(seq, vx, vy)
            game = game.copy(yourArrows = game.yourArrows - 1)
            return GameResult.Ok(Unit)
        }
        override suspend fun hit(gameId: String, seq: Int, part: HitPart): GameResult<GameInfo> {
            hits += seq to part
            game = game.copy(peerHp = (game.peerHp - (kinds.getOrNull(seq - 1) ?: ArrowKind.NORMAL).damage(part)).coerceAtLeast(0))
            return GameResult.Ok(game)
        }
    }

    private class FakeSignals : RealtimeSignals {
        val flow = MutableSharedFlow<RealtimeSignal>(extraBufferCapacity = 8)
        override val signals = flow
        override val connected = MutableStateFlow(true)
    }

    private val base = GameInfo("g1", "c1", GameStatus.INVITED, invitedByYou = true, seed = 7, yourHp = 100, peerHp = 100,
        peerUsername = "bob", yourArrows = GameInfo.ARROWS, peerArrows = GameInfo.ARROWS, youWon = null, endReason = null,
        kind = GameKind.ARROW)

    private fun TestScope.duel(repo: FakeRepo, signals: FakeSignals = FakeSignals()) =
        DuelController(repo, signals, backgroundScope, nowMs = { testScheduler.currentTime })

    @Test
    fun `invite, wait, count down, then shoot, and a hit is claimed when the arrow lands`() = runTest {
        val repo = FakeRepo(base)
        val signals = FakeSignals()
        val duel = duel(repo, signals)
        duel.start("c1", invite = true)
        runCurrent()
        assertEquals(DuelPhase.WAITING_FOR_PEER, duel.state.value.phase)
        assertEquals(Side.LEFT, duel.state.value.mySide)

        // The other person accepts: this phone counts down before the bow works.
        repo.game = repo.game.copy(status = GameStatus.PLAYING)
        signals.flow.emit(RealtimeSignal.GameChanged("c1"))
        runCurrent()
        assertEquals(DuelPhase.COUNTDOWN, duel.state.value.phase)
        val field = duel.state.value.field!!
        val (px, py) = hittingPull(field, Side.LEFT, HitPart.BODY)
        assertFalse(duel.shoot(px, py))
        advanceTimeBy(DuelController.COUNTDOWN_MS)
        duel.tick()
        assertEquals(DuelPhase.PLAYING, duel.state.value.phase)

        assertTrue(duel.shoot(px, py))
        // The bow reloads before the next shot.
        assertFalse(duel.shoot(px, py))
        runCurrent()
        assertEquals(1, repo.shots.size)
        val flight = duel.state.value.arrows.single().flight
        advanceTimeBy((flight.duration * 1000).toLong() + 10)
        assertEquals(listOf(1 to HitPart.BODY), repo.hits)
        assertEquals(100 - HitPart.BODY.damage, duel.state.value.peerHp)
        assertEquals(Side.RIGHT, duel.state.value.hits.single().side)

        advanceTimeBy(DuelController.RELOAD_MS)
        assertTrue(duel.shoot(px, py))
        runCurrent()
        assertEquals(2, repo.shots.last().first)

        // A special arrow: picked, shot once, then its own wait; the pick goes back to normal.
        advanceTimeBy(DuelController.RELOAD_MS)
        duel.select(ArrowKind.FIRE)
        assertEquals(ArrowKind.FIRE, duel.state.value.selected)
        assertTrue(duel.shoot(px, py))
        runCurrent()
        assertEquals(ArrowKind.FIRE, repo.kinds.last())
        assertEquals(ArrowKind.NORMAL, duel.state.value.selected)
        assertTrue(duel.cooldownLeftMs(ArrowKind.FIRE) > 0)
        advanceTimeBy(DuelController.RELOAD_MS)
        duel.select(ArrowKind.FIRE)
        assertEquals(ArrowKind.NORMAL, duel.state.value.selected)
    }

    @Test
    fun `special arrows fly their own way, and a bomb near the archer bursts`() {
        val field = Field(Vec(6.0, 0.0), Vec(34.0, 0.0), listOf(), 3.0)
        val pull = -0.5 to -0.5
        val normal = Arrow.fly(field, Side.LEFT, Arrow.launch(pull.first, pull.second), kind = ArrowKind.NORMAL)
        val bolt = Arrow.fly(field, Side.LEFT, Arrow.launch(pull.first, pull.second, ArrowKind.LIGHTNING), kind = ArrowKind.LIGHTNING)
        assertTrue(bolt.points[60].x > normal.points[60].x)
        // Damage like the server: rounded multipliers, the blast fixed.
        assertEquals(44, ArrowKind.FIRE.damage(HitPart.HEAD))
        assertEquals(54, ArrowKind.AXE.damage(HitPart.HEAD))
        assertEquals(16, ArrowKind.AXE.damage(HitPart.SPLASH))
        // A bomb that lands at the archer's feet bursts; a normal arrow there just sticks.
        val flat = Field(Vec(6.0, 0.0), Vec(34.0, 0.0), listOf(Rock(30.0, 38.0, 0.0)), 0.0)
        var found = false
        for (i in 10..100) for (j in 0..100) {
            val p = -i / 100.0 to -j / 100.0
            val bomb = Arrow.fly(flat, Side.LEFT, Arrow.launch(p.first, p.second, ArrowKind.BOMB), kind = ArrowKind.BOMB)
            if (bomb.end is FlightEnd.Blast) {
                found = true
                assertEquals(Side.RIGHT, (bomb.end as FlightEnd.Blast).side)
            }
        }
        assertTrue(found)
    }

    @Test
    fun `the other person's shot is flown here too, and their hit sets this phone's health`() = runTest {
        val repo = FakeRepo(base.copy(status = GameStatus.PLAYING, invitedByYou = false))
        val signals = FakeSignals()
        val duel = duel(repo, signals)
        duel.start("c1", invite = false)
        runCurrent()
        assertEquals(Side.RIGHT, duel.state.value.mySide)
        val field = duel.state.value.field!!
        val (px, py) = hittingPull(field, Side.LEFT, HitPart.HEAD)
        val v = Arrow.launch(px, py)
        signals.flow.emit(RealtimeSignal.GameShot("g1", 1, v.x, v.y))
        runCurrent()
        val arrow = duel.state.value.arrows.single()
        assertFalse(arrow.mine)
        assertEquals(Side.LEFT, arrow.shooter)
        // The same shot twice (a resent signal) is shown once.
        signals.flow.emit(RealtimeSignal.GameShot("g1", 1, v.x, v.y))
        runCurrent()
        assertEquals(1, duel.state.value.arrows.size)
        advanceTimeBy((arrow.flight.duration * 1000).toLong() + 10)
        assertEquals(HitPart.HEAD, duel.state.value.hits.single().part)
        // A hit on the other archer is told to the shooter as "peer" (Jet Duel style): not this phone's health.
        signals.flow.emit(RealtimeSignal.GameHit("g1", 1, "head", 50, 10, "bow", "peer"))
        runCurrent()
        assertEquals(100, duel.state.value.myHp)
        signals.flow.emit(RealtimeSignal.GameHit("g1", 1, "head", 66, 10, "bow", "you"))
        runCurrent()
        assertEquals(66, duel.state.value.myHp)
        assertEquals(GameInfo.LIVES, duel.state.value.myLives)
        // Health at 0 cost a life: the server sends full health and one life fewer.
        signals.flow.emit(RealtimeSignal.GameHit("g1", 1, "head", 100, 9, "bow", "you"))
        runCurrent()
        assertEquals(100, duel.state.value.myHp)
        assertEquals(9, duel.state.value.myLives)
        // Another game's signals are ignored.
        signals.flow.emit(RealtimeSignal.GameHit("other", 2, "head", 1, 1, "bow", "you"))
        runCurrent()
        assertEquals(100, duel.state.value.myHp)
    }

    @Test
    fun `an invite to me is accepted from the screen, and closing a running game leaves it`() = runTest {
        val repo = FakeRepo(base.copy(invitedByYou = false))
        val duel = duel(repo)
        duel.start("c1", invite = false)
        runCurrent()
        assertEquals(DuelPhase.INVITED, duel.state.value.phase)
        duel.accept()
        runCurrent()
        assertEquals(DuelPhase.COUNTDOWN, duel.state.value.phase)
        assertNotNull(duel.state.value.field)
        duel.close()
        runCurrent()
        assertTrue(repo.left)
        assertEquals(DuelPhase.OVER, duel.state.value.phase)
        assertEquals(false, duel.state.value.youWon)
    }

    @Test
    fun `every arrow each, misses are told to the server, and Play again invites anew`() = runTest {
        val repo = FakeRepo(base.copy(status = GameStatus.PLAYING))
        val duel = duel(repo)
        duel.start("c1", invite = true)
        runCurrent()
        advanceTimeBy(DuelController.COUNTDOWN_MS)
        duel.tick()
        // Straight down into the archer's own rock: never a hit.
        repeat(GameInfo.ARROWS) {
            assertTrue(duel.shoot(0.0, 1.0))
            advanceTimeBy(DuelController.RELOAD_MS)
        }
        assertEquals(0, duel.state.value.myArrows)
        assertFalse(duel.shoot(0.0, 1.0))
        advanceTimeBy(Arrow.MAX_TIME.toLong() * 1000)
        assertEquals(GameInfo.ARROWS, repo.hits.size)
        assertTrue(repo.hits.all { it.second == HitPart.MISS })

        repo.game = repo.game.copy(status = GameStatus.OVER, endReason = "arrows", youWon = null)
        advanceTimeBy(DuelController.SIGNALLED_POLL_MS)
        assertEquals(DuelPhase.OVER, duel.state.value.phase)
        repo.game = base.copy(id = "g2")
        duel.rematch()
        runCurrent()
        assertEquals(DuelPhase.WAITING_FOR_PEER, duel.state.value.phase)
        assertEquals(GameInfo.ARROWS, duel.state.value.myArrows)
    }

    @Test
    fun `a shot the server refuses is taken back, and the server's arrow count is believed`() = runTest {
        val repo = FakeRepo(base.copy(status = GameStatus.PLAYING))
        val duel = duel(repo)
        duel.start("c1", invite = true)
        runCurrent()
        advanceTimeBy(DuelController.COUNTDOWN_MS)
        duel.tick()
        repo.refuseShots = true
        duel.select(ArrowKind.FIRE)
        assertTrue(duel.shoot(0.0, 1.0))
        runCurrent()
        assertEquals(GameInfo.ARROWS, duel.state.value.myArrows)
        assertTrue(duel.state.value.arrows.isEmpty())
        assertEquals(0L, duel.cooldownLeftMs(ArrowKind.FIRE))
        assertTrue(repo.hits.isEmpty())

        // The server says 12 left: with nothing in flight, that is what is shown.
        repo.refuseShots = false
        repo.game = repo.game.copy(yourArrows = 12)
        advanceTimeBy(DuelController.SIGNALLED_POLL_MS + 10)
        assertEquals(12, duel.state.value.myArrows)
    }

    @Test
    fun `an invite from the chat menu asks for an Arrow Duel, and a running Jet Duel on the chat is not taken over`() = runTest {
        val repo = FakeRepo(base)
        repo.game = base.copy(kind = GameKind.JET, status = GameStatus.PLAYING)
        val busy = duel(repo)
        busy.start("c1", invite = true)
        runCurrent()
        assertEquals(DuelPhase.FAILED, busy.state.value.phase)
        assertTrue(repo.invites.isEmpty())

        val free = FakeRepo(base).apply { empty = true }
        val fresh = duel(free)
        fresh.start("c1", invite = true)
        runCurrent()
        assertEquals(listOf(GameKind.ARROW), free.invites)
        assertEquals(DuelPhase.WAITING_FOR_PEER, fresh.state.value.phase)
    }
}
