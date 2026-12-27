package app.vaultchat.ui.game.arrow3d

import kotlin.math.sqrt

/**
 * Keeps a 3D game at 60 frames a second (owner 2026-12-25, "60 frame krna hai smooth"): when the GPU cannot keep up for two
 * seconds, the picture is drawn with fewer pixels and scaled up. It only ever gets lighter during a game, so it does not
 * go back and forth. [level] 0 is the sharpest.
 */
class Quality(start: Int = 0) {
    var level = start.coerceIn(0, PIXELS.size - 1)
        private set

    /** Of the last full second. */
    var fps = 0
        private set
    private var since = 0L
    private var last = 0L
    private var frames = 0
    private var late = 0
    private var slow = 0

    /**
     * Counts a frame begun at [nowNs]; [gpuLate]: the GPU was still busy with the one before. True at the end of each second,
     * when [fps] and maybe [level] are new.
     */
    fun frame(nowNs: Long, gpuLate: Boolean): Boolean {
        // The first frame, or the game was away: start counting afresh.
        if (last == 0L || nowNs - last > PAUSE_NS) {
            since = nowNs
            last = nowNs
            frames = 0
            late = 0
            slow = 0
            return false
        }
        last = nowNs
        frames++
        if (gpuLate) late++
        val span = nowNs - since
        if (span < SECOND_NS) return false
        fps = (frames * SECOND_NS.toDouble() / span + 0.5).toInt()
        // Slow for another reason than the GPU (power saving, a busy phone): fewer pixels would not help.
        slow = if (fps < GOOD_FPS && late * 2 > frames) slow + 1 else 0
        if (slow >= 2 && level < PIXELS.size - 1) {
            level++
            slow = 0
        }
        since = nowNs
        frames = 0
        late = 0
        return true
    }

    companion object {
        /** About how many pixels are drawn at each level. */
        private val PIXELS = floatArrayOf(1_400_000f, 1_000_000f, 720_000f, 500_000f)
        private const val GOOD_FPS = 55
        private const val SECOND_NS = 1_000_000_000L
        private const val PAUSE_NS = 400_000_000L

        /** How much smaller than a view of [width] × [height] pixels the picture is drawn at [level]. */
        fun scale(level: Int, width: Int, height: Int): Float =
            minOf(1f, sqrt(PIXELS[level.coerceIn(0, PIXELS.size - 1)] / (width.toFloat() * height)))
    }
}
