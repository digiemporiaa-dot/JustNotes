package app.vaultchat.domain.call

import kotlin.math.roundToInt

/** One WebRTC stats entry, copied out of the SDK so the parsing below runs on a plain JVM. */
data class RawStat(val id: String, val type: String, val members: Map<String, Any?>)

/** What one stats poll says about the call (docs/08-calling.md §11). Counters are cumulative. */
data class StatsSample(
    val atMs: Long = 0,
    val rttMs: Double? = null,
    val jitterMs: Double? = null,
    val packetsLost: Long = 0,
    val packetsReceived: Long = 0,
    val bytesSent: Long = 0,
    val bytesReceived: Long = 0,
    val sendWidth: Int? = null,
    val sendHeight: Int? = null,
    val sendFps: Double? = null,
    val recvWidth: Int? = null,
    val recvHeight: Int? = null,
    val recvFps: Double? = null,
    /** Why the sent video was limited: "bandwidth", "cpu", "other" or "none". */
    val qualityLimitation: String? = null,
    val freezeCount: Long = 0,
    val concealmentEvents: Long = 0,
    /** "host", "srflx", "prflx" or "relay"; never an address. */
    val candidateType: String? = null,
    val protocol: String? = null,
    /** The sender's bandwidth estimate for this connection, bits per second (candidate-pair stats). */
    val availableOutgoingBitrate: Double? = null,
    /** Received video: total seconds frames waited in the jitter buffer, and how many frames left it (cumulative). */
    val videoBufferDelaySec: Double? = null,
    val videoBufferFrames: Long = 0,
    /** Estimated delay of the received video, ms (see [estimateVideoLatencyMs]); set by the caller from two samples. */
    val videoLatencyMs: Double? = null,
    /** Bytes of the received video only (cumulative), for its bitrate. */
    val videoBytesReceived: Long = 0,
    /** Bitrate of the received video since the last sample, kilobits per second (see [videoKbps]); set by the caller. */
    val videoKbps: Double? = null,
    /** Sent packets lost on the way to the server, % (the server's latest receiver report, worst of audio/video). */
    val sendLossPct: Double? = null,
    /** Total time the received video stood still, seconds (cumulative). */
    val freezeSec: Double = 0.0,
    /**
     * Frames the camera has delivered to this phone's video source so far ("media-source" stats), before any encoding, so
     * it keeps counting when nobody watches; null where the phone does not report it.
     */
    val sourceFrames: Long? = null,
    /** Video frames this phone has encoded so far, all layers (outbound-rtp); null where not reported. */
    val framesEncoded: Long? = null,
    /** What encodes the sent video (e.g. a chip's encoder or "libvpx"), as WebRTC names it. */
    val encoder: String? = null,
) {
    /** The received picture's short side (the phone may be held either way), px. */
    val recvSize: Int? get() = if (recvWidth != null && recvHeight != null) minOf(recvWidth, recvHeight) else null
}

/**
 * The received video's bitrate between two samples, kbit/s (owner 2026-12-04: show the call's real bitrate, to see
 * whether it reaches its ceiling). Null without an earlier sample, when no time passed, or when the counter went back
 * (a new video track).
 */
fun videoKbps(prev: StatsSample?, now: StatsSample): Double? {
    if (prev == null) return null
    val ms = now.atMs - prev.atMs
    val bytes = now.videoBytesReceived - prev.videoBytesReceived
    if (ms <= 0 || bytes < 0) return null
    return bytes * 8.0 / ms
}

/**
 * About how late the received video is (owner 2026-12-04: show the video's latency next to its quality): half this
 * phone's round trip to the server plus how long each frame waited in the receive buffer since [prev]. An estimate: the
 * other phone's own leg to the server and the camera/encoder/screen time are not in WebRTC's statistics. Null without a
 * round-trip time.
 */
fun estimateVideoLatencyMs(prev: StatsSample?, now: StatsSample): Double? {
    val rtt = now.rttMs ?: return null
    val delay = now.videoBufferDelaySec
    val before = prev?.videoBufferDelaySec
    val frames = now.videoBufferFrames - (prev?.videoBufferFrames ?: 0)
    val buffered = when {
        delay != null && before != null && frames > 0 && delay >= before -> (delay - before) / frames * 1000
        delay != null && now.videoBufferFrames > 0 -> delay / now.videoBufferFrames * 1000
        else -> 0.0
    }
    return rtt / 2 + buffered
}

/** Reads the standard WebRTC stats types (inbound-rtp, outbound-rtp, candidate-pair, local-candidate). */
object WebRtcStats {
    fun sample(publisher: List<RawStat>, subscriber: List<RawStat>): StatsSample {
        val all = publisher + subscriber
        val byId = all.associateBy { it.id }

        // The pair in use: nominated and succeeded. RTT from the publisher side when available.
        val pairs = all.filter { it.type == "candidate-pair" && it.str("state") == "succeeded" && it.members["nominated"] != false }
        val pair = pairs.firstOrNull { it.num("currentRoundTripTime") != null } ?: pairs.firstOrNull()
        val local = pair?.str("localCandidateId")?.let { byId[it] }

        val inbound = subscriber.filter { it.type == "inbound-rtp" }
        val inVideo = inbound.filter { it.kind() == "video" }.maxByOrNull { it.num("frameWidth") ?: 0.0 }
        val inAudio = inbound.filter { it.kind() == "audio" }

        // Simulcast sends several layers: describe the largest one.
        val outVideo = publisher.filter { it.type == "outbound-rtp" && it.kind() == "video" }.maxByOrNull { it.num("frameWidth") ?: 0.0 }

        return StatsSample(
            rttMs = pair?.num("currentRoundTripTime")?.times(1000),
            jitterMs = inbound.mapNotNull { it.num("jitter") }.maxOrNull()?.times(1000),
            packetsLost = inbound.sumOf { it.long("packetsLost") },
            packetsReceived = inbound.sumOf { it.long("packetsReceived") },
            bytesSent = publisher.filter { it.type == "outbound-rtp" }.sumOf { it.long("bytesSent") },
            bytesReceived = inbound.sumOf { it.long("bytesReceived") },
            sendWidth = outVideo?.num("frameWidth")?.toInt(),
            sendHeight = outVideo?.num("frameHeight")?.toInt(),
            sendFps = outVideo?.num("framesPerSecond"),
            recvWidth = inVideo?.num("frameWidth")?.toInt(),
            recvHeight = inVideo?.num("frameHeight")?.toInt(),
            recvFps = inVideo?.num("framesPerSecond"),
            qualityLimitation = outVideo?.str("qualityLimitationReason"),
            freezeCount = inbound.sumOf { it.long("freezeCount") },
            concealmentEvents = inAudio.sumOf { it.long("concealmentEvents") },
            candidateType = local?.str("candidateType"),
            protocol = local?.str("protocol"),
            availableOutgoingBitrate = pairs.firstNotNullOfOrNull { it.num("availableOutgoingBitrate") },
            videoBufferDelaySec = inVideo?.num("jitterBufferDelay"),
            videoBufferFrames = inVideo?.long("jitterBufferEmittedCount") ?: 0,
            videoBytesReceived = inVideo?.long("bytesReceived") ?: 0,
            sendLossPct = publisher.filter { it.type == "remote-inbound-rtp" }.mapNotNull { it.num("fractionLost") }.maxOrNull()?.times(100),
            freezeSec = inbound.sumOf { it.num("totalFreezesDuration") ?: 0.0 },
            sourceFrames = publisher.filter { it.type == "media-source" && it.kind() == "video" }
                .mapNotNull { it.num("frames")?.toLong() }.takeIf { it.isNotEmpty() }?.sum(),
            framesEncoded = publisher.filter { it.type == "outbound-rtp" && it.kind() == "video" }
                .mapNotNull { it.num("framesEncoded")?.toLong() }.takeIf { it.isNotEmpty() }?.sum(),
            encoder = outVideo?.str("encoderImplementation")?.take(40),
        )
    }

    private fun RawStat.num(key: String): Double? = (members[key] as? Number)?.toDouble()
    private fun RawStat.long(key: String): Long = (members[key] as? Number)?.toLong() ?: 0
    private fun RawStat.str(key: String): String? = members[key]?.toString()
    private fun RawStat.kind(): String? = str("kind") ?: str("mediaType")
}

/**
 * Turns the samples of one call into the end-of-call summary: min/avg/max and totals, not a time
 * series (docs/08 §11). Counters that restart (a new connection after a reconnect) are handled by
 * summing only increases. Keys and values fit the server's diagnostics limits (≤ 40 keys).
 */
class CallStatsAggregator {
    private val samples = mutableListOf<StatsSample>()

    fun add(sample: StatsSample) {
        samples += sample
    }

    fun summary(): Map<String, Any?> {
        if (samples.isEmpty()) return emptyMap()
        val rtt = samples.mapNotNull { it.rttMs }
        val jitter = samples.mapNotNull { it.jitterMs }
        val lost = increase { it.packetsLost }
        val received = increase { it.packetsReceived }
        val spanMs = (samples.last().atMs - samples.first().atMs).coerceAtLeast(0)
        val limited = samples.mapNotNull { it.qualityLimitation }
        val last = samples.last()
        return linkedMapOf(
            "statsSamples" to samples.size,
            "rttMsMin" to rtt.minOrNull()?.roundToInt(),
            "rttMsAvg" to rtt.averageOrNull()?.roundToInt(),
            "rttMsMax" to rtt.maxOrNull()?.roundToInt(),
            "jitterMsAvg" to jitter.averageOrNull()?.roundToInt(),
            "jitterMsMax" to jitter.maxOrNull()?.roundToInt(),
            "lossPct" to if (lost + received > 0) round1(100.0 * lost / (lost + received)) else null,
            // Rates count only what was sent between the first and last sample.
            "sendKbpsAvg" to kbps(increase(fromFirstSample = true) { it.bytesSent }, spanMs),
            "recvKbpsAvg" to kbps(increase(fromFirstSample = true) { it.bytesReceived }, spanMs),
            "sendResMax" to resolution(samples.mapNotNull { s -> s.sendWidth?.let { it to (s.sendHeight ?: 0) } }),
            "recvResMax" to resolution(samples.mapNotNull { s -> s.recvWidth?.let { it to (s.recvHeight ?: 0) } }),
            "sendFpsAvg" to samples.mapNotNull { it.sendFps }.averageOrNull()?.let(::round1),
            "recvFpsAvg" to samples.mapNotNull { it.recvFps }.averageOrNull()?.let(::round1),
            "qualityLimitedPct" to if (limited.isEmpty()) null else round1(100.0 * limited.count { it != "none" } / limited.size),
            "qualityLimitation" to limited.filter { it != "none" }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key,
            "videoFreezes" to increase { it.freezeCount },
            // How long the picture stood still in all, and how often it changed size (owner 2026-12-24).
            "videoFreezeSec" to round1(increase { (it.freezeSec * 1000).toLong() } / 1000.0),
            "recvSizeChanges" to samples.mapNotNull { it.recvSize }.zipWithNext().count { (a, b) -> a != b },
            // How sharp the call really was: the usual size, and how much of it was small (owner 2026-12-28).
            "recvSizeMid" to samples.mapNotNull { it.recvSize }.sorted().let { if (it.isEmpty()) null else it[it.size / 2] },
            "recvSmallPct" to samples.mapNotNull { it.recvSize }.let { s -> if (s.isEmpty()) null else round1(100.0 * s.count { it < 540 } / s.size) },
            "encoder" to samples.mapNotNull { it.encoder }.lastOrNull(),
            "audioConcealmentEvents" to increase { it.concealmentEvents },
            "path" to listOfNotNull(last.candidateType, last.protocol).joinToString("/").ifEmpty { null },
        )
    }

    /**
     * Total growth of a cumulative counter; a drop means it restarted, so the new value is all growth.
     * Counted from zero (the call's start) unless [fromFirstSample].
     */
    private fun increase(fromFirstSample: Boolean = false, counter: (StatsSample) -> Long): Long {
        var total = 0L
        var previous = if (fromFirstSample) counter(samples.first()) else 0L
        for (s in if (fromFirstSample) samples.drop(1) else samples) {
            val v = counter(s)
            total += if (v >= previous) v - previous else v
            previous = v
        }
        return total
    }

    private fun kbps(bytes: Long, spanMs: Long): Int? = if (spanMs <= 0) null else (bytes * 8.0 / spanMs).roundToInt()

    private fun resolution(sizes: List<Pair<Int, Int>>): String? = sizes.maxByOrNull { it.first * it.second }?.let { "${it.first}x${it.second}" }

    private fun List<Double>.averageOrNull(): Double? = if (isEmpty()) null else average()

    private fun round1(v: Double): Double = (v * 10).roundToInt() / 10.0
}
