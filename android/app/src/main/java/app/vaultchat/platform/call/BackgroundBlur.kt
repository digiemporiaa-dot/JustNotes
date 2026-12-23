package app.vaultchat.platform.call

import android.graphics.Bitmap
import android.graphics.Matrix
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import livekit.org.webrtc.VideoFrame
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Background blur for the sent call video (owner 2026-12-04), on the phone only: Google ML Kit's selfie segmentation
 * (bundled model, no network) finds the person, and everything else in the frame is replaced by a blurred copy. The
 * other phone and the self-view see the result; nothing is stored.
 *
 * Kept light so it can run on every frame: the frame is shrunk 4× for the blur and the person mask, the blur is a
 * cheap box blur on that small copy, and the mask comes from the previous frame (ML Kit works in the background on
 * the newest frame while the current one is sent with the last mask), so a fast movement can show a thin halo.
 * Only the brightness and colour planes (I420) are changed.
 */
class BackgroundBlur {
    private val segmenter: Segmenter = Segmentation.getClient(
        SelfieSegmenterOptions.Builder().setDetectorMode(SelfieSegmenterOptions.STREAM_MODE).build(),
    )

    /** The latest person mask: confidence 0..1 per pixel of the upright small picture. */
    @Volatile private var mask: Mask? = null
    private val working = AtomicBoolean(false)

    private class Mask(val values: FloatArray, val width: Int, val height: Int, val rotation: Int, val frameWidth: Int, val frameHeight: Int)

    // Reused between frames (camera thread only).
    private var smallY = IntArray(0)
    private var smallU = IntArray(0)
    private var smallV = IntArray(0)
    private var scratch = IntArray(0)
    private var person = IntArray(0)
    private var row = ByteArray(0)

    @Volatile private var closed = false

    fun close() {
        closed = true
        runCatching { segmenter.close() }
    }

    /**
     * Blurs the background of [frame] in place (rotation: the frame's, to stand the picture up for ML Kit). Until it is known
     * where the person is (the first moment, or after the picture turned or changed size) all of it is blurred. Returns false
     * when nothing was blurred.
     */
    fun apply(frame: VideoFrame.I420Buffer, rotation: Int): Boolean {
        if (closed) return false
        val w = frame.width
        val h = frame.height
        if (w < 16 || h < 16 || frame.dataY.isReadOnly || frame.dataU.isReadOnly || frame.dataV.isReadOnly) return false
        val sw = w / SCALE
        val sh = h / SCALE
        val cw = sw / 2
        val ch = sh / 2
        if (smallY.size != sw * sh) {
            smallY = IntArray(sw * sh)
            person = IntArray(sw * sh)
            scratch = IntArray(sw * sh)
        }
        if (smallU.size != cw * ch) {
            smallU = IntArray(cw * ch)
            smallV = IntArray(cw * ch)
        }
        shrink(frame.dataY, frame.strideY, smallY, sw, sh, SCALE)
        shrink(frame.dataU, frame.strideU, smallU, cw, ch, SCALE)
        shrink(frame.dataV, frame.strideV, smallV, cw, ch, SCALE)

        // A new mask from this frame, unless ML Kit is still busy with an earlier one.
        if (working.compareAndSet(false, true)) segment(sw, sh, cw, rotation, w, h)

        val m = mask?.takeIf { it.frameWidth == w && it.frameHeight == h && it.rotation == rotation }
        if (m != null) personAlpha(m, sw, sh, w, h, rotation) else person.fill(0)

        boxBlur(smallY, sw, sh, BLUR_RADIUS)
        boxBlur(smallU, cw, ch, BLUR_RADIUS / 2)
        boxBlur(smallV, cw, ch, BLUR_RADIUS / 2)

        blendLuma(frame.dataY, frame.strideY, w, h, sw)
        blendChroma(frame.dataU, frame.strideU, w / 2, h / 2, sw, cw, smallU)
        blendChroma(frame.dataV, frame.strideV, w / 2, h / 2, sw, cw, smallV)
        return true
    }

    /** Every [step]-th pixel of a plane into [out] (out width × height). */
    private fun shrink(plane: ByteBuffer, stride: Int, out: IntArray, outW: Int, outH: Int, step: Int) {
        for (j in 0 until outH) {
            val base = j * step * stride
            for (i in 0 until outW) out[j * outW + i] = plane.get(base + i * step).toInt() and 0xFF
        }
    }

    /** Builds an upright small picture of the frame and asks ML Kit where the person is. */
    private fun segment(sw: Int, sh: Int, cw: Int, rotation: Int, frameW: Int, frameH: Int) {
        try {
            val argb = IntArray(sw * sh)
            for (j in 0 until sh) {
                for (i in 0 until sw) {
                    val y = smallY[j * sw + i]
                    val c = (j / 2) * cw + (i / 2).coerceAtMost(cw - 1)
                    val u = (if (c < smallU.size) smallU[c] else 128) - 128
                    val v = (if (c < smallV.size) smallV[c] else 128) - 128
                    val r = (y + 1.402f * v).toInt().coerceIn(0, 255)
                    val g = (y - 0.344f * u - 0.714f * v).toInt().coerceIn(0, 255)
                    val b = (y + 1.772f * u).toInt().coerceIn(0, 255)
                    argb[j * sw + i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            var bitmap = Bitmap.createBitmap(argb, sw, sh, Bitmap.Config.ARGB_8888)
            if (rotation != 0) {
                val upright = Bitmap.createBitmap(bitmap, 0, 0, sw, sh, Matrix().apply { postRotate(rotation.toFloat()) }, false)
                bitmap.recycle()
                bitmap = upright
            }
            val image = InputImage.fromBitmap(bitmap, 0)
            segmenter.process(image)
                .addOnSuccessListener { result ->
                    // Read in the buffer's own byte order, as Google's sample does.
                    val buffer = result.buffer
                    buffer.rewind()
                    val values = FloatArray(result.width * result.height)
                    buffer.asFloatBuffer().get(values)
                    mask = Mask(values, result.width, result.height, rotation, frameW, frameH)
                }
                .addOnCompleteListener { working.set(false) }
        } catch (_: Throwable) {
            working.set(false)
        }
    }

    /**
     * How much of each small pixel is the person, 0..256, from the upright mask mapped back onto the frame's own
     * (unrotated) layout. Soft edge between 35 % and 65 % confidence.
     */
    private fun personAlpha(m: Mask, sw: Int, sh: Int, w: Int, h: Int, rotation: Int) {
        val uprightW = if (rotation == 90 || rotation == 270) h else w
        val uprightH = if (rotation == 90 || rotation == 270) w else h
        for (j in 0 until sh) {
            val y = j * SCALE + SCALE / 2
            for (i in 0 until sw) {
                val x = i * SCALE + SCALE / 2
                val u: Int
                val v: Int
                when (rotation) {
                    90 -> { u = h - 1 - y; v = x }
                    180 -> { u = w - 1 - x; v = h - 1 - y }
                    270 -> { u = y; v = w - 1 - x }
                    else -> { u = x; v = y }
                }
                val mx = (u.toLong() * m.width / uprightW).toInt().coerceIn(0, m.width - 1)
                val my = (v.toLong() * m.height / uprightH).toInt().coerceIn(0, m.height - 1)
                val c = m.values[my * m.width + mx]
                val a = ((c - 0.35f) / 0.30f).coerceIn(0f, 1f)
                person[j * sw + i] = (a * a * (3 - 2 * a) * 256).toInt()
            }
        }
    }

    /** A box blur, rows then columns, in place. */
    private fun boxBlur(data: IntArray, w: Int, h: Int, radius: Int) {
        if (radius < 1 || w < 2 || h < 2) return
        if (scratch.size < data.size) scratch = IntArray(data.size)
        val tmp = scratch
        for (j in 0 until h) {
            var sum = 0
            val rowStart = j * w
            for (k in -radius..radius) sum += data[rowStart + k.coerceIn(0, w - 1)]
            for (i in 0 until w) {
                tmp[rowStart + i] = sum / (2 * radius + 1)
                sum += data[rowStart + (i + radius + 1).coerceAtMost(w - 1)] - data[rowStart + (i - radius).coerceAtLeast(0)]
            }
        }
        for (i in 0 until w) {
            var sum = 0
            for (k in -radius..radius) sum += tmp[k.coerceIn(0, h - 1) * w + i]
            for (j in 0 until h) {
                data[j * w + i] = sum / (2 * radius + 1)
                sum += tmp[(j + radius + 1).coerceAtMost(h - 1) * w + i] - tmp[(j - radius).coerceAtLeast(0) * w + i]
            }
        }
    }

    private fun blendLuma(plane: ByteBuffer, stride: Int, w: Int, h: Int, sw: Int) {
        if (row.size < w) row = ByteArray(w)
        val maxJ = smallY.size / sw - 1
        for (y in 0 until h) {
            val start = y * stride
            plane.position(start)
            plane.get(row, 0, w)
            val sj = (y / SCALE).coerceAtMost(maxJ) * sw
            for (x in 0 until w) {
                val si = sj + (x / SCALE).coerceAtMost(sw - 1)
                val a = person[si]
                if (a >= 256) continue
                val orig = row[x].toInt() and 0xFF
                row[x] = ((orig * a + smallY[si] * (256 - a)) shr 8).toByte()
            }
            plane.position(start)
            plane.put(row, 0, w)
        }
        plane.position(0)
    }

    /** A colour plane (half size): the person alpha is read at the matching small luma pixel. */
    private fun blendChroma(plane: ByteBuffer, stride: Int, w: Int, h: Int, sw: Int, cw: Int, blurred: IntArray) {
        if (row.size < w) row = ByteArray(w)
        val maxJ = smallY.size / sw - 1
        val maxCj = blurred.size / cw - 1
        for (y in 0 until h) {
            val start = y * stride
            plane.position(start)
            plane.get(row, 0, w)
            val pj = (2 * y / SCALE).coerceAtMost(maxJ) * sw
            val cj = (y / SCALE).coerceAtMost(maxCj) * cw
            for (x in 0 until w) {
                val a = person[pj + (2 * x / SCALE).coerceAtMost(sw - 1)]
                if (a >= 256) continue
                val orig = row[x].toInt() and 0xFF
                val b = blurred[cj + (x / SCALE).coerceAtMost(cw - 1)]
                row[x] = ((orig * a + b * (256 - a)) shr 8).toByte()
            }
            plane.position(start)
            plane.put(row, 0, w)
        }
        plane.position(0)
    }

    private companion object {
        /** The small copy is 1/4 of the frame in each direction. */
        const val SCALE = 4

        /** Box blur radius on the small copy (≈ 24 px on a 720p frame). */
        const val BLUR_RADIUS = 6
    }
}
