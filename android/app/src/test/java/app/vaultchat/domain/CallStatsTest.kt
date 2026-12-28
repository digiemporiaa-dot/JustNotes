package app.vaultchat.domain

import app.vaultchat.domain.call.CallStatsAggregator
import app.vaultchat.domain.call.RawStat
import app.vaultchat.domain.call.StatsSample
import app.vaultchat.domain.call.WebRtcStats
import app.vaultchat.domain.call.estimateVideoLatencyMs
import app.vaultchat.domain.call.videoKbps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class CallStatsTest {
    private val publisher = listOf(
        RawStat("pair1", "candidate-pair", mapOf("state" to "succeeded", "nominated" to true, "currentRoundTripTime" to 0.042, "localCandidateId" to "lc1")),
        RawStat("lc1", "local-candidate", mapOf("candidateType" to "relay", "protocol" to "udp", "address" to "203.0.113.7")),
        RawStat("o1", "outbound-rtp", mapOf("kind" to "video", "frameWidth" to 640L, "frameHeight" to 360L, "framesPerSecond" to 30.0, "bytesSent" to BigInteger.valueOf(1000), "qualityLimitationReason" to "none")),
        RawStat("o2", "outbound-rtp", mapOf("kind" to "video", "frameWidth" to 1280L, "frameHeight" to 720L, "framesPerSecond" to 29.0, "bytesSent" to BigInteger.valueOf(5000), "qualityLimitationReason" to "bandwidth")),
        RawStat("o3", "outbound-rtp", mapOf("kind" to "audio", "bytesSent" to BigInteger.valueOf(500))),
        RawStat("pair2", "candidate-pair", mapOf("state" to "failed", "currentRoundTripTime" to 9.9)),
    )
    private val subscriber = listOf(
        RawStat("i1", "inbound-rtp", mapOf("kind" to "video", "frameWidth" to 960L, "frameHeight" to 540L, "framesPerSecond" to 24.0, "packetsLost" to 3, "packetsReceived" to 97L, "bytesReceived" to BigInteger.valueOf(8000), "jitter" to 0.004, "freezeCount" to 1L)),
        RawStat("i2", "inbound-rtp", mapOf("kind" to "audio", "packetsLost" to 0, "packetsReceived" to 100L, "bytesReceived" to BigInteger.valueOf(2000), "jitter" to 0.012, "concealmentEvents" to 2L)),
    )

    @Test
    fun `reads the standard WebRTC stats, never addresses`() {
        val s = WebRtcStats.sample(publisher, subscriber)
        assertEquals(42.0, s.rttMs!!, 1e-9)
        assertEquals(12.0, s.jitterMs!!, 1e-9)
        assertEquals(3L, s.packetsLost)
        assertEquals(197L, s.packetsReceived)
        assertEquals(6500L, s.bytesSent)
        assertEquals(10000L, s.bytesReceived)
        assertEquals(1280 to 720, s.sendWidth to s.sendHeight) // the largest simulcast layer
        assertEquals("bandwidth", s.qualityLimitation)
        assertEquals(960 to 540, s.recvWidth to s.recvHeight)
        assertEquals(1L, s.freezeCount)
        assertEquals(2L, s.concealmentEvents)
        assertEquals("relay" to "udp", s.candidateType to s.protocol)
        assertTrue(!s.toString().contains("203.0.113.7"))
    }

    @Test
    fun `empty or odd input gives an empty sample, not a crash`() {
        val s = WebRtcStats.sample(emptyList(), listOf(RawStat("x", "inbound-rtp", mapOf("packetsLost" to "n/a"))))
        assertNull(s.rttMs)
        assertEquals(0L, s.packetsLost)
        assertEquals(emptyMap<String, Any?>(), CallStatsAggregator().summary())
    }

    @Test
    fun `summary survives counters restarting after a reconnect`() {
        val a = CallStatsAggregator()
        a.add(StatsSample(atMs = 0, packetsLost = 0, packetsReceived = 0, bytesReceived = 0))
        a.add(StatsSample(atMs = 2_000, packetsLost = 2, packetsReceived = 148, bytesReceived = 300_000))
        // New peer connection: counters start again from zero (each one drops).
        a.add(StatsSample(atMs = 4_000, packetsLost = 0, packetsReceived = 50, bytesReceived = 200_000, qualityLimitation = "cpu"))
        val s = a.summary()
        assertEquals(1.0, s["lossPct"]) // 2 lost of 200
        assertEquals(1000, s["recvKbpsAvg"]) // 500 kB over 4 s
        assertEquals(100.0, s["qualityLimitedPct"])
        assertEquals("cpu", s["qualityLimitation"])
    }

    @Test
    fun `summary says how long the picture stood still and how often it changed size`() {
        val a = CallStatsAggregator()
        a.add(StatsSample(atMs = 0, recvWidth = 1080, recvHeight = 1920, freezeCount = 1, freezeSec = 0.3))
        // Turned on its side: the same size.
        a.add(StatsSample(atMs = 2_000, recvWidth = 1920, recvHeight = 1080, freezeCount = 3, freezeSec = 1.5))
        a.add(StatsSample(atMs = 4_000, freezeCount = 3, freezeSec = 1.5))
        a.add(StatsSample(atMs = 6_000, recvWidth = 360, recvHeight = 640, freezeCount = 3, freezeSec = 1.5))
        a.add(StatsSample(atMs = 8_000, recvWidth = 1080, recvHeight = 1920, freezeCount = 4, freezeSec = 1.9))
        val s = a.summary()
        assertEquals(4L, s["videoFreezes"])
        assertEquals(1.9, s["videoFreezeSec"])
        assertEquals(2, s["recvSizeChanges"])
        assertEquals("the usual size", 1080, s["recvSizeMid"])
        assertEquals("one of four samples was small", 25.0, s["recvSmallPct"])
    }

    @Test
    fun `the call record names the encoder and stays within the server's limits`() {
        val publisher = listOf(RawStat("o", "outbound-rtp", mapOf("kind" to "video", "frameWidth" to 1280.0, "encoderImplementation" to "SimulcastEncoderAdapter (c2.vendor.vp8.encoder, c2.vendor.vp8.encoder)")))
        val a = CallStatsAggregator()
        a.add(WebRtcStats.sample(publisher, emptyList()).copy(atMs = 0))
        val s = a.summary()
        assertEquals("SimulcastEncoderAdapter (c2.vendor.vp8.e", s["encoder"])
        // The controller adds six more at most; the server takes 40.
        assertTrue("${s.size} values", s.size <= 34)
    }

    @Test
    fun `video latency is half the round trip plus the buffer wait since the last sample`() {
        val first = StatsSample(rttMs = 40.0, videoBufferDelaySec = 3.0, videoBufferFrames = 60)
        val next = StatsSample(rttMs = 60.0, videoBufferDelaySec = 6.0, videoBufferFrames = 120)
        // 30 + (3 s over 60 frames = 50 ms)
        assertEquals(80.0, estimateVideoLatencyMs(first, next)!!, 1e-9)
        // No earlier sample: the average so far.
        assertEquals(20.0 + 50.0, estimateVideoLatencyMs(null, first)!!, 1e-9)
        assertNull(estimateVideoLatencyMs(null, StatsSample()))
    }

    @Test
    fun `reads the receive buffer of the video`() {
        val sub = listOf(RawStat("i1", "inbound-rtp", mapOf("kind" to "video", "frameWidth" to 640L, "jitterBufferDelay" to 1.5, "jitterBufferEmittedCount" to BigInteger.valueOf(30))))
        val s = WebRtcStats.sample(emptyList(), sub)
        assertEquals(1.5, s.videoBufferDelaySec!!, 1e-9)
        assertEquals(30L, s.videoBufferFrames)
    }

    @Test
    fun `video bitrate comes from the received video bytes between two samples`() {
        val first = StatsSample(atMs = 10_000, videoBytesReceived = 1_000_000)
        val next = StatsSample(atMs = 12_000, videoBytesReceived = 1_500_000)
        // 500 kB in 2 s = 2000 kbit/s
        assertEquals(2000.0, videoKbps(first, next)!!, 1e-9)
        assertNull(videoKbps(null, next))
        // A new track restarts the counter: no rate for that step.
        assertNull(videoKbps(next, StatsSample(atMs = 14_000, videoBytesReceived = 10)))
    }

    @Test
    fun `camera frames are read from the video media-source and a still count means a stopped camera`() {
        val pub = publisher.map { if (it.id == "o2") it.copy(members = it.members + ("framesEncoded" to 500L)) else if (it.id == "o1") it.copy(members = it.members + ("framesEncoded" to 300L)) else it } +
            RawStat("ms1", "media-source", mapOf("kind" to "video", "frames" to 1234L)) +
            RawStat("ms2", "media-source", mapOf("kind" to "audio", "frames" to 99L))
        assertEquals(1234L, WebRtcStats.sample(pub, subscriber).sourceFrames)
        assertEquals("all simulcast layers", 800L, WebRtcStats.sample(pub, subscriber).framesEncoded)
        assertNull(WebRtcStats.sample(publisher, subscriber).sourceFrames)
        assertNull(WebRtcStats.sample(publisher, subscriber).framesEncoded)

        fun s(vararg f: Pair<Long?, Long?>) = f.map { StatsSample(sourceFrames = it.first, framesEncoded = it.second) }
        val stall = app.vaultchat.domain.call.CameraStall
        assertTrue("both still", stall.stalled(s(90L to 80L, 120L to 110L, 120L to 110L, 120L to 110L)))
        assertFalse("camera moving", stall.stalled(s(120L to 110L, 120L to 110L, 150L to 110L)))
        assertFalse("source count stuck but encoding goes on (v1003 false restart)", stall.stalled(s(120L to 100L, 120L to 130L, 120L to 160L)))
        assertFalse("encoding paused (nobody watching) but the camera goes on", stall.stalled(s(100L to 50L, 130L to 50L, 160L to 50L)))
        assertFalse("too few samples", stall.stalled(s(120L to 1L, 120L to 1L)))
        assertFalse("never started", stall.stalled(s(0L to 0L, 0L to 0L, 0L to 0L)))
        assertFalse("not reported", stall.stalled(s(null to null, null to null, null to null)))
        assertFalse("encoded count not reported", stall.stalled(s(120L to null, 120L to null, 120L to null)))
    }
}
