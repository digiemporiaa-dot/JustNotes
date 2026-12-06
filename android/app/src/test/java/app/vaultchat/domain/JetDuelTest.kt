package app.vaultchat.domain

import app.vaultchat.domain.game.Arena
import app.vaultchat.domain.game.Block
import app.vaultchat.domain.game.DuelController
import app.vaultchat.domain.game.DuelPhase
import app.vaultchat.domain.game.GameInfo
import app.vaultchat.domain.game.GameLink
import app.vaultchat.domain.game.GameKind
import app.vaultchat.domain.game.GameRepository
import app.vaultchat.domain.game.GameResult
import app.vaultchat.domain.game.GameStatus
import app.vaultchat.domain.game.HitPart
import app.vaultchat.domain.game.Side
import app.vaultchat.domain.game.Soldier
import app.vaultchat.domain.game.Sticks
import app.vaultchat.domain.game.Vec
import app.vaultchat.domain.game.Weapon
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
import kotlin.math.PI
import kotlin.random.Random

@OptIn(ExperimentalCoroutinesApi::class)
class JetDuelTest {
    private val flat = Arena(listOf(Block(-2.0, -3.0, Arena.WIDTH + 2, 0.0, Block.Kind.GROUND)))

    @Test
    fun `a seed always builds the same arena, mirrored, inside the map, with clear starts`() {
        for (seed in listOf(1, 42, 123_456, Int.MAX_VALUE, -7)) {
            val a = Arena.fromSeed(seed)
            assertEquals(a.blocks, Arena.fromSeed(seed).blocks)
            assertTrue(a.blocks.size > 10)
            for (b in a.blocks.filter { it.kind != Block.Kind.GROUND }) {
                assertTrue(b.left >= 0 && b.right <= Arena.WIDTH && b.top < Arena.HEIGHT)
                // Every block has its mirror image (or is its own, in the middle).
                assertTrue(a.blocks.any { m -> kotlin.math.abs(m.left - (Arena.WIDTH - b.right)) < 1e-9 && m.bottom == b.bottom })
            }
            for (side in Side.entries) assertTrue(a.clear(a.spawn(side).x, a.spawn(side).y))
        }
    }

    @Test
    fun `soldiers walk, fly with the jetpack until the fuel runs out, fall and land`() {
        var s = Soldier(10.0, 0.0, onGround = true)
        repeat(60) { s = s.step(1.0 / 60, 1.0, false, flat) }
        assertTrue(s.x > 15.0 && s.x < 17.5)
        assertEquals(0.0, s.y, 1e-9)
        assertTrue(s.onGround)
        // Up with the stick: it rises while there is fuel.
        repeat(60) { s = s.step(1.0 / 60, 0.0, true, flat) }
        assertTrue(s.y > 3.0)
        assertTrue(s.fuel < 0.7)
        repeat(240) { s = s.step(1.0 / 60, 0.0, true, flat) }
        assertEquals(0.0, s.fuel, 1e-9)
        // Out of fuel it falls back down and the tank fills up again on the ground.
        repeat(240) { s = s.step(1.0 / 60, 0.0, false, flat) }
        assertEquals(0.0, s.y, 1e-9)
        assertTrue(s.onGround)
        assertTrue(s.fuel > 0.9)
    }

    @Test
    fun `ledges and walls stop a soldier, and a ledge can be landed on`() {
        val arena = Arena(flat.blocks + Block(20.0, 0.0, 21.0, 3.0, Block.Kind.WALL) + Block(5.0, 4.0, 12.0, 4.7))
        var s = Soldier(15.0, 0.0, onGround = true)
        repeat(120) { s = s.step(1.0 / 60, 1.0, false, arena) }
        assertEquals(20.0 - Soldier.HALF_W, s.x, 1e-3)
        // Fly up beside the ledge, then over it and down onto it.
        s = Soldier(13.0, 0.0, onGround = true)
        repeat(50) { s = s.step(1.0 / 60, 0.0, true, arena) }
        assertTrue(s.y > 4.7)
        repeat(30) { s = s.step(1.0 / 60, -1.0, false, arena) }
        repeat(120) { s = s.step(1.0 / 60, 0.0, false, arena) }
        assertEquals(4.7, s.y, 1e-6)
        assertTrue(s.onGround)
        // From below, the ledge is a ceiling.
        s = Soldier(8.0, 0.0, onGround = true)
        repeat(120) { s = s.step(1.0 / 60, 0.0, true, arena) }
        assertTrue(s.y + Soldier.HEIGHT <= 4.0 + 1e-6)
    }

    @Test
    fun `bullets hit the head, body or legs, and blocks stop them`() {
        val feet = Vec(30.0, 0.0)
        assertEquals(HitPart.HEAD, Soldier.hitTest(feet, Vec(20.0, 1.56), Vec(40.0, 1.56))!!.second)
        assertEquals(HitPart.BODY, Soldier.hitTest(feet, Vec(20.0, 1.0), Vec(40.0, 1.0))!!.second)
        assertEquals(HitPart.LEGS, Soldier.hitTest(feet, Vec(20.0, 0.3), Vec(40.0, 0.3))!!.second)
        assertNull(Soldier.hitTest(feet, Vec(20.0, 2.2), Vec(40.0, 2.2)))
        assertNull(Soldier.hitTest(feet, Vec(20.0, 1.0), Vec(29.0, 1.0)))
        val wall = Arena(flat.blocks + Block(25.0, 0.0, 26.0, 3.0))
        assertEquals(0.25, wall.firstBlock(Vec(20.0, 1.0), Vec(40.0, 1.0))!!, 1e-9)
        assertNull(wall.firstBlock(Vec(20.0, 4.0), Vec(40.0, 4.0)))
        // The damage is the server's (backend WEAPONS).
        assertEquals(30, Weapon.PISTOL.damage(HitPart.HEAD))
        assertEquals(9, Weapon.RIFLE.damage(HitPart.BODY))
    }

    private class FakeRepo(var game: GameInfo) : GameRepository {
        var left = false
        val invites = mutableListOf<GameKind>()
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
    }

    private class FakeSignals : RealtimeSignals {
        val flow = MutableSharedFlow<RealtimeSignal>(extraBufferCapacity = 8)
        override val signals = flow
        override val connected = MutableStateFlow(true)
    }

    private class FakeLink : GameLink {
        val sent = mutableListOf<Pair<String, Map<String, Any>>>()
        override fun send(type: String, data: Map<String, Any>): Boolean {
            sent += type to data
            return true
        }
        fun of(type: String) = sent.filter { it.first == type }.map { it.second }
    }

    private val base = GameInfo("g1", "c1", GameStatus.INVITED, invitedByYou = true, seed = 7, yourHp = 100, peerHp = 100,
        peerUsername = "bob", youWon = null, endReason = null)

    private fun TestScope.duel(repo: FakeRepo, signals: FakeSignals = FakeSignals(), link: FakeLink = FakeLink()) =
        DuelController(repo, signals, link, backgroundScope, nowMs = { testScheduler.currentTime }, random = Random(1))

    /** Runs frames of 1/60 s for [ms] with the sticks held. */
    private fun TestScope.play(duel: DuelController, ms: Long, sticks: Sticks = Sticks()) {
        var t = 0L
        while (t < ms) {
            advanceTimeBy(16)
            duel.frame(sticks)
            t += 16
        }
    }

    @Test
    fun `invite, count down, then move and fire, the place and shots go to the other phone`() = runTest {
        val repo = FakeRepo(base)
        val link = FakeLink()
        val duel = duel(repo, link = link)
        duel.start("c1", invite = true)
        runCurrent()
        assertEquals(DuelPhase.WAITING_FOR_PEER, duel.state.value.phase)
        repo.game = repo.game.copy(status = GameStatus.PLAYING)
        advanceTimeBy(DuelController.SIGNALLED_POLL_MS + 10)
        assertEquals(DuelPhase.COUNTDOWN, duel.state.value.phase)
        val start = duel.state.value.me
        assertEquals(Arena.SPAWN_X, start.x, 1e-9)
        // No shots during the countdown, but walking is fine.
        play(duel, 500, Sticks(moveX = 1.0, aimX = 1.0, aiming = true))
        assertTrue(link.of("game.fire").isEmpty())
        assertTrue(duel.state.value.me.x > start.x)
        assertTrue(link.of("game.move").isNotEmpty())
        assertEquals("g1", link.of("game.move").last()["gameId"])
        play(duel, DuelController.COUNTDOWN_MS)
        assertEquals(DuelPhase.PLAYING, duel.state.value.phase)
        // A full push on the right stick fires the pistol at its own pace, and the magazine runs down.
        play(duel, 1_000, Sticks(aimX = 1.0, aiming = true))
        val fired = link.of("game.fire")
        assertTrue(fired.size in 3..4)
        assertEquals("pistol", fired.first()["weapon"])
        assertEquals(Weapon.PISTOL.magazine - fired.size, duel.state.value.ammo[Weapon.PISTOL])
        // A light push only aims.
        val before = fired.size
        play(duel, 500, Sticks(aimX = 0.0, aimY = 0.3, aiming = true))
        assertEquals(before, link.of("game.fire").size)
        assertEquals(PI / 2, duel.state.value.myAim, 1e-9)
        // The rifle fires much faster; an empty magazine reloads by itself.
        duel.switchWeapon()
        play(duel, 6_500, Sticks(aimX = 1.0, aiming = true))
        val rifle = link.of("game.fire").drop(before)
        assertTrue(rifle.size > Weapon.RIFLE.magazine)
        assertTrue(rifle.all { it["weapon"] == "rifle" })
    }

    @Test
    fun `a bullet that strikes the other soldier is claimed once, and the server's answer sets their health`() = runTest {
        val repo = FakeRepo(base.copy(status = GameStatus.PLAYING))
        val signals = FakeSignals()
        val link = FakeLink()
        val duel = duel(repo, signals, link)
        duel.start("c1", invite = true)
        runCurrent()
        play(duel, DuelController.COUNTDOWN_MS + 50)
        // The other soldier stands 10 m to the right on the open ground.
        val me = duel.state.value.me
        signals.flow.emit(RealtimeSignal.GameMove("g1", me.x + 10, 0.0, 0.0, 0.0, PI, 4))
        runCurrent()
        play(duel, 400)
        play(duel, 40, Sticks(aimX = 1.0, aiming = true))
        play(duel, 400)
        val hits = link.of("game.hit")
        assertEquals(1, hits.size)
        assertEquals(1, hits.single()["seq"])
        assertTrue(hits.single()["part"] in listOf("head", "body"))
        assertEquals(Side.RIGHT, duel.state.value.impacts.last().side)
        signals.flow.emit(RealtimeSignal.GameHit("g1", 1, "body", 82, 10, "pistol", "peer"))
        runCurrent()
        assertEquals(82, duel.state.value.peerHp)
        // Their life is lost: they go down for a moment, and bullets pass over them meanwhile.
        signals.flow.emit(RealtimeSignal.GameHit("g1", 2, "head", 100, 9, "pistol", "peer"))
        runCurrent()
        assertEquals(9, duel.state.value.peerLives)
        assertTrue(duel.state.value.peerDown(testScheduler.currentTime))
        play(duel, 40, Sticks(aimX = 1.0, aiming = true))
        play(duel, 400)
        assertEquals(1, link.of("game.hit").size)
    }

    @Test
    fun `the other phone's shots fly here, a lost life puts this soldier down, then back at the start`() = runTest {
        val repo = FakeRepo(base.copy(status = GameStatus.PLAYING, invitedByYou = false))
        val signals = FakeSignals()
        val link = FakeLink()
        val duel = duel(repo, signals, link)
        duel.start("c1", invite = false)
        runCurrent()
        assertEquals(Side.RIGHT, duel.state.value.mySide)
        play(duel, DuelController.COUNTDOWN_MS + 50)
        signals.flow.emit(RealtimeSignal.GameFire("g1", 1, 10.0, 1.3, 0.0, "rifle"))
        signals.flow.emit(RealtimeSignal.GameFire("g1", 1, 10.0, 1.3, 0.0, "rifle"))
        runCurrent()
        assertEquals(1, duel.state.value.bullets.count { !it.mine })
        signals.flow.emit(RealtimeSignal.GameHit("g1", 1, "body", 91, 10, "rifle", "you"))
        runCurrent()
        assertEquals(91, duel.state.value.myHp)
        // Walk away from the start, then lose a life.
        play(duel, 600, Sticks(moveX = -1.0))
        assertTrue(duel.state.value.me.x < Arena.WIDTH - Arena.SPAWN_X - 2)
        signals.flow.emit(RealtimeSignal.GameHit("g1", 2, "head", 100, 9, "rifle", "you"))
        runCurrent()
        assertEquals(9, duel.state.value.myLives)
        val downAt = duel.state.value.me.x
        play(duel, 500, Sticks(moveX = -1.0, aimX = -1.0, aiming = true))
        assertEquals(downAt, duel.state.value.me.x, 1e-9)
        assertTrue(link.of("game.fire").isEmpty())
        play(duel, DuelController.RESPAWN_MS)
        assertEquals(Arena.WIDTH - Arena.SPAWN_X, duel.state.value.me.x, 1e-6)
        // Another game's signals are ignored.
        signals.flow.emit(RealtimeSignal.GameHit("other", 2, "head", 1, 1, "rifle", "you"))
        runCurrent()
        assertEquals(100, duel.state.value.myHp)
    }

    @Test
    fun `an invite to me is accepted from the screen, closing leaves it, and Play again invites anew`() = runTest {
        val repo = FakeRepo(base.copy(invitedByYou = false))
        val duel = duel(repo)
        duel.start("c1", invite = false)
        runCurrent()
        assertEquals(DuelPhase.INVITED, duel.state.value.phase)
        duel.accept()
        runCurrent()
        assertEquals(DuelPhase.COUNTDOWN, duel.state.value.phase)
        assertNotNull(duel.state.value.arena)
        val ends = duel.state.value.roundEndsAtMs - duel.state.value.countdownEndsAtMs
        assertEquals(DuelController.ROUND_MS, ends)
        duel.close()
        runCurrent()
        assertTrue(repo.left)
        assertEquals(DuelPhase.OVER, duel.state.value.phase)
        assertEquals(false, duel.state.value.youWon)
        repo.game = base.copy(id = "g2")
        duel.rematch()
        runCurrent()
        assertEquals(DuelPhase.WAITING_FOR_PEER, duel.state.value.phase)
        assertFalse(duel.state.value.myDown(testScheduler.currentTime))
    }

    @Test
    fun `a Jet Duel invite says jet, and a running Arrow Duel on the chat is not shown here`() = runTest {
        val busy = FakeRepo(base.copy(kind = GameKind.ARROW, status = GameStatus.PLAYING))
        val blocked = duel(busy)
        blocked.start("c1", invite = true)
        runCurrent()
        assertEquals(DuelPhase.FAILED, blocked.state.value.phase)
        assertTrue(busy.invites.isEmpty())

        val repo = FakeRepo(base).apply { empty = true }
        val duel = duel(repo)
        duel.start("c1", invite = true)
        runCurrent()
        assertEquals(listOf(GameKind.JET), repo.invites)
        assertEquals(DuelPhase.WAITING_FOR_PEER, duel.state.value.phase)
        // An Arrow Duel offered later on the same chat is left to the Arrow Duel screen.
        repo.game = base.copy(id = "g2", kind = GameKind.ARROW, invitedByYou = false)
        advanceTimeBy(DuelController.SIGNALLED_POLL_MS + 10)
        assertEquals("g1", duel.state.value.game?.id)
    }
}
