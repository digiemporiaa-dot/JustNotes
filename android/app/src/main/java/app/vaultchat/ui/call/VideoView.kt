package app.vaultchat.ui.call

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import io.livekit.android.renderer.TextureViewRenderer
import app.vaultchat.platform.call.LiveKitMediaSession
import io.livekit.android.room.track.RemoteVideoTrack
import io.livekit.android.room.track.Track
import io.livekit.android.room.track.VideoTrack
import io.livekit.android.room.track.video.VideoSinkVisibility
import io.livekit.android.room.track.video.ViewVisibility

/**
 * Renders a LiveKit video track. The renderer is released when it leaves the composition.
 *
 * [maxHeight] (received video only): the view reports at most this height to the server, which then sends the other
 * person's smaller simulcast layer (owner 2026-12-04: hold one layer on a weak network instead of jumping between
 * sizes). Null: the real size of the view, as before.
 */
@Composable
fun VideoView(media: LiveKitMediaSession, track: VideoTrack?, mirror: Boolean, modifier: Modifier = Modifier, maxHeight: Int? = null) {
    // Behind the small call window nothing is drawn, and the video is decoded for that window only.
    if (LocalCallWindow.current) return
    var renderer by remember { mutableStateOf<TextureViewRenderer?>(null) }
    val cap = remember { CapHolder() }
    AndroidView(
        factory = { ctx ->
            TextureViewRenderer(ctx).also {
                media.showOn(it)
                it.setMirror(mirror)
                renderer = it
            }
        },
        // Mirroring follows the camera (front ↔ back) and the swap between the big and small views.
        update = { it.setMirror(mirror) },
        onRelease = { it.release() },
        modifier = modifier,
    )
    LaunchedEffect(maxHeight) {
        cap.height = maxHeight
        cap.visibility?.notifyChanged()
    }
    DisposableEffect(track, renderer) {
        val r = renderer
        if (track != null && r != null) {
            if (track is RemoteVideoTrack && track.autoManageVideo) {
                val visibility = CappedVisibility(ViewVisibility(r), cap)
                cap.visibility = visibility
                track.addRenderer(r, visibility)
            } else {
                track.addRenderer(r)
            }
        }
        onDispose {
            if (track != null && r != null) track.removeRenderer(r)
            cap.visibility = null
        }
    }
}

private class CapHolder {
    @Volatile var height: Int? = null
    @Volatile var visibility: VideoSinkVisibility? = null
}

/** The view's own visibility and size, with the height held at or below [cap]'s. */
private class CappedVisibility(private val inner: ViewVisibility, private val cap: CapHolder) : VideoSinkVisibility() {
    init {
        inner.addObserver { _, _ -> notifyChanged() }
    }

    override fun isVisible(): Boolean = inner.isVisible()

    override fun size(): Track.Dimensions {
        val size = inner.size()
        val max = cap.height ?: return size
        // The server compares heights; the width is held too, for when it has no layer sizes and reads the width.
        return Track.Dimensions(minOf(size.width, max), minOf(size.height, max))
    }

    override fun close() {
        inner.close()
        super.close()
    }
}
