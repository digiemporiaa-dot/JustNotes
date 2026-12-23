package app.vaultchat.ui

import app.vaultchat.ui.finance.tree3d.CoinFlight
import app.vaultchat.ui.finance.tree3d.Flying
import app.vaultchat.ui.finance.tree3d.TreeLook
import app.vaultchat.ui.finance.tree3d.TreeScene
import app.vaultchat.ui.game.arrow3d.Mat4
import app.vaultchat.ui.game.arrow3d.Shaders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The money tree of the finance module (D-39). */
class TreeSceneTest {
    private val scene = TreeScene()

    @Test
    fun `every shape is whole`() {
        val all = listOf(scene.island, scene.wood, scene.leaves, scene.hangingCoins, scene.coin, scene.heap, scene.grass, scene.leaf)
        for (m in all) {
            assertTrue(m.vertices.isNotEmpty() && m.vertices.all { it.isFinite() })
            assertEquals(0, m.vertices.size % Shaders.STRIDE)
            assertEquals(0, m.indices.size % 3)
            assertTrue(m.indices.all { it in 0 until m.vertexCount })
        }
        // Light enough for a modest phone.
        assertTrue(all.sumOf { it.indices.size / 3 } < 160_000)
        // Leaves and coins come out between nothing and all, so an empty tree is empty and a full one is full.
        for (m in listOf(scene.leaves, scene.hangingCoins, scene.heap)) assertTrue((9 until m.vertices.size step Shaders.STRIDE).all { m.vertices[it] in 0f..0.98f })
    }

    @Test
    fun `the tree grows with what is saved`() {
        val some = TreeLook.of(100_00, 90_00, 0, null)
        val more = TreeLook.of(100_00, 75_00, 0, null)
        val full = TreeLook.of(100_00, 40_00, 0, null)
        for (look in listOf(TreeLook::size, TreeLook::leaves, TreeLook::coins)) {
            assertTrue(look(some) < look(more) && look(more) < look(full))
            assertEquals(1f, look(full), 1e-4f)
        }
        assertEquals(0f, full.dry, 0f)
        assertEquals("only a goal the user set can be reached", 0f, full.glow, 0f)
    }

    @Test
    fun `it is full and glows at the goal`() {
        assertEquals(0f, TreeLook.of(100_00, 81_00, 0, 20_00).glow, 0f)
        val there = TreeLook.of(100_00, 80_00, 0, 20_00)
        assertEquals(1f, there.glow, 0f)
        assertEquals(1f, there.coins, 0f)
    }

    @Test
    fun `it dries and loses its coins and leaves when more is spent than came in`() {
        val little = TreeLook.of(100_00, 110_00, 0, 20_00)
        val much = TreeLook.of(100_00, 300_00, 0, 20_00)
        assertTrue(little.dry > 0.5f && much.dry > little.dry)
        assertTrue(much.leaves < little.leaves && little.leaves < TreeLook.of(100_00, 100_00, 0, null).leaves)
        assertEquals(0f, little.coins, 0f)
        assertTrue(TreeLook.of(0, 50_00, 0, null).dry > 0.9f)
    }

    @Test
    fun `an empty month is a green sapling and money put aside a heap`() {
        val empty = TreeLook.of(0, 0, 0, null)
        assertEquals(0f, empty.dry, 0f)
        assertEquals(0f, empty.heap, 0f)
        assertTrue(empty.leaves > 0f && empty.size < TreeLook.of(100, 100, 0, null).size)
        assertTrue(TreeLook.of(100_00, 0, 5_00, null).heap < TreeLook.of(100_00, 0, 30_00, null).heap)
        assertTrue(TreeLook.of(0, 0, 5_00, null).heap > 0f)
    }

    @Test
    fun `every frame can be drawn and shows the whole tree between title and sheet`() {
        val looks = listOf(TreeLook.of(0, 0, 0, null), TreeLook.of(100, 40, 30, 50), TreeLook.of(100, 170, 0, null))
        for (look in looks) for ((w, h) in listOf(1080f to 2340f, 720f to 1280f, 2340f to 1080f)) for (step in 0..40) {
            val flying = CoinFlight.entries.map { Flying(it, step * 0.1f) }
            val f = scene.frame(look, flying, step * 0.3f, step * 1.7f, w, h, 0.28f, 0.36f)
            assertTrue((f.viewProj + f.inverse + f.island + f.tree).all { it.isFinite() })
            assertTrue((f.coins + f.leaves).all { m -> m.all { it.isFinite() } })
            assertTrue(f.points.take(f.pointCount * 8).all { it.isFinite() })
            for (y in listOf(0f, 5.7f * look.size)) {
                val p = Mat4.transform(f.viewProj, 0f, y, 0f)
                val at = p[1] / p[3] * 0.5f + 0.5f
                assertTrue("$y at $at", at in 0.28f..0.66f)
            }
            for (side in listOf(-3f, 3f)) assertTrue(Mat4.transform(f.viewProj, side, 0f, 0f).let { it[0] / it[3] } in -1f..1f)
        }
    }

    @Test
    fun `coins in the air land`() {
        val look = TreeLook.of(100, 40, 30, 50)
        fun inAir(f: CoinFlight, age: Float) = scene.frame(look, listOf(Flying(f, age)), 0f, 0f, 1080f, 2340f, 0.3f, 0.3f).coins.size
        for (f in CoinFlight.entries) {
            assertEquals(0, inAir(f, 0f))
            assertTrue(inAir(f, 0.9f) > 5)
            assertEquals(0, inAir(f, 4f))
        }
    }
}
