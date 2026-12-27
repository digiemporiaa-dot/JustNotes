package app.vaultchat.ui

import app.vaultchat.domain.game.Arena
import app.vaultchat.domain.game.arrow.Field
import app.vaultchat.ui.game.arrow3d.Clouds
import app.vaultchat.ui.game.arrow3d.Look3d
import app.vaultchat.ui.game.arrow3d.Occlusion
import app.vaultchat.ui.game.arrow3d.Scene3d
import app.vaultchat.ui.game.arrow3d.Shaders
import app.vaultchat.ui.game.arrow3d.Sky3d
import app.vaultchat.ui.game.arrow3d.Solid
import app.vaultchat.ui.game.arrow3d.Surfaces
import app.vaultchat.ui.game.arrow3d.V3
import app.vaultchat.ui.game.jet3d.JetScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The surface pictures, the sky as light and the occlusion of the 3D games (owner 2026-12-27), on a plain JVM. */
class Surface3dTest {
    private fun at(layer: Int, x: Int, y: Int, k: Int): Int {
        val n = Surfaces.SIZE
        return Surfaces.maps[((layer * n + Math.floorMod(y, n)) * n + Math.floorMod(x, n)) * 4 + k].toInt() and 255
    }

    @Test
    fun `every surface has relief, its own roughness and dark joints`() {
        assertEquals(Surfaces.SIZE * Surfaces.SIZE * 4 * Surfaces.LAYERS, Surfaces.maps.size)
        val n = Surfaces.SIZE
        for (layer in 0 until Surfaces.LAYERS) {
            for (k in 0 until 4) {
                val all = (0 until n * n step 7).map { at(layer, it % n, it / n, k) }
                // Planks are smooth along their grain.
                val least = if (layer == Surfaces.PLANKS && k == 0) 5 else 60
                assertTrue("layer $layer channel $k: ${all.max() - all.min()}", all.max() - all.min() > least)
                // On the whole a surface leans no way.
                if (k < 2) assertEquals("layer $layer lean $k", 128.0, all.average(), 3.0)
            }
        }
    }

    @Test
    fun `a tile repeats without a seam`() {
        val n = Surfaces.SIZE
        for (layer in 0 until Surfaces.LAYERS) for (k in 2..3) {
            fun step(x: Int, across: Boolean) = (0 until n).sumOf { if (across) abs(at(layer, x, it, k) - at(layer, x - 1, it, k)) else abs(at(layer, it, x, k) - at(layer, it, x - 1, k)) } / n.toDouble()
            for (across in listOf(true, false)) {
                val most = (1 until n).maxOf { step(it, across) }
                assertTrue("layer $layer channel $k", step(0, across) <= most * 1.05 + 1)
            }
        }
    }

    @Test
    fun `the clouds go round the sky without a seam and end before the strip does`() {
        val w = Clouds.WIDTH
        fun thick(x: Int, y: Int) = Clouds.picture[(y * w + x) * 2 + 1].toInt() and 255
        val covered = (0 until w * Clouds.HEIGHT).count { thick(it % w, it / w) > 128 } / (w * Clouds.HEIGHT).toDouble()
        assertTrue("$covered", covered in 0.1..0.6)
        assertTrue((0 until w).all { thick(it, Clouds.HEIGHT - 1) == 0 })
        val seam = (0 until Clouds.HEIGHT).sumOf { abs(thick(0, it) - thick(w - 1, it)) } / Clouds.HEIGHT.toDouble()
        assertTrue("$seam", seam < 12)
    }

    private fun looks(): List<Look3d> = listOf(Scene3d(Field.fromSeed(7)).look, JetScene(Arena.fromSeed(7), 12.5f).look)

    @Test
    fun `the sky holds more light than a screen can show, and lights things from above`() {
        for (look in looks()) {
            val sky = Sky3d(look)
            assertEquals(listOf(64, 32, 16, 8, 4, 2, 1).map { it * it * 24 }, sky.cube.map { it.size })
            assertTrue(sky.cube.all { level -> level.all { it.isFinite() && it >= 0f } })
            assertTrue("brighter than white", sky.cube[0].max() > 1.05f)
            val up = sky.lightOn(V3(0f, 1f, 0f))
            val down = sky.lightOn(V3(0f, -1f, 0f))
            assertTrue(up.sum() > down.sum())
            // As bright from above as the world was lit before.
            assertEquals(look.skyLight.sum(), up.sum(), look.skyLight.sum() * 0.08f)
            for (n in listOf(V3(1f, 0f, 0f), V3(-1f, 0f, 0f), V3(0f, 0f, 1f), V3(0f, 0f, -1f))) assertTrue(sky.lightOn(n).all { it > 0.02f })
        }
    }

    @Test
    fun `a corner is darker than an open field`() {
        val wall = listOf(Solid(0f, 2f, -1f, 3f, -1f, 1f))
        val up = V3(0f, 1f, 0f)
        assertEquals(0f, Occlusion.at(V3(9f, 0f, 0f), up, wall, false), 0f)
        val foot = Occlusion.at(V3(2.05f, 0f, 0f), up, wall, false)
        assertTrue("$foot", foot in 0.25f..0.6f)
        assertTrue(Occlusion.at(V3(3f, 0f, 0f), up, wall, false) < foot)
        // The wall itself: dark at its foot, open higher up, and not hidden by itself.
        val side = V3(1f, 0f, 0f)
        assertTrue(Occlusion.at(V3(2f, 0.05f, 0f), side, wall, true) > 0.25f)
        assertEquals(0f, Occlusion.at(V3(2f, 2.5f, 0f), side, wall, true), 0.01f)
    }

    @Test
    fun `the scenery carries its occlusion`() {
        for (scene in listOf(Scene3d(Field.fromSeed(7)), JetScene(Arena.fromSeed(7), 12.5f))) for (d in scene.scenery) {
            if (d.material !in listOf(Shaders.BRICK, Shaders.TERRAIN)) continue
            val v = scene.meshes[d.mesh].vertices
            val aux = (Shaders.STRIDE - 1 until v.size step Shaders.STRIDE).map { v[it] }
            assertTrue(aux.all { it in 0f..1f })
            assertTrue("material ${d.material}", aux.max() > 0.2f && aux.min() < 0.05f)
        }
    }
}
