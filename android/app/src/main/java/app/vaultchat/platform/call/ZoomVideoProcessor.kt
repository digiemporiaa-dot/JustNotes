package app.vaultchat.platform.call

import io.livekit.android.room.track.video.ChainVideoProcessor
import livekit.org.webrtc.VideoFrame
import app.vaultchat.domain.call.AutoLight
import java.nio.ByteBuffer

/**
 * The sent camera video's own adjustments, applied to every frame before it is encoded, so the other person
 * (and the self-view) see the result. It works on every phone because it does not need the camera's own
 * controls, which LiveKit does not expose.
 *
 * - Digital zoom (owner request 2026-11-03): each frame's middle part is cut out and enlarged back to the
 *   full size; above 1x the picture is softer, as with any digital zoom.
 * - Night mode (owner request 2026-11-21): the brightness of each pixel is lifted with a gamma curve, which
 *   makes dark parts much brighter and leaves bright parts almost as they were, and colours are strengthened with it;
 *   the picture gets some noise in very dark rooms, as on any phone's night view.
 *
 * - Background blur (owner 2026-12-04): see [BackgroundBlur].
 *
 * - Light (owner 2026-12-28): a dark picture is brightened by itself, see [AutoLight]; with night mode on it gets the most.
 *
 * [level], [night], [autoLight] and [blur] are read for every frame on the camera thread; 1 = no zoom.
 */
class ZoomVideoProcessor(
    private val level: () -> Float,
    private val night: () -> Boolean = { false },
    /** Whether a dark picture may be brightened by itself. */
    private val autoLight: () -> Boolean = { false },
    /** The person has the background blurred. */
    private val blurOn: () -> Boolean = { false },
    /** Background blur (owner 2026-12-04), or null while there is none. */
    private val blur: () -> BackgroundBlur? = { null },
) : ChainVideoProcessor() {
    private var row = ByteArray(0)
    private val light = AutoLight()
    private var measuredAtNs = 0L
    private var tableFor = -1f
    private var brightness = ByteArray(0)
    private var colour = ByteArray(0)

    override fun onFrameCaptured(frame: VideoFrame) {
        val zoom = level()
        val lift = if (night()) 1f else if (autoLight()) autoLift(frame) else 0f
        val dark = lift > 0f
        val hidden = blurOn()
        if (zoom <= 1.01f && !dark && !hidden) {
            continueChain(frame)
            return
        }
        var buffer = frame.buffer
        // Set when [buffer] is a new buffer this processor must release.
        var owned = false
        if (zoom > 1.01f) {
            val width = buffer.width
            val height = buffer.height
            // Even sizes and offsets: the encoder's chroma planes are half size.
            val cropWidth = even((width / zoom).toInt()).coerceIn(2, width)
            val cropHeight = even((height / zoom).toInt()).coerceIn(2, height)
            val x = even((width - cropWidth) / 2)
            val y = even((height - cropHeight) / 2)
            buffer = buffer.cropAndScale(x, y, cropWidth, cropHeight, width, height)
            owned = true
        }
        if (dark || hidden) {
            val i420 = buffer.toI420()
            if (owned) buffer.release()
            if (i420 == null) {
                if (!hidden) continueChain(frame)
                return
            }
            if (dark) brighten(i420, lift)
            // A frame that could not be blurred is left out: the room behind the person must never show by accident.
            if (hidden && runCatching { blur()?.apply(i420, frame.rotation) }.getOrNull() != true) {
                i420.release()
                return
            }
            buffer = i420
            owned = true
        }
        val out = VideoFrame(buffer, frame.rotation, frame.timestampNs)
        continueChain(out)
        if (owned) out.release()
    }

    /** How much this frame is brightened; the camera's picture is measured about twice a second. */
    private fun autoLift(frame: VideoFrame): Float {
        if (measuredAtNs == 0L || frame.timestampNs - measuredAtNs >= MEASURE_NS || frame.timestampNs < measuredAtNs) {
            measuredAtNs = frame.timestampNs
            // Only the middle of the picture, made tiny first: this costs next to nothing.
            val buffer = frame.buffer
            val small = buffer.cropAndScale(even(buffer.width / 4), even(buffer.height / 4), even(buffer.width / 2), even(buffer.height / 2), SAMPLE, SAMPLE)
            val i420 = small.toI420()
            small.release()
            if (i420 != null) {
                var sum = 0L
                for (y in 0 until i420.height) for (x in 0 until i420.width) sum += i420.dataY.get(y * i420.strideY + x).toInt() and 0xFF
                light.measured(sum.toFloat() / (i420.height * i420.width))
                i420.release()
            }
        }
        return light.strength
    }

    /** Lifts the dark parts and strengthens the colours, a row at a time. */
    private fun brighten(i420: VideoFrame.I420Buffer, lift: Float) {
        // A frame that cannot be changed is sent as it is.
        if (i420.dataY.isReadOnly || i420.dataU.isReadOnly || i420.dataV.isReadOnly) return
        if (lift != tableFor) {
            tableFor = lift
            brightness = AutoLight.brightness(lift)
            colour = AutoLight.colour(lift)
        }
        apply(brightness, i420.dataY, i420.strideY, i420.width, i420.height)
        apply(colour, i420.dataU, i420.strideU, (i420.width + 1) / 2, (i420.height + 1) / 2)
        apply(colour, i420.dataV, i420.strideV, (i420.width + 1) / 2, (i420.height + 1) / 2)
    }

    private fun apply(table: ByteArray, plane: ByteBuffer, stride: Int, width: Int, height: Int) {
        if (row.size < width) row = ByteArray(width)
        for (r in 0 until height) {
            val start = r * stride
            plane.position(start)
            plane.get(row, 0, width)
            for (c in 0 until width) row[c] = table[row[c].toInt() and 0xFF]
            plane.position(start)
            plane.put(row, 0, width)
        }
        plane.position(0)
    }

    private fun even(value: Int): Int = value and 1.inv()

    private companion object {
        const val MEASURE_NS = 500_000_000L
        const val SAMPLE = 32
    }
}
