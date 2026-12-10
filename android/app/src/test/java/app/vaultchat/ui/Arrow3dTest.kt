package app.vaultchat.ui

import app.vaultchat.domain.game.arrow.Arrow
import app.vaultchat.domain.game.arrow.ArrowKind
import app.vaultchat.domain.game.arrow.Field
import app.vaultchat.domain.game.arrow.HitMark
import app.vaultchat.domain.game.arrow.HitPart
import app.vaultchat.domain.game.arrow.LiveArrow
import app.vaultchat.domain.game.arrow.Side
import app.vaultchat.domain.game.arrow.Vec
import app.vaultchat.ui.game.arrow.ArcherBody
import app.vaultchat.ui.game.arrow3d.ArcherLook
import app.vaultchat.ui.game.arrow3d.Camera3d
import app.vaultchat.ui.game.arrow3d.Mat4
import app.vaultchat.ui.game.arrow3d.Scene3d
import app.vaultchat.ui.game.arrow3d.Shaders
import app.vaultchat.ui.game.arrow3d.Snapshot3d
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.min

/** The 3D Arrow Duel (owner 2026-12-10): the camera, the towers and a frame, checked on a plain JVM. */
class Arrow3dTest {
    /** The 2D view's mapping (DuelView.of), which the touches and the drawn overlays use. */
    private fun flat(w: Float, h: Float, mirror: Boolean, x: Double, y: Double): Pair<Float, Float> {
        val scale = min(w / 43f, h * 0.84f / 15f)
        val left = (w - 43f * scale) / 2f
        val wx = if (mirror) Field.WIDTH - x else x
        return Pair(left + (wx + 1.5).toFloat() * scale, h * 0.84f - y.toFloat() * scale)
    }

    @Test
    fun `the camera shows the game plane where the 2D view does`() {
        for ((w, h) in listOf(2400f to 1080f, 1920f to 1080f, 2340f to 1080f, 1600f to 1200f)) {
            for (mirror in listOf(false, true)) {
                val cam = Camera3d(w, h, mirror)
                for ((x, y) in listOf(0.0 to 0.0, 5.5 to 3.0, 20.0 to 12.0, 40.0 to 1.5, 33.3 to 7.7)) {
                    val p = cam.screen(x.toFloat(), y.toFloat(), 0f)
                    val q = flat(w, h, mirror, x, y)
                    assertEquals("x at $x,$y ($w x $h, mirror $mirror)", q.first, p[0], 0.05f)
                    assertEquals("y at $x,$y ($w x $h, mirror $mirror)", q.second, p[1], 0.05f)
                }
            }
        }
    }

    @Test
    fun `the inverse view undoes the view`() {
        val cam = Camera3d(2400f, 1080f, true)
        val m = Mat4.mul(cam.invViewProj, cam.viewProj)
        for (i in 0 until 16) assertEquals(if (i % 5 == 0) 1f else 0f, m[i], 1e-3f)
    }

    @Test
    fun `the towers stand flat exactly where the rocks of the rules are`() {
        for (seed in listOf(1, 7, 42, 1234)) {
            val field = Field.fromSeed(seed)
            val scene = Scene3d(field)
            val stone = scene.meshes[Scene3d.FIRST_STATIC + 2]
            for (rock in field.rocks) {
                // The highest flat face over the rock's middle is its top.
                var top = Float.NEGATIVE_INFINITY
                val v = stone.vertices
                for (i in 0 until stone.vertexCount) {
                    val x = v[i * Shaders.STRIDE]
                    val y = v[i * Shaders.STRIDE + 1]
                    val z = v[i * Shaders.STRIDE + 2]
                    val ny = v[i * Shaders.STRIDE + 4]
                    val over = x >= rock.left - 0.1 && x <= rock.right + 0.1
                    if (over && z > 0f && ny > 0.99f) top = maxOf(top, y)
                    // Nothing stands up where the archer walks (the battlements are at the back).
                    if (x > rock.left && x < rock.right && z > -0.6f && z < 0.6f) assertTrue("above the top (seed $seed)", y <= rock.top + 1e-4)
                }
                assertEquals("tower top (seed $seed)", rock.top.toFloat(), top, 1e-4f)
            }
        }
    }

    @Test
    fun `a frame with every kind of arrow builds without gaps`() {
        val field = Field.fromSeed(7)
        val scene = Scene3d(field)
        val now = 50_000L
        val looks = Side.entries.map { side ->
            val body = ArcherBody(side)
            val aim = if (side == Side.LEFT) Vec(0.8, 0.5) else Vec(-0.8, 0.5)
            ArcherLook(side, body.pose(field.feet(side), aim, 0.7, now / 1000.0), aim, side == Side.LEFT, false, side == Side.RIGHT, 0.7, ArrowKind.FIRE, side == Side.RIGHT)
        }
        val arrows = ArrowKind.entries.mapIndexed { k, kind ->
            val flight = Arrow.fly(field, Side.LEFT, Arrow.launch(-0.7, -0.45, kind), kind = kind)
            LiveArrow(k, Side.LEFT, flight, now - 300L * (k + 1), true, kind)
        }
        val hits = listOf(HitMark(Side.RIGHT, HitPart.HEAD, Vec(35.0, 3.0), Vec(1.0, 0.0), now - 100, ArrowKind.ICE))
        val frame = scene.frame(Snapshot3d(now, false, looks, arrows, hits), Camera3d(2400f, 1080f, false))
        assertTrue(frame.draws.size > 100)
        assertTrue(frame.particles.count > 20)
        assertEquals(3, frame.lightCount)
        for (d in frame.draws) {
            assertTrue("mesh ${d.mesh}", d.mesh in scene.meshes.indices)
            assertTrue("model", d.model.none { it.isNaN() || it.isInfinite() })
        }
        for (i in 0 until frame.particles.count * 8) assertTrue(!frame.particles.data[i].isNaN())
    }

    @Test
    fun `shapes face outwards`() {
        val scene = Scene3d(Field.fromSeed(3))
        // Every triangle of the unit sphere winds counter-clockwise seen from outside.
        val m = scene.meshes[Scene3d.SPHERE]
        val v = m.vertices
        fun p(i: Int) = floatArrayOf(v[i * Shaders.STRIDE], v[i * Shaders.STRIDE + 1], v[i * Shaders.STRIDE + 2])
        var t = 0
        while (t < m.indices.size) {
            val a = p(m.indices[t]); val b = p(m.indices[t + 1]); val c = p(m.indices[t + 2])
            val ux = b[0] - a[0]; val uy = b[1] - a[1]; val uz = b[2] - a[2]
            val vx = c[0] - a[0]; val vy = c[1] - a[1]; val vz = c[2] - a[2]
            val nx = uy * vz - uz * vy; val ny = uz * vx - ux * vz; val nz = ux * vy - uy * vx
            val mx = a[0] + b[0] + c[0]; val my = a[1] + b[1] + c[1]; val mz = a[2] + b[2] + c[2]
            assertTrue(nx * mx + ny * my + nz * mz >= -1e-6f)
            t += 3
        }
    }
}
