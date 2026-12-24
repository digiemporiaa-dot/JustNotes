package app.vaultchat.domain.call

enum class CaptureQuality { P1080, P720, P540, P360 }

/** The sent video size the user picked during a call. AUTO keeps the size the phone chose. */
enum class VideoQualityChoice(val capture: CaptureQuality?) {
    AUTO(null),
    P1080(CaptureQuality.P1080),
    P720(CaptureQuality.P720),
    P540(CaptureQuality.P540),
    P360(CaptureQuality.P360),
}

/**
 * Chooses the camera capture size (docs/08-calling.md §8, §12) from what the phone can do, capped by the
 * admin's setting ([cap]). LiveKit's
 * congestion control still lowers the sent resolution on weak networks; the user can also pick a
 * size during the call (QualityAdvisor recommends one).
 */
object VideoQualityPolicy {
    /** Android PowerManager thermal status values (THERMAL_STATUS_*). */
    const val THERMAL_NONE = 0
    const val THERMAL_LIGHT = 1
    const val THERMAL_MODERATE = 2
    const val THERMAL_SEVERE = 3

    /**
     * [lowEndPhone] (little memory; owner 2026-12-04): 540p at most, so the phone encodes every frame in time instead
     * of sending a larger picture that stutters.
     */
    fun choose(cameraSupports1080p30: Boolean, thermalStatus: Int, powerSaveMode: Boolean, lowEndPhone: Boolean = false): CaptureQuality = when {
        thermalStatus >= THERMAL_SEVERE || lowEndPhone -> CaptureQuality.P540
        thermalStatus >= THERMAL_MODERATE || powerSaveMode || !cameraSupports1080p30 -> CaptureQuality.P720
        else -> CaptureQuality.P1080
    }

    /**
     * What Auto sends: what the phone can do, but never above the admin's "highest video size" setting
     * (Admin Console → Settings, `call.max_video_quality`; 720p by default since 2026-11-03).
     */
    fun cap(capable: CaptureQuality, max: CaptureQuality): CaptureQuality =
        // Lower ordinal = larger size.
        if (capable.ordinal < max.ordinal) max else capable

    /** What is sent of the camera's picture: how many times smaller, how much data at most, and how many frames a second. */
    data class Sent(val scaleDownBy: Double, val maxBitrate: Int, val fps: Int)

    /**
     * What to send of a picture of [height] px at [fps], when nobody needs more than [cap] px (null: no limit). A smaller
     * picture is sent at 30 fps at most: on the weak network it is meant for, sharpness is worth more.
     */
    fun sent(height: Int, fps: Int, cap: Int?): Sent {
        val sentHeight = if (cap != null) minOf(height, cap) else height
        val sentFps = if (cap != null && cap < height) minOf(fps, 30) else fps
        return Sent(height.toDouble() / sentHeight, maxBitrate(sentHeight, sentFps), sentFps)
    }

    /**
     * The most data a picture may take, bits per second. Only one copy is sent since 2026-12-24 (owner: sharper video), so 720p
     * may use what its two small copies took before. 60 fps needs about 1.4 times as much for the same sharpness, as there is
     * less movement between two frames.
     */
    fun maxBitrate(height: Int, fps: Int): Int {
        val at30 = when {
            height >= 1080 -> 4_500_000
            height >= 720 -> 3_000_000
            height >= 540 -> 1_600_000
            height >= 360 -> 800_000
            else -> 250_000
        }
        return if (fps > 30) at30 * 14 / 10 else at30
    }

    /** "1080p" / "720p" / "540p" / "360p" from the server; null for anything else. */
    fun parse(value: String?): CaptureQuality? = when (value) {
        "1080p" -> CaptureQuality.P1080
        "720p" -> CaptureQuality.P720
        "540p" -> CaptureQuality.P540
        "360p" -> CaptureQuality.P360
        else -> null
    }
}
