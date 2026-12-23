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

    /**
     * How much smaller than the camera's picture ([height] px) each of the [copies] sent at once is, smallest copy first: the
     * smallest at 180p, the middle one at 360p (or three quarters, when the camera itself is that small), the last in full.
     */
    fun layerScales(height: Int, copies: Int): List<Double> {
        val low = maxOf(1.0, height / 180.0)
        return when {
            copies <= 1 -> listOf(1.0)
            copies == 2 -> listOf(low, 1.0)
            else -> listOf(low, if (height > 360) height / 360.0 else minOf(low, 4.0 / 3.0)) + List(copies - 2) { 1.0 }
        }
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
