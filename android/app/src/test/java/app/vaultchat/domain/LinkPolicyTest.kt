package app.vaultchat.domain

import app.vaultchat.domain.call.CaptureQuality
import app.vaultchat.domain.call.LinkLevel
import app.vaultchat.domain.call.LinkPolicy
import app.vaultchat.domain.call.LinkReading
import app.vaultchat.domain.call.RawStat
import app.vaultchat.domain.call.ReceiveCap
import app.vaultchat.domain.call.StatsSample
import app.vaultchat.domain.call.VideoQualityPolicy
import app.vaultchat.domain.call.WebRtcStats
import app.vaultchat.domain.call.readLink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkPolicyTest {
    private fun reading(down: LinkLevel = LinkLevel.GOOD, up: LinkLevel = LinkLevel.GOOD, cpu: Boolean = false) =
        LinkReading(down, up, lossInPct = 0.0, lossOutPct = 0.0, jitterMs = 10.0, rttMs = 50.0, newFreezes = 0, cpuLimited = cpu)

    /** Feeds [n] readings 2 s apart from [startMs]; returns the time after the last. */
    private fun LinkPolicy.feed(n: Int, r: LinkReading, startMs: Long): Long {
        var t = startMs
        repeat(n) {
            t += 2_000
            update(r, t)
        }
        return t
    }

    @Test
    fun `loss in an interval, not over the whole call`() {
        val prev = StatsSample(atMs = 0, packetsLost = 100, packetsReceived = 10_000)
        val now = StatsSample(atMs = 2_000, packetsLost = 110, packetsReceived = 10_090)
        val r = readLink(prev, now)
        assertEquals(10.0, r.lossInPct!!, 0.001)
        assertEquals(LinkLevel.BAD, r.down)
    }

    @Test
    fun `a clean interval is good both ways`() {
        val prev = StatsSample(atMs = 0, packetsReceived = 1_000)
        val now = StatsSample(atMs = 2_000, packetsReceived = 1_200, rttMs = 60.0, jitterMs = 8.0, sendWidth = 1280, availableOutgoingBitrate = 2_000_000.0)
        val r = readLink(prev, now)
        assertEquals(LinkLevel.GOOD, r.down)
        assertEquals(LinkLevel.GOOD, r.up)
    }

    @Test
    fun `a freeze makes receiving shaky, and the upload estimate counts only while video goes out`() {
        val prev = StatsSample(atMs = 0, packetsReceived = 1_000, freezeCount = 1)
        val sending = StatsSample(atMs = 2_000, packetsReceived = 1_200, freezeCount = 2, sendWidth = 640, availableOutgoingBitrate = 200_000.0)
        val r = readLink(prev, sending)
        assertEquals(LinkLevel.SHAKY, r.down)
        assertEquals(1L, r.newFreezes)
        assertEquals(LinkLevel.BAD, r.up)
        // Camera off: the estimate sinks to the voice, which is not a weak upload.
        assertEquals(LinkLevel.GOOD, readLink(prev, sending.copy(sendWidth = null)).up)
    }

    @Test
    fun `received video is held down fast and let up slowly, one step at a time`() {
        val p = LinkPolicy()
        var t = p.feed(1, reading(down = LinkLevel.SHAKY), 0)
        assertEquals(ReceiveCap.NONE, p.current.receiveCap)
        t = p.feed(1, reading(down = LinkLevel.SHAKY), t)
        assertEquals(ReceiveCap.MEDIUM, p.current.receiveCap)
        t = p.feed(2, reading(down = LinkLevel.BAD), t)
        assertEquals(ReceiveCap.LOW, p.current.receiveCap)
        // A short good spell does not lift it.
        t = p.feed(5, reading(), t)
        assertEquals(ReceiveCap.LOW, p.current.receiveCap)
        // A long one lifts it one step, then another long one the rest.
        t = p.feed(5, reading(), t)
        assertEquals(ReceiveCap.MEDIUM, p.current.receiveCap)
        t = p.feed(9, reading(), t)
        assertEquals(ReceiveCap.MEDIUM, p.current.receiveCap)
        p.feed(1, reading(), t)
        assertEquals(ReceiveCap.NONE, p.current.receiveCap)
    }

    @Test
    fun `one bad sample in a good run lowers nothing`() {
        val p = LinkPolicy()
        var t = p.feed(3, reading(), 0)
        t = p.feed(1, reading(down = LinkLevel.BAD, up = LinkLevel.BAD), t)
        p.feed(1, reading(), t)
        assertEquals(ReceiveCap.NONE, p.current.receiveCap)
        assertFalse(p.current.sendSmall)
        assertFalse(p.current.audioOnly)
    }

    @Test
    fun `a weak upload sends 360p, and a long good run sends the full size again`() {
        val p = LinkPolicy()
        var t = p.feed(2, reading(up = LinkLevel.BAD), 0)
        assertTrue(p.current.sendSmall)
        t = p.feed(9, reading(), t)
        assertTrue(p.current.sendSmall)
        p.feed(1, reading(), t)
        assertFalse(p.current.sendSmall)
    }

    @Test
    fun `audio only after about 14 s very weak, video back after 20 s good`() {
        val p = LinkPolicy()
        var t = p.feed(6, reading(down = LinkLevel.BAD), 0)
        assertFalse(p.current.audioOnly)
        t = p.feed(1, reading(up = LinkLevel.BAD), t)
        assertTrue(p.current.audioOnly)
        t = p.feed(9, reading(), t)
        assertTrue(p.current.audioOnly)
        p.feed(1, reading(), t)
        assertFalse(p.current.audioOnly)
    }

    @Test
    fun `effects pause when the encoder cannot keep up and stay paused a minute`() {
        val p = LinkPolicy()
        var t = p.feed(3, reading(cpu = true), 0)
        assertTrue(p.current.effectsPaused)
        t = p.feed(20, reading(), t)
        assertTrue(p.current.effectsPaused)
        p.feed(10, reading(), t)
        assertFalse(p.current.effectsPaused)
    }

    @Test
    fun `send loss comes from the server's receiver report`() {
        val publisher = listOf(
            RawStat("r1", "remote-inbound-rtp", mapOf("kind" to "video", "fractionLost" to 0.05)),
            RawStat("r2", "remote-inbound-rtp", mapOf("kind" to "audio", "fractionLost" to 0.01)),
        )
        val subscriber = listOf(RawStat("i1", "inbound-rtp", mapOf("kind" to "video", "totalFreezesDuration" to 1.5)))
        val s = WebRtcStats.sample(publisher, subscriber)
        assertEquals(5.0, s.sendLossPct!!, 0.001)
        assertEquals(1.5, s.freezeSec, 0.001)
        assertNull(WebRtcStats.sample(emptyList(), emptyList()).sendLossPct)
    }

    @Test
    fun `a low-memory phone sends at most 540p`() {
        assertEquals(CaptureQuality.P540, VideoQualityPolicy.choose(true, VideoQualityPolicy.THERMAL_NONE, false, lowEndPhone = true))
        assertEquals(CaptureQuality.P1080, VideoQualityPolicy.choose(true, VideoQualityPolicy.THERMAL_NONE, false, lowEndPhone = false))
    }

    @Test
    fun `video that keeps failing comes back later each time, and a calm stretch starts over`() {
        val p = LinkPolicy()
        /** Samples of a good link until the video is back. */
        fun back(from: Long): Pair<Int, Long> {
            var t = from
            var n = 0
            while (p.current.audioOnly) { t = p.feed(1, reading(), t); n++ }
            return n to t
        }
        var t = 0L
        val waits = mutableListOf<Int>()
        repeat(4) {
            t = p.feed(LinkPolicy.AUDIO_ONLY_AFTER, reading(down = LinkLevel.BAD), t)
            val (n, at) = back(t)
            waits += n
            t = at
        }
        assertEquals("20 s, 1 min, 3 min, 3 min", listOf(10, 30, 90, 90), waits)
        t = p.feed(160, reading(), t)
        t = p.feed(LinkPolicy.AUDIO_ONLY_AFTER, reading(down = LinkLevel.BAD), t)
        assertEquals(10, back(t).first)
    }

    @Test
    fun `a link that carries only the voice changes a few times in ten minutes, not every half minute`() {
        val p = LinkPolicy()
        var changes = 0
        var t = 0L
        repeat(300) {
            val before = p.current.audioOnly
            t = p.feed(1, if (before) reading() else reading(up = LinkLevel.BAD), t)
            if (p.current.audioOnly != before) changes++
        }
        assertTrue("$changes changes", changes <= 9)
    }

    @Test
    fun `the smallest copy stays a real picture whatever size the camera sends`() {
        assertEquals(listOf(4.0, 2.0, 1.0), VideoQualityPolicy.layerScales(720, 3))
        assertEquals(listOf(6.0, 3.0, 1.0), VideoQualityPolicy.layerScales(1080, 3))
        // 180p, 270p, 360p: it was 90p, 180p, 360p.
        assertEquals(listOf(2.0, 4.0 / 3.0, 1.0), VideoQualityPolicy.layerScales(360, 3))
        assertEquals(listOf(2.0, 1.0), VideoQualityPolicy.layerScales(360, 2))
        assertEquals(listOf(1.0), VideoQualityPolicy.layerScales(360, 1))
    }
}
