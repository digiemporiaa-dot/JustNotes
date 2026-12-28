package app.vaultchat.domain

import app.vaultchat.domain.call.CallKind
import app.vaultchat.domain.call.CallPhase
import app.vaultchat.domain.call.CallState
import app.vaultchat.domain.call.CallWindowRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CallWindowRulesTest {
    @Test
    fun `only a running video call gets a window outside the app`() {
        val running = CallPhase.entries.filter { CallWindowRules.wanted(CallState(phase = it, kind = CallKind.VIDEO)) }
        assertEquals(listOf(CallPhase.CONNECTING, CallPhase.ACTIVE, CallPhase.RECONNECTING), running)
        assertFalse(CallPhase.entries.any { CallWindowRules.wanted(CallState(phase = it, kind = CallKind.VOICE)) })
    }
}
