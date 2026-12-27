package app.vaultchat.ui

import app.vaultchat.domain.game.Arena
import app.vaultchat.domain.game.Soldier
import app.vaultchat.domain.game.Weapon
import app.vaultchat.domain.game.arrow.ArrowKind
import app.vaultchat.domain.game.arrow.Field
import app.vaultchat.domain.game.arrow.Side
import app.vaultchat.domain.game.arrow.Vec
import app.vaultchat.ui.game.arrow.ArcherBody
import app.vaultchat.ui.game.arrow3d.ArcherLook
import app.vaultchat.ui.game.arrow3d.Batches
import app.vaultchat.ui.game.arrow3d.Camera3d
import app.vaultchat.ui.game.arrow3d.Chunk
import app.vaultchat.ui.game.arrow3d.Draw
import app.vaultchat.ui.game.arrow3d.Frame3d
import app.vaultchat.ui.game.arrow3d.Mat4
import app.vaultchat.ui.game.arrow3d.Quality
import app.vaultchat.ui.game.arrow3d.Scene3d
import app.vaultchat.ui.game.arrow3d.Shaders
import app.vaultchat.ui.game.arrow3d.Snapshot3d
import app.vaultchat.ui.game.arrow3d.SplitMesh
import app.vaultchat.ui.game.arrow3d.Zoom
import app.vaultchat.ui.game.arrow3d.extent
import app.vaultchat.ui.game.jet3d.JetCamera
import app.vaultchat.ui.game.jet3d.JetScene
import app.vaultchat.ui.game.jet3d.JetSnapshot
import app.vaultchat.ui.game.jet3d.TrooperLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What keeps the 3D games at 60 frames a second (owner 2026-12-25), on a plain JVM. */
class Smooth3dTest {
    private fun arrowFrame(scene: Scene3d): Frame3d {
        val looks = Side.entries.map { side ->
            val aim = if (side == Side.LEFT) Vec(0.8, 0.5) else Vec(-0.8, 0.5)
            ArcherLook(side, ArcherBody(side).pose(scene.field.feet(side), aim, 0.7, 1.0), aim, side == Side.LEFT, false, side == Side.RIGHT, 0.7, ArrowKind.FIRE, true)
        }
        return scene.frame(Snapshot3d(1_000L, false, looks, emptyList(), emptyList()), Camera3d(2400f, 1080f, false))
    }

    private fun jetFrame(scene: JetScene): Frame3d {
        fun trooper(x: Double, mine: Boolean) =
            TrooperLook(Soldier(x, 6.0, 3.0, 2.0, false, 0.5, true), 0.3, Weapon.RIFLE, mine, 1.0, 30, null, 9_999, 9_999)
        return scene.draw(JetSnapshot(50_000L, 22f, 8f, listOf(trooper(20.0, true), trooper(24.0, false)), emptyList(), emptyList()), 2400f, 1080f)
    }

    @Test
    fun `cutting a mesh into blocks keeps every triangle`() {
        for (scene in listOf(Scene3d(Field.fromSeed(7)), JetScene(Arena.fromSeed(7), 12.5f))) for (d in scene.scenery) {
            val mesh = scene.meshes[d.mesh]
            val split = SplitMesh.of(mesh)
            fun triangles(ix: IntArray) = (ix.indices step 3).map { Triple(ix[it], ix[it + 1], ix[it + 2]) }.groupingBy { it }.eachCount()
            assertEquals(triangles(mesh.indices), triangles(split.indices))
            assertEquals(mesh.indices.size, split.chunks.sumOf { it.count })
            assertTrue(split.chunks.zipWithNext().all { (a, b) -> a.first + a.count == b.first })
        }
    }

    @Test
    fun `only blocks off the screen are left out`() {
        val cam = JetCamera(2400f, 1080f, 22f, 8f, 12.5f)
        val m = cam.viewProj
        val scene = JetScene(Arena.fromSeed(7), 12.5f)
        var all = 0
        var drawn = 0
        for (d in scene.scenery) {
            val mesh = scene.meshes[d.mesh]
            val split = SplitMesh.of(mesh)
            split.visible(m) { _, count -> drawn += count }
            for (c: Chunk in split.chunks) {
                all += c.count
                if (SplitMesh.inView(c, m)) continue
                for (k in c.first until c.first + c.count) {
                    val o = split.indices[k] * Shaders.STRIDE
                    val p = Mat4.transform(m, mesh.vertices[o], mesh.vertices[o + 1], mesh.vertices[o + 2])
                    val inside = p[3] > 0f && kotlin.math.abs(p[0]) <= p[3] && kotlin.math.abs(p[1]) <= p[3]
                    assertFalse("material ${d.material}", inside)
                }
            }
        }
        assertTrue("$drawn of $all", drawn < all * 0.75)
    }

    @Test
    fun `everything that moves is drawn once, in few draws`() {
        val arrow = Scene3d(Field.fromSeed(7))
        val jet = JetScene(Arena.fromSeed(7), 12.5f)
        for ((scene, frame) in listOf(arrow to arrowFrame(arrow), jet to jetFrame(jet))) {
            val b = Batches(scene)
            b.build(frame)
            val moving = frame.draws.filter { !it.fixed }
            assertEquals(scene.scenery.size, frame.draws.size - moving.size)
            // Only parts smaller than a pixel may be missing.
            assertTrue("${b.copies} of ${moving.size}", b.copies in (moving.size * 0.7).toInt()..moving.size)
            assertEquals(b.copies, b.solid.sumOf { it.count } + b.clear.size)
            assertTrue("${b.solid.size} draws", b.solid.size <= 24)
            assertEquals(moving.count { it.alpha < 1f }, b.clear.size)
            val all = b.all
            val triangles = b.solid.sumOf { it.count * all[it.mesh].indices.size / 3 }
            assertTrue("$triangles triangles", triangles * 2 < moving.sumOf { scene.meshes[it.mesh].indices.size / 3 })
            // Each copy has a real place, colour and one of the materials the figures' program knows.
            for (k in 0 until b.copies) {
                val o = k * Batches.FLOATS
                for (i in 0 until Batches.FLOATS) assertTrue(b.data[o + i].isFinite())
                assertTrue(b.data[o + 17].toInt() in listOf(Shaders.PLAIN, Shaders.GLOW, Shaders.ICE, Shaders.SKIN, Shaders.CLOTH, Shaders.METAL))
            }
        }
    }

    @Test
    fun `an archer close up keeps its full shape`() {
        val scene = Scene3d(Field.fromSeed(7))
        val b = Batches(scene)
        fun used(zoom: Zoom): Set<Int> {
            val far = arrowFrame(scene)
            b.build(Frame3d(Camera3d(2400f, 1080f, false, zoom), far.lightViewProj, far.draws, far.particles, 0f, far.lightPos, far.lightColor, 0))
            return b.solid.map { it.mesh }.toSet()
        }
        val own = (scene.meshes.size - Scene3d.OWN_SHAPES until scene.meshes.size).filter { scene.meshes[it].indices.size > 6_000 }.toSet()
        assertTrue(own.isNotEmpty())
        assertTrue("small: coarser copies", used(Zoom.NONE).none { it in own && b.all[it].extent() < 0.6f })
        assertTrue("close: the shapes themselves", used(Zoom.NONE.pinch(2400f, 1080f, 600f, 700f, 600f, 700f, 9f)).containsAll(own))
    }

    @Test
    fun `a copy keeps its place and look`() {
        val scene = Scene3d(Field.fromSeed(7))
        val model = Mat4.along(app.vaultchat.ui.game.arrow3d.V3(3f, 4f, 0f), app.vaultchat.ui.game.arrow3d.V3(5f, 6f, 1f), 0.5f)
        val d = Draw(Scene3d.BOX, model, floatArrayOf(0.1f, 0.2f, 0.3f), Shaders.METAL, 0.4f)
        val f = arrowFrame(scene)
        val b = Batches(scene)
        b.build(Frame3d(f.camera, f.lightViewProj, listOf(d), f.particles, 0f, f.lightPos, f.lightColor, 0))
        val p = Mat4.transform(model, 0.3f, -0.2f, 0.4f)
        for (r in 0 until 3) assertEquals(p[r], b.data[r * 4] * 0.3f + b.data[r * 4 + 1] * -0.2f + b.data[r * 4 + 2] * 0.4f + b.data[r * 4 + 3], 1e-5f)
        assertEquals(listOf(0.1f, 0.2f, 0.3f, 0.4f, 1f, Shaders.METAL.toFloat()), b.data.slice(12..17))
    }

    /** Plays [seconds] at [fps]; the time after it. */
    private fun Quality.play(from: Long, seconds: Int, fps: Int, gpuLate: Boolean): Long {
        var t = from
        repeat(seconds * fps) {
            t += 1_000_000_000L / fps
            frame(t, gpuLate)
        }
        return t
    }

    @Test
    fun `the picture gets fewer pixels only when the GPU is too slow`() {
        val good = Quality()
        good.play(1L, 20, 60, true)
        assertEquals(0, good.level)
        assertEquals(60, good.fps)
        // Slow, but not because of the GPU.
        val busy = Quality()
        busy.play(1L, 20, 40, false)
        assertEquals(0, busy.level)
        val slow = Quality()
        val t = slow.play(1L, 5, 40, true)
        assertTrue(slow.level in 1..2)
        val level = slow.level
        slow.play(t, 20, 60, true)
        assertEquals("it stays once it is smooth", level, slow.level)
        // Never below the last level; a pause does not count as slow.
        assertEquals(3, Quality(3).apply { play(1L, 20, 20, true) }.level)
        val paused = Quality()
        for (k in 1..50) paused.frame(k * 500_000_000L, true)
        assertEquals(0, paused.level)
    }

    @Test
    fun `fewer pixels at each level, never more than the screen has`() {
        val scales = (0..3).map { Quality.scale(it, 2400, 1080) }
        assertTrue(scales.zipWithNext().all { (a, b) -> b < a })
        assertEquals(1f, Quality.scale(0, 1280, 720), 0f)
    }

    @Test
    fun `the noise picture lets two layers be read at once`() {
        val t = Shaders.noiseTexture()
        val n = Shaders.NOISE_SIZE
        for ((x, y) in listOf(0 to 0, 5 to 9, 250 to 251)) {
            assertEquals(t[((y + 17) % n * n + (x + 37) % n) * 2], t[(y * n + x) * 2 + 1])
        }
    }
}
