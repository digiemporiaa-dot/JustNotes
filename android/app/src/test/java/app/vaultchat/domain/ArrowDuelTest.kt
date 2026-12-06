package app.vaultchat.domain

import app.vaultchat.domain.game.arrow.Arrow
import app.vaultchat.domain.game.arrow.ArrowKind
import app.vaultchat.domain.game.arrow.DuelController
import app.vaultchat.domain.game.DuelPhase
import app.vaultchat.domain.game.arrow.Field
import app.vaultchat.domain.game.arrow.FlightEnd
import app.vaultchat.domain.game.GameInfo
import app.vaultchat.domain.game.GameKind
import app.vaultchat.domain.game.GameLink
import app.vaultchat.domain.game.arrow.ArcherMove
import app.vaultchat.domain.game.arrow.Mover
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
    /** Where a flight from the archer on [shooter] first meets the other archer standing at its start, if it does. */
    private fun strikes(field: Field, shooter: Side, px: Double, py: Double, kind: ArrowKind = ArrowKind.NORMAL): Pair<Int, HitPart>? {
        val flight = Arrow.fly(field, shooter, Arrow.launch(px, py, kind), kind = kind)
        return Arrow.strike(field, flight, 0, flight.points.size - 1, field.feet(shooter.other))
    }

    /** A pull (bow drawn) that strikes the other archer on [field], found by trying draws in small steps. */
    private fun hittingPull(field: Field, shooter: Side, part: HitPart? = null): Pair<Double, Double> {
        val dir = if (shooter == Side.LEFT) -1.0 else 1.0
        for (i in 10..100) for (j in -60..100) {
            val px = dir * i / 100.0
            val py = -j / 100.0
            val hit = strikes(field, shooter, px, py)
            if (hit != null && (part == null || hit.second == part)) return px to py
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
    fun `the same launch flies the same way twice, and strikes the other archer only where it stands`() {
        val field = Field.fromSeed(99)
        val (px, py) = hittingPull(field, Side.LEFT)
        val a = Arrow.fly(field, Side.LEFT, Arrow.launch(px, py))
        val b = Arrow.fly(field, Side.LEFT, Arrow.launch(px, py))
        assertEquals(a.points, b.points)
        assertEquals(a.end, b.end)
        val feet = field.feet(Side.RIGHT)
        val (index, _) = Arrow.strike(field, a, 0, a.points.size - 1, feet)!!
        // Checked bit by bit as it flies: not before it gets there.
        assertNull(Arrow.strike(field, a, 0, index - 1, feet))
        assertNotNull(Arrow.strike(field, a, index - 1, index, feet))
        // The archer stepped 2 m back: the same arrow misses.
        assertNull(Arrow.strike(field, a, 0, a.points.size - 1, Vec(feet.x + 2.0, feet.y)))
        // Straight down in front of oneself: into the rock.
        assertTrue(Arrow.fly(field, Side.LEFT, Arrow.launch(0.0, 0.5)).end is FlightEnd.Stuck)
        // A cut flight ends where it struck.
        assertEquals(index + 1, a.cut(index, FlightEnd.Gone).points.size)
    }

    @Test
    fun `hit parts follow the archer's shape`() {
        val field = Field(Vec(6.0, 2.0), Vec(34.0, 1.0), emptyList(), 0.0)
        val left = field.feet(Side.LEFT)
        assertEquals(HitPart.HEAD, field.partAt(left, Vec(6.0, 2.0 + Field.HEAD_Y)))
        assertEquals(HitPart.BODY, field.partAt(left, Vec(6.1, 3.3)))
        assertEquals(HitPart.LEGS, field.partAt(left, Vec(5.9, 2.5)))
        assertNull(field.partAt(left, Vec(7.0, 3.0)))
        assertNull(field.partAt(field.feet(Side.RIGHT), Vec(6.0, 3.0)))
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
        /** What this phone told about the other person's arrows. */
        val struck = mutableListOf<Pair<Int, HitPart>>()
        val froms = mutableListOf<Vec>()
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
        override suspend fun shot(gameId: String, seq: Int, vx: Double, vy: Double, kind: ArrowKind, from: Vec): GameResult<Unit> {
            if (refuseShots) return GameResult.Failed("RATE_LIMITED")
            kinds += kind
            shots += Triple(seq, vx, vy)
            froms += from
            game = game.copy(yourArrows = game.yourArrows - 1)
            return GameResult.Ok(Unit)
        }
        override suspend fun struck(gameId: String, seq: Int, part: HitPart): GameResult<GameInfo> {
            struck += seq to part
            game = game.copy(yourHp = (game.yourHp - part.damage).coerceAtLeast(0))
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

    private class FakeLink : GameLink {
        val sent = mutableListOf<Pair<String, Map<String, Any>>>()
        override fun send(type: String, data: Map<String, Any>): Boolean {
            sent += type to data
            return true
        }
    }

    private fun TestScope.duel(repo: FakeRepo, signals: FakeSignals = FakeSignals(), link: FakeLink = FakeLink()) =
        DuelController(repo, signals, link, backgroundScope, nowMs = { testScheduler.currentTime })

    /** Runs frames of 1/60 s for [ms]. */
    private fun TestScope.play(duel: DuelController, ms: Long) {
        var t = 0L
        while (t < ms) {
            advanceTimeBy(16)
            duel.tick()
            t += 16
        }
        runCurrent()
    }

    @Test
    fun `invite, wait, count down, then shoot from where the archer is, and the other phone tells the hit`() = runTest {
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
        assertEquals(field.launchPoint(Side.LEFT), repo.froms.single())
        val flight = duel.state.value.arrows.single().flight
        play(duel, (flight.duration * 1000).toLong() + 20)
        // Shown striking the other archer here; the health is what the other phone told the server.
        assertTrue(repo.struck.isEmpty())
        assertEquals(Side.RIGHT, duel.state.value.hits.single().side)
        assertEquals(100, duel.state.value.peerHp)
        signals.flow.emit(RealtimeSignal.GameHit("g1", 1, "body", 80, 10, "bow", "peer"))
        runCurrent()
        assertEquals(80, duel.state.value.peerHp)
        assertEquals(100, duel.state.value.myHp)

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
            if (bomb.end is FlightEnd.Stuck && Arrow.blasts(bomb.points.last(), flat.feet(Side.RIGHT))) found = true
        }
        assertTrue(found)
        assertFalse(Arrow.blasts(Vec(30.0, 0.0), flat.feet(Side.RIGHT)))
    }

    @Test
    fun `the other person's shot is flown here too, this phone tells the server where it struck, and the server's health is shown`() = runTest {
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
        play(duel, (arrow.flight.duration * 1000).toLong() + 20)
        assertEquals(HitPart.HEAD, duel.state.value.hits.single().part)
        assertEquals(listOf(1 to HitPart.HEAD), repo.struck)
        assertEquals(100 - HitPart.HEAD.damage, duel.state.value.myHp)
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
    fun `every arrow each, the shooter tells nothing, and Play again invites anew`() = runTest {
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
        play(duel, Arrow.MAX_TIME.toLong() * 1000)
        // How they ended is the other phone's to tell.
        assertTrue(repo.struck.isEmpty())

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
        assertTrue(repo.struck.isEmpty())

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

    @Test
    fun `an archer walks a few metres, cannot walk through rock, and rises on its jetpack until the fuel runs out`() {
        // The left archer on a 2 m pillar from 4.4 to 7.6; ground elsewhere.
        val field = Field(Vec(6.0, 2.0), Vec(34.0, 0.0), listOf(Rock(4.4, 7.6, 2.0), Rock(32.4, 35.6, 0.0)), 0.0)
        var m = Mover(field.feet(Side.LEFT))
        // Off the pillar's edge to the right: falls to the ground and stops at the edge of its zone.
        m = ArcherMove.step(field, Side.LEFT, m, 1.0, false, 2.0)
        assertEquals(6.0 + ArcherMove.ZONE_HALF, m.feet.x, 1e-9)
        assertEquals(0.0, m.feet.y, 1e-9)
        assertTrue(m.onGround)
        // Back to the left: the pillar is a wall.
        m = ArcherMove.step(field, Side.LEFT, m, -1.0, false, 2.0)
        assertEquals(7.6 + ArcherMove.HALF_W, m.feet.x, 1e-9)
        assertEquals(0.0, m.feet.y, 1e-9)
        // The jetpack lifts it over the wall onto the pillar.
        m = ArcherMove.step(field, Side.LEFT, m, 0.0, true, 0.8)
        assertTrue(m.feet.y > 2.0)
        assertTrue(m.flying)
        assertTrue(m.fuel < 1.0)
        m = ArcherMove.step(field, Side.LEFT, m, -1.0, false, 1.0)
        assertEquals(2.0, m.feet.y, 1e-9)
        assertTrue(m.onGround)
        // Never higher than a few metres over its start, and only while there is fuel.
        m = ArcherMove.step(field, Side.LEFT, m, 0.0, true, ArcherMove.FUEL_S + 0.05)
        assertTrue(m.feet.y <= field.ceiling(Side.LEFT) + 1e-9)
        assertEquals(0.0, m.fuel, 1e-9)
        assertFalse(m.flying)
        // Down again, the fuel fills back up.
        m = ArcherMove.step(field, Side.LEFT, m, 0.0, false, 4.0)
        assertTrue(m.onGround)
        assertEquals(1.0, m.fuel, 1e-9)
        // The same steps give the same place at any frame rate.
        val a = ArcherMove.step(field, Side.LEFT, Mover(field.feet(Side.LEFT)), 1.0, true, 0.5)
        var b = Mover(field.feet(Side.LEFT))
        repeat(30) { b = ArcherMove.step(field, Side.LEFT, b, 1.0, true, 0.5 / 30) }
        assertEquals(a.feet.x, b.feet.x, 1e-6)
        assertEquals(a.feet.y, b.feet.y, 1e-6)
    }

    @Test
    fun `the stick moves this archer, its place goes to the other phone, and the other archer is drawn where it says`() = runTest {
        val repo = FakeRepo(base.copy(status = GameStatus.PLAYING))
        val signals = FakeSignals()
        val link = FakeLink()
        val duel = duel(repo, signals, link)
        duel.start("c1", invite = true)
        runCurrent()
        val field = duel.state.value.field!!
        assertEquals(field.feet(Side.LEFT), duel.state.value.me.feet)
        // Not during the countdown.
        duel.steer(1.0, false)
        play(duel, 500)
        assertEquals(field.feet(Side.LEFT), duel.state.value.me.feet)
        play(duel, DuelController.COUNTDOWN_MS)
        play(duel, 400)
        val moved = duel.state.value.me.feet
        assertTrue(moved.x > field.feet(Side.LEFT).x)
        val places = link.sent.filter { it.first == "game.move" }.map { it.second }
        // About 15 a second while it moves.
        assertTrue(places.size in 6..20)
        assertEquals(moved.x, places.last()["x"] as Double, 0.3)
        // Shots leave from where it now is.
        assertTrue(duel.shoot(-0.8, -0.3))
        runCurrent()
        assertEquals(field.launchPoint(Side.LEFT, duel.state.value.me.feet), repo.froms.last())
        // The other archer is drawn where its phone says.
        val there = Vec(field.feet(Side.RIGHT).x - 2.0, field.feet(Side.RIGHT).y)
        signals.flow.emit(RealtimeSignal.GameMove("g1", there.x, there.y, 0.0, 0.0, 0.0, DuelController.FLAG_GROUND))
        runCurrent()
        play(duel, 600)
        assertEquals(there.x, duel.state.value.peerFeet.x, 0.01)
        // Down after losing a life: the stick does nothing for a moment.
        signals.flow.emit(RealtimeSignal.GameHit("g1", 9, "head", 100, 9, "bow", "you"))
        runCurrent()
        val downAt = duel.state.value.me.feet
        play(duel, 500)
        assertEquals(downAt.x, duel.state.value.me.feet.x, 1e-9)
    }

    @Test
    fun `stepping aside dodges an arrow that would have struck, and the phone says it missed`() = runTest {
        val repo = FakeRepo(base.copy(status = GameStatus.PLAYING, invitedByYou = false))
        val signals = FakeSignals()
        val duel = duel(repo, signals)
        duel.start("c1", invite = false)
        runCurrent()
        play(duel, DuelController.COUNTDOWN_MS + 50)
        val field = duel.state.value.field!!
        val (px, py) = hittingPull(field, Side.LEFT, HitPart.HEAD)
        val v = Arrow.launch(px, py)
        signals.flow.emit(RealtimeSignal.GameShot("g1", 1, v.x, v.y, "normal", field.launchPoint(Side.LEFT).x, field.launchPoint(Side.LEFT).y))
        runCurrent()
        // Walk away from it (to the right: away from the left archer) at once.
        duel.steer(1.0, false)
        val flight = duel.state.value.arrows.single().flight
        play(duel, (flight.duration * 1000).toLong() + 100)
        assertEquals(listOf(1 to HitPart.MISS), repo.struck)
        assertTrue(duel.state.value.hits.isEmpty())
        assertEquals(100, duel.state.value.myHp)
    }
}
