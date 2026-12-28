package app.vaultchat.domain.call

import kotlin.math.max

/** How a direction of the call's connection is doing right now. */
enum class LinkLevel { GOOD, SHAKY, BAD }

/**
 * The connection between two stats samples (2 s apart), read from WebRTC's own numbers (owner 2026-12-04: measure
 * first, so the call reacts in seconds instead of waiting for LiveKit's rating). [down]: what this phone receives;
 * [up]: what it sends.
 */
data class LinkReading(
    val down: LinkLevel,
    val up: LinkLevel,
    /** Received packets lost in this interval, %. Null when nothing came in. */
    val lossInPct: Double?,
    /** Sent packets the server reports lost, %. */
    val lossOutPct: Double?,
    val jitterMs: Double?,
    val rttMs: Double?,
    /** Received video stops ("freezes") in this interval. */
    val newFreezes: Long,
    /** The phone's encoder could not keep up (WebRTC: quality limited by CPU). */
    val cpuLimited: Boolean,
    /** How much this phone could send, bits per second, as WebRTC measures it; null while no video goes out. */
    val upBps: Double? = null,
    /** The received picture's short side, px; null while none comes in. */
    val recvSize: Int? = null,
    /**
     * Whether more video comes in than the connection carries: packets get lost or queue up for long. Only then does a smaller
     * picture help. A stop without loss, or uneven arrival (jitter), is not that (measured 2026-12-24: as many stops at 360p).
     */
    val crowded: LinkLevel = LinkLevel.GOOD,
)

/** Reads one interval. Thresholds are deliberately simple; tune them from real calls (docs/IMPLEMENTATION_PLAN.md). */
fun readLink(prev: StatsSample?, now: StatsSample): LinkReading {
    val lostDelta = if (prev == null) null else (now.packetsLost - prev.packetsLost).takeIf { it >= 0 }
    val recvDelta = if (prev == null) null else (now.packetsReceived - prev.packetsReceived).takeIf { it >= 0 }
    val lossIn = if (lostDelta != null && recvDelta != null && lostDelta + recvDelta > 0) {
        100.0 * lostDelta / (lostDelta + recvDelta)
    } else {
        null
    }
    val freezes = if (prev == null) 0 else max(0, now.freezeCount - prev.freezeCount)
    val rtt = now.rttMs
    val jitter = now.jitterMs
    val lossOut = now.sendLossPct

    val down = when {
        (lossIn ?: 0.0) >= 8 || (jitter ?: 0.0) >= 80 || (rtt ?: 0.0) >= 600 || (freezes >= 1 && (lossIn ?: 0.0) >= 3) -> LinkLevel.BAD
        (lossIn ?: 0.0) >= 2 || (jitter ?: 0.0) >= 40 || (rtt ?: 0.0) >= 350 || freezes >= 1 -> LinkLevel.SHAKY
        else -> LinkLevel.GOOD
    }
    val crowded = when {
        (lossIn ?: 0.0) >= 8 || (rtt ?: 0.0) >= 600 -> LinkLevel.BAD
        (lossIn ?: 0.0) >= 3 || (rtt ?: 0.0) >= 350 -> LinkLevel.SHAKY
        else -> LinkLevel.GOOD
    }
    val bandwidthLimited = now.qualityLimitation == "bandwidth"
    // The estimate only means something while video goes out (with the camera off or paused it sinks to the voice).
    val estimate = now.availableOutgoingBitrate.takeIf { now.sendWidth != null }
    val up = when {
        (lossOut ?: 0.0) >= 8 || (rtt ?: 0.0) >= 600 || (estimate != null && estimate < 250_000) -> LinkLevel.BAD
        (lossOut ?: 0.0) >= 2 || (rtt ?: 0.0) >= 350 || (estimate != null && estimate < 600_000) || bandwidthLimited -> LinkLevel.SHAKY
        else -> LinkLevel.GOOD
    }
    return LinkReading(down, up, lossIn, lossOut, jitter, rtt, freezes, cpuLimited = now.qualityLimitation == "cpu", upBps = estimate, recvSize = now.recvSize, crowded = crowded)
}

/** The largest picture this phone asks of the other one, by its short side ([px]; null: no limit). */
enum class ReceiveCap(val px: Int?) { NONE(null), P720(720), P540(540), P360(360), P180(180) }

/** What the call should do now; the media layer acts on changes only. */
data class LinkAdvice(
    /** Hold the received video at this layer or below (stops it jumping between sizes). */
    val receiveCap: ReceiveCap = ReceiveCap.NONE,
    /** Send the camera at 360p: the upload cannot carry more. */
    val sendSmall: Boolean = false,
    /** Pause both videos and keep the voice: the connection is too weak for video. */
    val audioOnly: Boolean = false,
    /**
     * The phone cannot encode the video in time: night mode pauses, and with background blur on the camera sends 360p. The
     * blur itself never stops on its own: the room behind the person would show without them knowing.
     */
    val effectsPaused: Boolean = false,
    /**
     * Send 60 frames a second instead of 30: only while the upload has plenty to spare (owner 2026-12-24: sharp video first, 60
     * fps on a fast network). On less, the same data is better spent on fewer, sharper frames.
     */
    val smooth: Boolean = false,
)

/**
 * Turns a stream of [LinkReading]s into [LinkAdvice] (owner 2026-12-04: smooth video on a weak network). Down fast,
 * up slowly: two weak samples (≈4 s) lower things at once; going back up needs a long good run and moves one step at a
 * time, so the picture does not jump between sizes — every jump costs a short stop while the new layer starts.
 */
class LinkPolicy {
    private var advice = LinkAdvice()
    private var downWeak = 0
    private var crowded = 0
    private var veryCrowded = 0
    private var clear = 0
    private var downGood = 0
    private var upBad = 0
    private var upGood = 0
    private var veryBad = 0
    private var allGood = 0
    private var cpu = 0
    private var effectsPausedAt = 0L
    private var lastCapChangeAt = 0L
    /** How often a picture larger than 720p had to be made smaller in this call. */
    private var largeDrops = 0
    private val videoPauses = Patience()
    private val sizeDrops = Patience()
    /** At most a minute: a picture that stays small for long is what the owner saw as "dhundhli" (2026-12-28). */
    private val receiveDrops = Patience(longest = 3)
    private val smoothDrops = Patience()
    private var fast = 0
    private var notFast = 0

    val current: LinkAdvice get() = advice

    fun update(r: LinkReading, nowMs: Long): LinkAdvice {
        downWeak = if (r.down != LinkLevel.GOOD) downWeak + 1 else 0
        crowded = if (r.crowded != LinkLevel.GOOD) crowded + 1 else 0
        veryCrowded = if (r.crowded == LinkLevel.BAD) veryCrowded + 1 else 0
        clear = if (r.crowded == LinkLevel.GOOD) clear + 1 else 0
        downGood = if (r.down == LinkLevel.GOOD) downGood + 1 else 0
        upBad = if (r.up == LinkLevel.BAD) upBad + 1 else 0
        upGood = if (r.up == LinkLevel.GOOD) upGood + 1 else 0
        veryBad = if (r.crowded == LinkLevel.BAD || r.up == LinkLevel.BAD) veryBad + 1 else 0
        allGood = if (r.crowded == LinkLevel.GOOD && r.up == LinkLevel.GOOD) allGood + 1 else 0
        cpu = if (r.cpuLimited) cpu + 1 else 0

        var cap = advice.receiveCap
        when {
            // More than 720p is given up at the first trouble of any kind, stops included: it is the hardest to deliver.
            downWeak >= DOWN_AFTER && cap == ReceiveCap.NONE && (r.recvSize ?: 0) > LARGE -> {
                cap = ReceiveCap.P720
                largeDrops++
                downWeak = 0
                crowded = 0
                veryCrowded = 0
            }
            // Below that only when the connection really carries too little, one size at a time.
            veryCrowded >= DOWN_AFTER && cap < ReceiveCap.P180 -> {
                cap = if (cap < ReceiveCap.P360) ReceiveCap.P360 else ReceiveCap.P180
                crowded = 0
                veryCrowded = 0
            }
            crowded >= DOWN_AFTER && cap < ReceiveCap.P360 -> {
                cap = if (cap < ReceiveCap.P540) ReceiveCap.P540 else ReceiveCap.P360
                crowded = 0
                veryCrowded = 0
            }
            cap == ReceiveCap.P720 -> {
                // Too much for this connection twice: 720p for the rest of the call (owner 2026-12-24).
                if (largeDrops < LARGE_TRIES && downGood >= UP_AFTER && nowMs - lastCapChangeAt >= HOLD_MS) cap = ReceiveCap.NONE
            }
            clear >= UP_AFTER * receiveDrops.factor && cap != ReceiveCap.NONE && nowMs - lastCapChangeAt >= HOLD_MS -> {
                cap = ReceiveCap.entries[cap.ordinal - 1]
                clear = 0
            }
        }
        if (cap != advice.receiveCap) lastCapChangeAt = nowMs
        receiveDrops.follow(lowered = cap > ReceiveCap.P720, nowMs)

        val sendSmall = when {
            upBad >= DOWN_AFTER -> true
            upGood >= UP_AFTER * sizeDrops.factor -> false
            else -> advice.sendSmall
        }
        sizeDrops.follow(lowered = sendSmall, nowMs)
        val audioOnly = when {
            veryBad >= AUDIO_ONLY_AFTER -> true
            allGood >= VIDEO_BACK_AFTER * videoPauses.factor -> false
            else -> advice.audioOnly
        }
        videoPauses.follow(lowered = audioOnly, nowMs)
        // Paused effects stay paused for a while: with them off the CPU limit goes away, which says nothing about
        // whether they would fit again.
        val effectsPaused = when {
            cpu >= CPU_AFTER -> true
            advice.effectsPaused && nowMs - effectsPausedAt >= EFFECTS_PAUSE_MS -> false
            else -> advice.effectsPaused
        }
        if (effectsPaused && !advice.effectsPaused) effectsPausedAt = nowMs

        val good = r.up == LinkLevel.GOOD && !r.cpuLimited
        fast = if (good && r.upBps != null && r.upBps >= SMOOTH_FROM_BPS) fast + 1 else 0
        notFast = if (!good || (r.upBps != null && r.upBps < SMOOTH_UNTIL_BPS)) notFast + 1 else 0
        val smooth = when {
            sendSmall || audioOnly || effectsPaused || notFast >= DOWN_AFTER -> false
            fast >= UP_AFTER * smoothDrops.factor -> true
            else -> advice.smooth
        }
        smoothDrops.follow(lowered = !smooth, nowMs)

        advice = LinkAdvice(cap, sendSmall, audioOnly, effectsPaused, smooth)
        return advice
    }

    /**
     * A connection that carries the voice but not the video looks good as soon as the video stops, so the video came back and
     * stopped again every half minute. Each time in a row the wait before going back up is three times longer (20 s, 1 min,
     * 3 min); [CALM_MS] without trouble starts over.
     */
    private class Patience(private val longest: Int = 9) {
        private var times = 0
        private var lowered = false
        private var raisedAt = 0L
        val factor: Int get() = when {
            times <= 1 -> 1
            times == 2 -> 3
            else -> longest
        }

        fun follow(lowered: Boolean, nowMs: Long) {
            if (lowered && !this.lowered) times++
            if (!lowered && this.lowered) raisedAt = nowMs
            if (!lowered && !this.lowered && times > 0 && nowMs - raisedAt >= CALM_MS) times = 0
            this.lowered = lowered
        }
    }

    companion object {
        /** Samples are 2 s apart (CallController.STATS_INTERVAL_MS). */
        const val DOWN_AFTER = 2
        const val UP_AFTER = 10
        const val HOLD_MS = 20_000L
        /** Pictures with a longer short side than this get the extra step at 720p. */
        const val LARGE = 720
        const val LARGE_TRIES = 2
        const val AUDIO_ONLY_AFTER = 7
        const val VIDEO_BACK_AFTER = 10
        const val CPU_AFTER = 3
        const val EFFECTS_PAUSE_MS = 60_000L
        /** 720p at 60 fps takes up to 4.2 Mbps, and the voice and the ups and downs of a network come on top. */
        const val SMOOTH_FROM_BPS = 5_000_000.0
        const val SMOOTH_UNTIL_BPS = 4_300_000.0
        const val CALM_MS = 5 * 60_000L
    }
}
