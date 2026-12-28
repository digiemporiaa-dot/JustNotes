package app.vaultchat.domain

import app.vaultchat.domain.call.AutoLight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoLightTest {
    private fun ByteArray.at(i: Int) = this[i].toInt() and 0xFF

    @Test
    fun `a bright picture is left alone, a dark one is brightened slowly`() {
        val l = AutoLight()
        repeat(20) { assertEquals(0f, l.measured(130f)) }
        val steps = List(20) { l.measured(30f) }
        assertEquals("no jump", 1f / AutoLight.STEPS, steps.first())
        assertTrue("about eight seconds to the full lift", steps[15] >= 0.9f)
        assertTrue(steps.zipWithNext().all { (a, b) -> b >= a })
        repeat(20) { l.measured(130f) }
        assertEquals(0f, l.strength)
    }

    @Test
    fun `small changes of the picture do not make it flicker`() {
        val l = AutoLight()
        repeat(30) { l.measured(70f) }
        val settled = l.strength
        repeat(50) { i -> assertEquals(settled, l.measured(if (i % 2 == 0) 68f else 72f)) }
        assertTrue(settled in 0.35f..0.65f)
    }

    @Test
    fun `dark parts are lifted most, black and white stay, colours get stronger`() {
        val b = AutoLight.brightness(1f)
        assertEquals(0, b.at(0))
        assertEquals(255, b.at(255))
        assertTrue("a dark face: ${b.at(45)}", b.at(45) in 85..100)
        assertTrue((1..255).all { b.at(it) >= b.at(it - 1) && b.at(it) >= it })
        val same = AutoLight.brightness(0f)
        assertTrue((0..255).all { same.at(it) == it })
        val c = AutoLight.colour(1f)
        assertEquals("grey stays grey", 128, c.at(128))
        assertEquals(155, c.at(148))
        assertEquals(101, c.at(108))
    }
}
