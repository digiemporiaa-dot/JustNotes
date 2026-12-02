package app.vaultchat.domain.call

/**
 * A camera that stopped delivering frames during a video call (owner 2026-11-30: on a Samsung Galaxy Fold the
 * sent video froze when the phone was folded or unfolded, and sometimes on its own).
 *
 * Both counters must stand still over [SAMPLES] samples in a row (about 4 s): the camera's own frame count
 * ([StatsSample.sourceFrames], before encoding) and the frames encoded for sending
 * ([StatsSample.framesEncoded]). Either alone can stand still while the camera works — encoding pauses when
 * nobody watches, and a phone may report a source count that does not move (owner 2026-12-01: the own video
 * went black on both phones after v1003, which restarted on the source count alone) — so a restart needs both.
 */
object CameraStall {
    const val SAMPLES = 3

    fun stalled(recent: List<StatsSample>): Boolean {
        if (recent.size < SAMPLES) return false
        val last = recent.takeLast(SAMPLES)
        val source = last.map { it.sourceFrames ?: return false }
        val encoded = last.map { it.framesEncoded ?: return false }
        // A camera that never delivered a frame is not "stopped": it is still starting, or cannot be measured.
        return source.first() > 0 && source.all { it == source.first() } && encoded.all { it == encoded.first() }
    }
}
