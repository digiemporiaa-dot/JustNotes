package app.vaultchat.domain.call

/**
 * A camera that stopped delivering frames during a video call (owner 2026-11-30: on a Samsung Galaxy Fold the
 * sent video froze when the phone was folded or unfolded, and sometimes on its own). The camera's frame count
 * ([StatsSample.sourceFrames]) is read before encoding, so it also counts while the other person is not watching;
 * when it stands still over [SAMPLES] samples in a row (about 4 s), the camera has stopped.
 */
object CameraStall {
    const val SAMPLES = 3

    fun stalled(recent: List<StatsSample>): Boolean {
        if (recent.size < SAMPLES) return false
        val last = recent.takeLast(SAMPLES).map { it.sourceFrames ?: return false }
        // A camera that never delivered a frame is not "stopped": it is still starting, or cannot be measured.
        return last.first() > 0 && last.all { it == last.first() }
    }
}
