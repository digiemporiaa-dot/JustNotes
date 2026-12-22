package app.vaultchat.ui

import app.vaultchat.ui.game.arrow3d.Mat4
import app.vaultchat.ui.game.arrow3d.Shaders
import app.vaultchat.ui.wellness.body3d.BodyInput
import app.vaultchat.ui.wellness.body3d.BodyMode
import app.vaultchat.ui.wellness.body3d.BodyScene
import app.vaultchat.ui.wellness.body3d.BodyShaders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** The 3D body of the water and medicine screens (D-37), checked on a plain JVM. */
class BodySceneTest {
    private val scene = BodyScene()

    private fun input(mode: BodyMode, from: Float, to: Float, action: Float?, time: Float = 3f) = BodyInput(mode, time, from, to, action, 0.4f)

    @Test
    fun `the body is one closed skin of a person's size, turned outwards`() {
        val m = scene.meshes[BodyScene.BODY]
        val v = m.vertices
        val s = Shaders.STRIDE
        val ys = (0 until m.vertexCount).map { v[it * s + 1] }
        assertTrue("feet on the floor", abs(ys.min()) < 0.02f)
        assertEquals(1.79f, ys.max(), 0.03f)
        // Every edge joins exactly two triangles, once each way: no holes, so water never leaks out.
        val edges = HashMap<Long, Int>()
        for (t in m.indices.indices step 3) for (e in 0 until 3) {
            val a = m.indices[t + e]
            val b = m.indices[t + (e + 1) % 3]
            val key = minOf(a, b).toLong() * 1_000_000 + maxOf(a, b)
            edges[key] = (edges[key] ?: 0) + if (a < b) 1 else -1
        }
        assertTrue("open or badly turned edges: ${edges.values.count { it != 0 }}", edges.values.count { it != 0 } < edges.size / 1000)
        // The volume of a person this tall (positive only if the skin faces outwards).
        var volume = 0.0
        for (t in m.indices.indices step 3) {
            val p = (0 until 3).map { k -> m.indices[t + k] * s }
            fun c(i: Int, k: Int) = v[p[i] + k].toDouble()
            volume += (c(0, 0) * (c(1, 1) * c(2, 2) - c(1, 2) * c(2, 1)) + c(0, 1) * (c(1, 2) * c(2, 0) - c(1, 0) * c(2, 2)) + c(0, 2) * (c(1, 0) * c(2, 1) - c(1, 1) * c(2, 0))) / 6
        }
        assertTrue("volume $volume m3", volume in 0.04..0.09)
    }

    @Test
    fun `water rises only after the glass has reached the stomach, and to the new share`() {
        fun level(from: Float, to: Float, action: Float?) = scene.frame(input(BodyMode.WATER, from, to, action), 1080f, 2400f, 0.4f, 0.1f).level
        val before = level(0.25f, 0.25f, null)
        assertEquals(before, level(0.25f, 0.5f, 1.2f), 1e-4f)
        assertTrue(level(0.25f, 0.5f, 2.4f) > before)
        assertEquals(level(0.5f, 0.5f, null), level(0.25f, 0.5f, 5f), 1e-4f)
        assertTrue(level(1f, 1f, null) >= 1.79f)
    }

    @Test
    fun `each dose heals more, and the last one heals everything`() {
        fun hurting(share: Float) = scene.frame(input(BodyMode.MEDICINE, share, share, null), 1080f, 2400f, 0.4f, 0.1f).spotColors.toList().chunked(3).count { it[0] > 0.9f }
        assertEquals(BodyShaders.SPOTS, hurting(0f))
        assertTrue(hurting(0.5f) in 1 until BodyShaders.SPOTS)
        assertEquals(0, hurting(1f))
    }

    @Test
    fun `every moment of both animations can be drawn, the figure between the title and the controls`() {
        for (mode in BodyMode.entries) for (step in 0..60) {
            val f = scene.frame(input(mode, 0.3f, 0.6f, step / 10f, 10f + step / 10f), 1080f, 2400f, 0.42f, 0.09f)
            assertTrue(f.draws.isNotEmpty() && f.draws.all { d -> d.mesh in scene.meshes.indices && d.model.none { it.isNaN() || it.isInfinite() } })
            assertTrue((0 until f.pointCount * 8).none { f.points[it].isNaN() })
            for ((y, from, to) in listOf(Triple(0f, 0.42f, 0.6f), Triple(1.79f, 0.7f, 0.91f))) {
                val c = Mat4.transform(f.viewProj, 0f, y, 0f)
                val height = c[1] / c[3] * 0.5f + 0.5f
                assertTrue("y $y at $height of the view", height in from..to)
            }
        }
    }
}
