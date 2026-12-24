package app.vaultchat.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationIdsTest {
    @Test
    fun `no two notifications share a number`() {
        val ids = NotificationIds::class.java.declaredFields.filter { it.type == Int::class.javaPrimitiveType }.map {
            it.isAccessible = true
            it.getInt(null)
        }
        assertTrue(ids.size >= 11)
        assertEquals(ids.size, ids.toSet().size)
    }
}
