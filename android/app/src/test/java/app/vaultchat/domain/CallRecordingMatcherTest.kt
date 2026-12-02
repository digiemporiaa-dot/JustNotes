package app.vaultchat.domain

import app.vaultchat.domain.simrec.CallRecordingMatcher
import app.vaultchat.domain.simrec.RecordingCandidate
import app.vaultchat.domain.simrec.SimCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Picking the right recording file for a call placed from the dialpad (D-34). */
class CallRecordingMatcherTest {
    private val start = 1_000_000_000_000L
    private val end = start + 60_000 // a one-minute call
    private val call = SimCall(clientRef = "sim-1", number = "+91 98765 43210", startedAtMs = start, endedAtMs = end)

    private fun file(name: String, modified: Long, size: Long = 50_000) = RecordingCandidate("/rec/$name", modified, size, name)

    @Test fun `picks the file written around the call, preferring one that carries the number`() {
        val match = CallRecordingMatcher.pick(
            call,
            listOf(
                file("old_call.m4a", start - 10 * 60_000),          // long before the call
                file("Call_9876543210_20261202.m4a", end + 2_000),  // right after, has the number
                file("Voice_memo.m4a", end + 3_000),                // right after, no number, newer
            ),
        )
        assertEquals("Call_9876543210_20261202.m4a", match?.fileName)
    }

    @Test fun `falls back to the newest file in the window when none carries the number`() {
        val match = CallRecordingMatcher.pick(
            call,
            listOf(file("rec_a.amr", end + 1_000), file("rec_b.amr", end + 5_000)),
        )
        assertEquals("rec_b.amr", match?.fileName)
    }

    @Test fun `ignores files outside the time window and empty files`() {
        assertNull(CallRecordingMatcher.pick(call, listOf(file("way_before.m4a", start - 60 * 60_000))))
        assertNull(CallRecordingMatcher.pick(call, listOf(file("way_after.m4a", end + 60 * 60_000))))
        assertNull(CallRecordingMatcher.pick(call, listOf(file("empty.m4a", end + 1_000, size = 10))))
        assertNull(CallRecordingMatcher.pick(call, emptyList()))
    }
}
