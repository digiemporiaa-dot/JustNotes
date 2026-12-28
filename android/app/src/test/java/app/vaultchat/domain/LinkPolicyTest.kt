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
    private fun reading(down: LinkLevel = LinkLevel.GOOD, up: LinkLevel = LinkLevel.GOOD, cpu: Boolean = false, crowded: LinkLevel = down) =
        LinkReading(down, up, lossInPct = 0.0, lossOutPct = 0.0, jitterMs = 10.0, rttMs = 50.0, newFreezes = 0, cpuLimited = cpu, crowded = crowded)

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
    fun `on a connection that carries too little the picture gets smaller one size at a time, and slowly larger again`() {
        val p = LinkPolicy()
        val sizes = mutableListOf<ReceiveCap>()
        fun LinkPolicy.step(n: Int, r: LinkReading, from: Long) = feed(n, r, from).also { sizes += current.receiveCap }
        var t = p.step(1, reading(down = LinkLevel.SHAKY), 0)
        t = p.step(1, reading(down = LinkLevel.SHAKY), t)
        t = p.step(2, reading(down = LinkLevel.SHAKY), t)
        // Only a really bad one goes to 180p.
        t = p.step(10, reading(down = LinkLevel.SHAKY), t)
        t = p.step(2, reading(down = LinkLevel.BAD), t)
        assertEquals(listOf(ReceiveCap.NONE, ReceiveCap.P540, ReceiveCap.P360, ReceiveCap.P360, ReceiveCap.P180), sizes)
        sizes.clear()
        t = p.step(9, reading(), t)
        repeat(4) { t = p.step(if (it == 0) 1 else 10, reading(), t) }
        assertEquals(listOf(ReceiveCap.P180, ReceiveCap.P360, ReceiveCap.P540, ReceiveCap.P720, ReceiveCap.NONE), sizes)
    }

    @Test
    fun `a very bad connection goes to 360p at once`() {
        val p = LinkPolicy()
        p.feed(2, reading(down = LinkLevel.BAD), 0)
        assertEquals(ReceiveCap.P360, p.current.receiveCap)
    }

    @Test
    fun `picture stops and uneven arrival alone never make a 720p picture small`() {
        // The owner's calls of 2026-12-24: up to 11 stops a minute with hardly any loss. The picture was at 360p for most of them.
        val prev = StatsSample(atMs = 0, packetsReceived = 1_000, freezeCount = 1, recvWidth = 720, recvHeight = 1280)
        val stopped = readLink(prev, StatsSample(atMs = 2_000, packetsReceived = 1_600, packetsLost = 3, freezeCount = 3, jitterMs = 70.0, rttMs = 90.0, recvWidth = 720, recvHeight = 1280))
        assertEquals("shown as shaky", LinkLevel.SHAKY, stopped.down)
        assertEquals(LinkLevel.GOOD, stopped.crowded)
        val p = LinkPolicy()
        p.feed(300, stopped, 0)
        assertEquals(ReceiveCap.NONE, p.current.receiveCap)
        assertFalse(p.current.audioOnly)
    }

    @Test
    fun `loss or a long queue is what makes it smaller`() {
        val prev = StatsSample(atMs = 0, packetsReceived = 1_000)
        assertEquals(LinkLevel.SHAKY, readLink(prev, StatsSample(atMs = 2_000, packetsReceived = 1_096, packetsLost = 4)).crowded)
        assertEquals(LinkLevel.BAD, readLink(prev, StatsSample(atMs = 2_000, packetsReceived = 1_090, packetsLost = 10)).crowded)
        assertEquals(LinkLevel.SHAKY, readLink(prev, StatsSample(atMs = 2_000, packetsReceived = 1_100, rttMs = 400.0)).crowded)
        assertEquals(LinkLevel.GOOD, readLink(prev, StatsSample(atMs = 2_000, packetsReceived = 1_100, rttMs = 120.0, jitterMs = 90.0)).crowded)
    }

    @Test
    fun `1080p goes down to 720p at the first trouble, and stays there after the second time`() {
        val p = LinkPolicy()
        val stops = reading(down = LinkLevel.SHAKY, crowded = LinkLevel.GOOD).copy(recvSize = 1080)
        fun good(size: Int) = reading().copy(recvSize = size)
        var t = p.feed(2, stops, 0)
        assertEquals(ReceiveCap.P720, p.current.receiveCap)
        // Stops at 720p leave it there.
        t = p.feed(20, stops.copy(recvSize = 720), t)
        assertEquals(ReceiveCap.P720, p.current.receiveCap)
        t = p.feed(10, good(720), t)
        assertEquals(ReceiveCap.NONE, p.current.receiveCap)
        t = p.feed(2, stops, t)
        p.feed(300, good(720), t)
        assertEquals("ten good minutes later", ReceiveCap.P720, p.current.receiveCap)
    }

    @Test
    fun `after repeated trouble the picture is full again within about three minutes, not ten`() {
        val p = LinkPolicy()
        var t = 0L
        repeat(6) {
            t = p.feed(4, reading(down = LinkLevel.SHAKY), t)
            assertEquals(ReceiveCap.P360, p.current.receiveCap)
            val from = t
            while (p.current.receiveCap > ReceiveCap.P720) t = p.feed(1, reading(), t)
            assertTrue("${(t - from) / 1000} s", t - from <= 125_000)
        }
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

    private fun fast(bps: Double, up: LinkLevel = LinkLevel.GOOD, cpu: Boolean = false) = reading(up = up, cpu = cpu).copy(upBps = bps)

    @Test
    fun `sixty frames only on an upload with plenty to spare, and back to thirty at once when it is not`() {
        val p = LinkPolicy()
        // Good, but not more than the sharp picture needs.
        var t = p.feed(60, fast(4_000_000.0), 0)
        assertFalse(p.current.smooth)
        t = p.feed(9, fast(6_000_000.0), t)
        assertFalse(p.current.smooth)
        t = p.feed(1, fast(6_000_000.0), t)
        assertTrue(p.current.smooth)
        // A little less keeps it, one bad moment too.
        t = p.feed(20, fast(4_500_000.0), t)
        t = p.feed(1, fast(6_000_000.0, up = LinkLevel.SHAKY), t)
        t = p.feed(1, fast(6_000_000.0), t)
        assertTrue(p.current.smooth)
        t = p.feed(2, fast(3_000_000.0), t)
        assertFalse(p.current.smooth)
        // The second time it has to prove itself for longer.
        t = p.feed(29, fast(6_000_000.0), t)
        assertFalse(p.current.smooth)
        p.feed(1, fast(6_000_000.0), t)
        assertTrue(p.current.smooth)
    }

    @Test
    fun `a phone that cannot keep up, or one whose speed is unknown, stays at thirty`() {
        val busy = LinkPolicy()
        val t = busy.feed(12, fast(6_000_000.0), 0)
        assertTrue(busy.current.smooth)
        busy.feed(2, fast(6_000_000.0, cpu = true), t)
        assertFalse(busy.current.smooth)
        val unknown = LinkPolicy()
        unknown.feed(60, reading(), 0)
        assertFalse(unknown.current.smooth)
    }

    @Test
    fun `the measured upload is read only while video goes out`() {
        val prev = StatsSample(atMs = 0)
        val now = StatsSample(atMs = 2_000, sendWidth = 1280, availableOutgoingBitrate = 5_500_000.0)
        assertEquals(5_500_000.0, readLink(prev, now).upBps!!, 0.0)
        assertNull(readLink(prev, now.copy(sendWidth = null)).upBps)
    }

    @Test
    fun `what is sent of the camera's picture`() {
        // Sharp: one 720p copy with the data its small copies took before.
        assertEquals(VideoQualityPolicy.Sent(1.0, 3_000_000, 30), VideoQualityPolicy.sent(720, 30, cap = null))
        assertEquals(VideoQualityPolicy.Sent(1.0, 4_200_000, 60), VideoQualityPolicy.sent(720, 60, cap = null))
        // A weak network on either side: smaller and lighter, never at 60, from the same camera picture.
        assertEquals(VideoQualityPolicy.Sent(2.0, 800_000, 30), VideoQualityPolicy.sent(720, 60, cap = 360))
        assertEquals(VideoQualityPolicy.Sent(4.0, 250_000, 30), VideoQualityPolicy.sent(720, 30, cap = 180))
        assertEquals(VideoQualityPolicy.Sent(3.0, 250_000, 30), VideoQualityPolicy.sent(540, 30, cap = 180))
        // Never larger than the camera's picture.
        assertEquals(VideoQualityPolicy.Sent(1.0, 800_000, 30), VideoQualityPolicy.sent(360, 30, cap = 360))
    }
}
