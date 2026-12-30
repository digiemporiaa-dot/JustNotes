package app.vaultchat.platform.call

import io.livekit.android.room.track.LocalVideoTrack
import io.livekit.android.room.track.video.CameraCapturerWithSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import livekit.org.webrtc.CameraVideoCapturer

/**
 * What the camera of one track reports: that it is closed, and that it really delivers pictures. Made before the track's
 * capture is started or stopped, so that nothing is missed.
 */
internal class CameraWatch(track: LocalVideoTrack) : CameraVideoCapturer.CameraEventsHandler {
    private val closed = CompletableDeferred<Unit>()
    private val works = CompletableDeferred<Boolean>()

    /** False for a camera that reports nothing (not one of LiveKit's own). */
    private val watched = (track.capturer as? CameraCapturerWithSize)?.cameraEventsDispatchHandler?.also { it.registerHandler(this) } != null

    /**
     * Waits until the camera is really closed. LiveKit's CameraX camera closes a moment after it was told to, and then closes
     * every open camera of the app: a new one opened in the meantime went off at once (owner 2026-12-30: "camera switch krne pr
     * camera band ho rha"). At most [CLOSE_MS], for a camera that was not open.
     */
    suspend fun awaitClosed() {
        if (watched) withTimeoutOrNull(CLOSE_MS) { closed.await() }
    }

    /** Whether a first picture came within [FIRST_PICTURE_MS]. */
    suspend fun delivers(): Boolean = !watched || withTimeoutOrNull(FIRST_PICTURE_MS) { works.await() } ?: false

    override fun onFirstFrameAvailable() {
        works.complete(true)
    }

    override fun onCameraError(error: String?) {
        works.complete(false)
    }

    override fun onCameraDisconnected() {
        works.complete(false)
    }

    override fun onCameraClosed() {
        closed.complete(Unit)
    }

    override fun onCameraFreezed(error: String?) = Unit

    override fun onCameraOpening(name: String?) = Unit

    private companion object {
        const val CLOSE_MS = 1_500L
        const val FIRST_PICTURE_MS = 5_000L
    }
}
