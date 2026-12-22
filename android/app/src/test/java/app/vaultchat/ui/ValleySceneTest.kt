package app.vaultchat.ui

import app.vaultchat.ui.wellness.nature3d.ValleyScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The clock alarm's sunrise valley (D-38), checked on a plain JVM. */
class ValleySceneTest {
    private val scene = ValleyScene()

    @Test
    fun `there is a lake between the viewer and the mountains`() {
        assertTrue("the viewer stands on land", ValleyScene.heightAt(0f, ValleyScene.EYE_Z) > 0.3f)
        for (z in listOf(-10f, -20f, -30f)) assertTrue("water at $z", ValleyScene.heightAt(0f, z) < 0f)
        val peaks = (-60..60 step 2).maxOf { ValleyScene.heightAt(it.toFloat(), -160f) }
        assertTrue("mountains $peaks m", peaks in 30f..90f)
    }

    @Test
    fun `the sun rises with the day, over the saddle and into view`() {
        val heights = (0..10).map { ValleyScene.sunAt(it / 10f).y }
        assertEquals(heights.sorted(), heights)
        assertTrue("below the horizon at night", heights.first() < -0.1f)
        val f = scene.frame(1f, 5f, 1080f, 2340f, 0f, 0.1f)
        assertTrue("on the screen", f.sunAt.all { it in 0.1f..0.9f })
        // Nothing of the land stands before the risen sun.
        for (d in 20..240 step 5) {
            val t = d / -f.sun.z
            assertTrue("land in the way at $d m", ValleyScene.heightAt(f.eye.x + f.sun.x * t, f.eye.z - d) < f.eye.y + f.sun.y * t)
        }
    }

    @Test
    fun `every hour can be drawn, birds only by day`() {
        for (step in 0..40) {
            val f = scene.frame(step / 40f, step * 3.7f, 1080f, 2340f, 0.4f, 0.1f)
            assertTrue(f.viewProj.none { it.isNaN() } && f.inverse.none { it.isNaN() || it.isInfinite() })
            assertTrue((0 until f.pointCount * 8).none { f.points[it].isNaN() })
            assertEquals(step / 40f >= 0.3f, f.birds.isNotEmpty())
        }
        for (m in listOf(scene.land, scene.trees, scene.meadow, scene.flowers, scene.bird, scene.water)) {
            assertTrue(m.vertexCount > 0 && m.vertices.none { it.isNaN() } && m.indices.all { it in 0 until m.vertexCount })
        }
    }
}
