package app.vaultchat.ui.wellness.body3d

import app.vaultchat.ui.game.arrow3d.Mat4
import app.vaultchat.ui.game.arrow3d.Mesh
import app.vaultchat.ui.game.arrow3d.Noise
import app.vaultchat.ui.game.arrow3d.Shapes
import app.vaultchat.ui.game.arrow3d.V3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

enum class BodyMode { WATER, MEDICINE }

/** What the 3D body shows this frame; all of it plain values, so the drawing thread never reads live state. */
class BodyInput(
    val mode: BodyMode,
    /** Seconds since the view was opened. */
    val timeS: Float,
    /** How much of today is done, 0..1, before and after the last glass or dose. */
    val from: Float,
    val to: Float,
    /** Seconds since the last glass was drunk or dose taken here, or null when nothing plays. */
    val actionS: Float?,
    /** How far the figure is turned, radians. */
    val yaw: Float,
)

/** One thing to draw, in order. */
class BodyDraw(
    val mesh: Int,
    val model: FloatArray,
    val material: Int,
    val color: FloatArray,
    val alpha: Float = 1f,
    /** 0 both sides, 1 only the front, 2 only the back. */
    val sides: Int = 1,
    val depthWrite: Boolean = false,
    /** False: only its depth is kept, so what follows is drawn once per pixel. */
    val colorWrite: Boolean = true,
    /** Moved inwards along its normals, metres. */
    val inset: Float = 0f,
    val glow: Float = 0f,
)

class BodyFrame(
    val viewProj: FloatArray,
    val eye: V3,
    val draws: List<BodyDraw>,
    /** 8 floats each: x, y, z, size in metres, r, g, b, a (below 0: a bubble). */
    val points: FloatArray,
    val pointCount: Int,
    /** Pixels across a 1 m point at 1 m, for a view as high as was given. */
    val pointScale: Float,
    val top: FloatArray,
    val bottom: FloatArray,
    val accent: FloatArray,
    /** The figure's middle on the screen, 0..1 from the bottom left. */
    val centre: FloatArray,
    val ripple: Float,
    val pulse: Float,
    val level: Float,
    val slosh: Float,
    val wave: Float,
    val waveGlow: Float,
    val flow: Float,
    val spots: FloatArray,
    val spotColors: FloatArray,
)

/**
 * The 3D body of the water and medicine screens (D-37, owner 2026-12-22: "3d animation of water feeding in body and
 * medicine ka body healing ke sath"). Water: a glass tips at the lips, the water runs down into the stomach and the clear
 * figure fills up to today's share of the goal. Medicine: a capsule is swallowed, dissolves in the stomach and a wave of
 * light runs through the body; the red places turn green with today's doses. A picture for motivation, not medical fact.
 */
class BodyScene {
    val meshes: List<Mesh> = listOf(
        SurfaceNets.mesh(V3(-0.37f, -0.02f, -0.15f), V3(0.37f, 1.82f, 0.18f), 0.0105f, BodyShape::body),
        SurfaceNets.mesh(V3(-0.06f, 1.07f, -0.04f), V3(0.11f, 1.25f, 0.07f), 0.006f, BodyShape::stomach),
        SurfaceNets.mesh(V3(-0.15f, 1.17f, -0.1f), V3(0.15f, 1.46f, 0.07f), 0.0085f, BodyShape::lungs),
        SurfaceNets.mesh(V3(-0.03f, 1.27f, -0.02f), V3(0.08f, 1.42f, 0.08f), 0.0055f, BodyShape::heart),
        SurfaceNets.mesh(V3(-0.08f, 1.62f, -0.1f), V3(0.08f, 1.78f, 0.08f), 0.0055f, BodyShape::brain),
        SurfaceNets.mesh(V3(-0.14f, 1.12f, -0.06f), V3(0.07f, 1.25f, 0.08f), 0.0075f, BodyShape::liver),
        BodyParts.vessels(),
        BodyParts.foodPipe(),
        BodyParts.tumbler(),
        BodyParts.halfPill(),
        Shapes.sphere(),
        Shapes.cylinder(16),
    )

    private val swallow = BodyParts.curve(BodyShape.SWALLOW, 10)

    private var points = FloatArray(8 * 256)
    private var count = 0

    private fun point(p: V3, size: Float, c: FloatArray, a: Float) {
        if (a == 0f || size <= 0f) return
        if ((count + 1) * 8 > points.size) points = points.copyOf(points.size * 2)
        val i = count++ * 8
        points[i] = p.x; points[i + 1] = p.y; points[i + 2] = p.z; points[i + 3] = size
        points[i + 4] = c[0]; points[i + 5] = c[1]; points[i + 6] = c[2]; points[i + 7] = a
    }

    /**
     * A frame for a view of [width] by [height] pixels whose lowest [covered] part (0..1) lies under the controls and whose
     * highest [header] part lies under the title; the figure stands in what is left.
     */
    fun frame(s: BodyInput, width: Float, height: Float, covered: Float, header: Float): BodyFrame {
        count = 0
        val free = (1f - covered - header).coerceAtLeast(0.2f)
        // The free part shows the figure and a little room above and below it.
        val metres = maxOf(1.98f / free, 1.1f * height / width)
        val dist = 5.2f
        val scale = 1f / metres
        val midY = 0.905f
        val centreY = covered + free / 2f
        val eye = V3(sin(s.yaw) * dist, midY + 0.42f, cos(s.yaw) * dist)
        val view = Mat4.lookAt(eye, V3(0f, midY, 0f), V3(0f, 1f, 0f))
        val near = 1f
        val halfH = near / (2f * dist * scale)
        val halfW = halfH * width / height
        val shift = (0.5f - centreY) * 2f * halfH
        val viewProj = Mat4.mul(Mat4.frustum(-halfW, halfW, -halfH + shift, halfH + shift, near, 20f), view)
        val pointScale = near / (2f * halfH) * height

        val water = s.mode == BodyMode.WATER
        val t = s.actionS ?: 99f
        val draws = ArrayList<BodyDraw>(40)
        val beat = beat(s.timeS)
        val arrive = if (water) 1.55f else 2.05f
        // The day's share moves once what was swallowed has arrived.
        val share = s.from + (s.to - s.from) * Noise.smooth(arrive, arrive + if (water) 1.7f else 1.9f, t)
        val slosh = if (water) Noise.smooth(arrive - 0.1f, arrive + 0.35f, t) * exp(-(t - arrive).coerceAtLeast(0f) * 0.85f) else 0f
        val wave = if (water) 0f else (t - arrive) * 0.62f
        val waveGlow = if (water) 0f else Noise.smooth(arrive, arrive + 0.2f, t) * (1f - Noise.smooth(arrive + 2.0f, arrive + 3.2f, t))
        val stomachGlow = Noise.smooth(arrive - 0.35f, arrive, t) * (1f - Noise.smooth(arrive + 0.5f, arrive + 1.8f, t))

        val organAlpha = if (water) 0.34f else 0.62f
        val tint = if (water) 0.55f else 0f
        fun organ(mesh: Int, color: FloatArray, glow: Float = 0f, model: FloatArray = IDENTITY) {
            draws += BodyDraw(mesh, model, BodyShaders.ORGAN, mix(color, WATER_BLUE, tint), organAlpha, depthWrite = true, glow = glow)
        }
        draws += BodyDraw(VESSELS, IDENTITY, BodyShaders.VESSEL, if (water) floatArrayOf(0.35f, 0.72f, 1f) else floatArrayOf(1f, 0.42f, 0.45f), if (water) 0.5f else 0.85f, sides = 0)
        organ(BRAIN, floatArrayOf(0.95f, 0.66f, 0.72f))
        val b = 1f + 0.07f * beat
        val h = BodyShape.HEART
        organ(HEART, floatArrayOf(1f, 0.3f, 0.36f), 0.25f * beat, Mat4.mul(Mat4.translation(h.x, h.y, h.z), Mat4.mul(Mat4.scale(b, b, b), Mat4.translation(-h.x, -h.y, -h.z))))
        val breath = 1f + 0.018f * sin(s.timeS * 1.5f)
        organ(LUNGS, floatArrayOf(0.93f, 0.6f, 0.62f), model = Mat4.mul(Mat4.translation(0f, 1.3f, 0f), Mat4.mul(Mat4.scale(breath, breath, breath), Mat4.translation(0f, -1.3f, 0f))))
        organ(LIVER, floatArrayOf(0.8f, 0.4f, 0.36f))
        organ(FOOD_PIPE, floatArrayOf(0.95f, 0.72f, 0.68f), 0.4f * Noise.smooth(0.6f, 0.9f, t) * (1f - Noise.smooth(arrive, arrive + 0.5f, t)))
        organ(STOMACH, floatArrayOf(1f, 0.66f, 0.5f), stomachGlow * if (water) 0.5f else 0.9f)

        if (water) {
            swallowWater(draws, t)
            val level = LOW + (HIGH - LOW) * share.coerceIn(0f, 1f)
            if (share > 0.001f) {
                draws += BodyDraw(BODY, IDENTITY, BodyShaders.WATER, WATER_BLUE, sides = 0, depthWrite = true, colorWrite = false, inset = 0.0055f)
                draws += BodyDraw(BODY, IDENTITY, BodyShaders.WATER, WATER_BLUE, 0.74f, sides = 0, inset = 0.0055f)
                bubbles(s.timeS, level, slosh)
            }
        } else {
            swallowPill(draws, t, s.timeS)
            sparkles(s.timeS, t - arrive, share)
        }
        val skin = if (water) floatArrayOf(0.62f, 0.86f, 1f) else mix(floatArrayOf(0.72f, 0.86f, 0.9f), HEAL_GREEN, 0.55f * share)
        draws += BodyDraw(BODY, IDENTITY, BodyShaders.GLASS, skin, sides = 2)
        draws += BodyDraw(BODY, IDENTITY, BodyShaders.GLASS, skin)

        val spots = FloatArray(BodyShaders.SPOTS * 4)
        val colors = FloatArray(BodyShaders.SPOTS * 3)
        if (!water) hurts(s, share, t - arrive, spots, colors)
        return BodyFrame(
            viewProj, eye, draws, points, count, pointScale,
            top = if (water) floatArrayOf(0.055f, 0.19f, 0.34f) else floatArrayOf(0.05f, 0.18f, 0.165f),
            bottom = if (water) floatArrayOf(0.016f, 0.066f, 0.145f) else floatArrayOf(0.014f, 0.075f, 0.075f),
            accent = if (water) WATER_BLUE else HEAL_GREEN,
            centre = floatArrayOf(0.5f, centreY),
            ripple = if (water) 1f else 0.25f,
            pulse = if (water) slosh else waveGlow,
            level = LOW + (HIGH - LOW) * share.coerceIn(0f, 1f),
            slosh = slosh,
            wave = wave,
            waveGlow = waveGlow,
            flow = if (water) 0.6f else share * 0.8f,
            spots = spots,
            spotColors = colors,
        )
    }

    /** The heart: two quick beats, then a rest, 1.05 s apart. */
    private fun beat(timeS: Float): Float {
        val p = timeS % 1.05f
        fun hit(at: Float) = exp(-((p - at) * (p - at)) / 0.0035f)
        return hit(0.12f) + 0.6f * hit(0.34f)
    }

    private fun along(f: Float): V3 {
        val x = f.coerceIn(0f, 1f) * (swallow.size - 1)
        val i = min(x.toInt(), swallow.size - 2)
        return swallow[i] + (swallow[i + 1] - swallow[i]) * (x - i)
    }

    // ---- Water -----------------------------------------------------------------------------------------------------

    private fun swallowWater(draws: MutableList<BodyDraw>, t: Float) {
        if (t > 2.6f) return
        val lips = BodyShape.SWALLOW[0]
        val show = Noise.smooth(0f, 0.3f, t) * (1f - Noise.smooth(1.75f, 2.2f, t))
        val tip = Noise.smooth(0.25f, 1.25f, t) * (1f - Noise.smooth(1.65f, 2.1f, t))
        // The rim rests at the lips; the glass turns about it.
        val angle = -(0.5f + 1.02f * tip)
        val away = (1f - show) * 0.12f
        val size = 0.21f
        val rim = V3(0f, lips.y + 0.004f - away * 0.4f, lips.z + 0.006f + away)
        val glass = Mat4.mul(Mat4.translation(rim.x, rim.y, rim.z), Mat4.mul(Mat4.rotationX(angle), Mat4.mul(Mat4.scale(size, size, size), Mat4.translation(0f, -1f, 0.36f))))
        val left = (1f - Noise.smooth(0.55f, 1.6f, t)) * 0.82f
        if (left > 0.02f && show > 0.02f) {
            val c = Mat4.mul(glass, Mat4.mul(Mat4.translation(0f, 0.1f, 0f), Mat4.mul(Mat4.rotationX(-PI.toFloat() / 2f), Mat4.scale(0.262f, 0.262f, left))))
            draws += BodyDraw(CYLINDER, c, BodyShaders.POUR, WATER_BLUE, 0.85f * show, depthWrite = true)
        }
        if (show > 0.02f) {
            draws += BodyDraw(TUMBLER, glass, BodyShaders.TUMBLER, WHITE, show, sides = 2)
            draws += BodyDraw(TUMBLER, glass, BodyShaders.TUMBLER, WHITE, show)
        }
        // The stream: beads close together from the lips to the stomach, a front and an end travelling down.
        val head = Noise.smooth(0.6f, 1.55f, t)
        val tail = Noise.smooth(1.4f, 2.35f, t)
        val beads = 64
        for (i in 0 until beads) {
            val f = i / (beads - 1f)
            if (f > head || f < tail) continue
            val r = 0.0118f + 0.003f * sin(f * 38f - t * 26f)
            val p = along(f)
            draws += BodyDraw(BALL, Mat4.mul(Mat4.translation(p.x, p.y, p.z), Mat4.scale(r, r * 1.25f, r)), BodyShaders.POUR, WATER_BLUE, 0.9f, depthWrite = true)
        }
        if (head in 0.02f..0.999f) point(along(head), 0.09f, WATER_BLUE, 0.9f)
        // Splashing into the stomach.
        val splash = t - 1.5f
        if (splash in 0f..0.9f) for (k in 0 until 14) {
            val a = 6.283f * Noise.hash(k, 1, 7)
            val out = 0.05f * splash * (0.6f + Noise.hash(k, 2, 7))
            val p = BodyShape.STOMACH + V3(cos(a) * out, 0.05f * splash - 0.1f * splash * splash, sin(a) * out * 0.6f)
            point(p, 0.02f, floatArrayOf(0.8f, 0.95f, 1f), (1f - splash / 0.9f) * 0.9f)
        }
    }

    private fun bubbles(timeS: Float, level: Float, slosh: Float) {
        for (k in 0 until 46) {
            val limb = k % 5
            val h0 = Noise.hash(k, 1, 31); val h1 = Noise.hash(k, 2, 31); val h2 = Noise.hash(k, 3, 31)
            val (x, z, low, high) = when (limb) {
                0 -> Lane(-0.1f + 0.03f * (h1 - 0.5f), 0.02f * (h2 - 0.5f), 0.08f, 0.95f)
                1 -> Lane(0.1f + 0.03f * (h1 - 0.5f), 0.02f * (h2 - 0.5f), 0.08f, 0.95f)
                else -> Lane(0.17f * (h1 - 0.5f), 0.07f * (h2 - 0.5f), 0.92f, 1.45f)
            }
            val top = min(high, level - 0.02f)
            if (top <= low) continue
            val speed = (0.05f + 0.07f * h0) * (1f + 1.6f * slosh)
            val y = low + ((timeS * speed + h0 * 7.3f) % 1f) * (top - low)
            val wobble = 0.006f * sin(timeS * (2f + h1 * 3f) + k)
            val fade = Noise.smooth(low, low + 0.06f, y) * (1f - Noise.smooth(top - 0.05f, top, y))
            point(V3(x + wobble, y, z + 0.03f), 0.007f + 0.011f * h2, floatArrayOf(0.85f, 0.97f, 1f), -0.85f * fade)
        }
    }

    private data class Lane(val x: Float, val z: Float, val low: Float, val high: Float)

    // ---- Medicine --------------------------------------------------------------------------------------------------

    private fun swallowPill(draws: MutableList<BodyDraw>, t: Float, timeS: Float) {
        if (t > 2.3f) return
        val lips = BodyShape.SWALLOW[0]
        val come = Noise.smooth(0f, 0.75f, t)
        val down = Noise.smooth(0.8f, 1.85f, t)
        val from = V3(0.16f, lips.y + 0.16f, lips.z + 0.24f)
        val p = if (t < 0.8f) from + (lips - from) * come + V3(0f, 0.05f * sin(come * PI.toFloat()), 0f) else along(down)
        val dissolve = Noise.smooth(1.85f, 2.2f, t)
        // Large while it can be seen outside; it narrows to go down.
        val size = (0.074f - 0.046f * Noise.smooth(0.55f, 0.95f, t)) * (1f - dissolve)
        if (size <= 0.0005f) return
        val spin = Mat4.mul(Mat4.rotationY(t * 5f), Mat4.rotationZ(if (t < 0.8f) 0.9f * (1f - come) + t * 2f * (1f - come) else 0.12f * sin(timeS * 9f)))
        for (half in 0..1) {
            val flip = if (half == 0) Mat4.identity() else Mat4.rotationX(PI.toFloat())
            val wide = if (half == 0) 1f else 0.965f
            val m = Mat4.mul(Mat4.translation(p.x, p.y, p.z), Mat4.mul(spin, Mat4.mul(flip, Mat4.scale(size * 0.72f * wide, size, size * 0.72f * wide))))
            draws += BodyDraw(PILL, m, BodyShaders.SOLID, if (half == 0) floatArrayOf(0.2f, 0.86f, 0.6f) else floatArrayOf(0.96f, 0.98f, 0.97f), depthWrite = true, sides = 0, glow = 0.15f + 0.5f * dissolve)
        }
        point(p, size * 4.5f, HEAL_GREEN, 0.45f)
        if (t > 0.8f) for (k in 1..7) point(along(down - k * 0.022f), 0.03f * (1f - k / 8f), HEAL_GREEN, 0.5f * (1f - k / 8f))
    }

    /** Light rising through the healed body, and a burst following the healing wave. */
    private fun sparkles(timeS: Float, since: Float, share: Float) {
        val quiet = (10 + 40 * share).toInt()
        for (k in 0 until quiet) {
            val h0 = Noise.hash(k, 1, 57); val h1 = Noise.hash(k, 2, 57); val h2 = Noise.hash(k, 3, 57)
            val p = (timeS * (0.05f + 0.06f * h0) + h1) % 1f
            val a = 6.283f * h2 + timeS * 0.25f
            val r = 0.2f + 0.16f * h1
            point(V3(cos(a) * r, 0.05f + p * 1.75f, sin(a) * r), 0.018f + 0.026f * h0, HEAL_GREEN, 0.75f * sin(p * PI.toFloat()) * (0.4f + 0.6f * share))
        }
        if (since !in 0f..2.8f) return
        for (k in 0 until 90) {
            val h0 = Noise.hash(k, 4, 57); val h1 = Noise.hash(k, 5, 57); val h2 = Noise.hash(k, 6, 57)
            // Each runs along the trunk, an arm or a leg at the wave's speed.
            val go = (since * 0.62f - 0.1f * h0).coerceAtLeast(0f)
            val s = BodyShape.STOMACH
            val end = when (k % 6) {
                0 -> V3(0f, 1.72f, 0f)
                1 -> V3(-0.31f, 0.8f, 0.03f)
                2 -> V3(0.31f, 0.8f, 0.03f)
                3 -> V3(-0.11f, 0.05f, 0f)
                4 -> V3(0.11f, 0.05f, 0f)
                else -> V3(0f, 1.42f, 0f)
            }
            val via = when (k % 6) { 1 -> V3(-0.2f, 1.4f, 0f); 2 -> V3(0.2f, 1.4f, 0f); 3 -> V3(-0.09f, 0.88f, 0f); 4 -> V3(0.09f, 0.88f, 0f); else -> (s + end) / 2f }
            val l1 = (via - s).length(); val l2 = (end - via).length()
            if (go > l1 + l2) continue
            val p = if (go < l1) s + (via - s) * (go / l1) else via + (end - via) * ((go - l1) / l2)
            val j = V3(h1 - 0.5f, h2 - 0.5f, h0 - 0.5f) * 0.05f
            point(p + j, 0.012f + 0.02f * h2, if (k % 3 == 0) WARM else HEAL_GREEN, (1f - since / 2.8f) * (0.5f + 0.5f * sin(timeS * 11f + k)))
        }
    }

    /** Six places that hurt; today's doses turn them green one after the other, the last with the last dose. */
    private fun hurts(s: BodyInput, share: Float, since: Float, spots: FloatArray, colors: FloatArray) {
        HURTS.forEachIndexed { i, p ->
            val healed = Noise.smooth(i / 6f, (i + 1) / 6f, share + 0.0001f)
            val throb = 0.62f + 0.38f * sin(s.timeS * 2.6f + i * 1.3f)
            spots[i * 4] = p.x; spots[i * 4 + 1] = p.y; spots[i * 4 + 2] = p.z
            val flash = if (since in 0f..3.5f) exp(-((since * 0.62f - (p - BodyShape.STOMACH).length()) * 6f).let { it * it }) else 0f
            spots[i * 4 + 3] = (1f - healed) * throb * 1.15f + healed * 0.6f + flash * 0.7f
            val c = mix(HURT_RED, HEAL_GREEN, healed)
            colors[i * 3] = c[0]; colors[i * 3 + 1] = c[1]; colors[i * 3 + 2] = c[2]
        }
    }

    companion object {
        const val BODY = 0
        const val STOMACH = 1
        const val LUNGS = 2
        const val HEART = 3
        const val BRAIN = 4
        const val LIVER = 5
        const val VESSELS = 6
        const val FOOD_PIPE = 7
        const val TUMBLER = 8
        const val PILL = 9
        const val BALL = 10
        const val CYLINDER = 11

        /** How long a glass or a dose plays, seconds. */
        const val ACTION_S = 6f

        /** The water's height with nothing drunk and with the goal reached. */
        private const val LOW = 0.0f
        private const val HIGH = 1.8f

        private val IDENTITY = Mat4.identity()
        private val WHITE = floatArrayOf(1f, 1f, 1f)
        val WATER_BLUE = floatArrayOf(0.2f, 0.68f, 1f)
        val HEAL_GREEN = floatArrayOf(0.36f, 1f, 0.66f)
        private val HURT_RED = floatArrayOf(1f, 0.2f, 0.22f)
        private val WARM = floatArrayOf(1f, 0.93f, 0.6f)

        /** In the order they heal: nearest the stomach first. */
        private val HURTS = listOf(
            V3(0.03f, 1.12f, 0.06f), V3(-0.05f, 1.33f, 0.06f), V3(0.2f, 1.41f, 0.01f),
            V3(0f, 1.7f, 0.05f), V3(-0.27f, 1.06f, 0f), V3(-0.1f, 0.5f, 0.03f),
        )

        private fun mix(a: FloatArray, b: FloatArray, t: Float) = FloatArray(3) { a[it] + (b[it] - a[it]) * t }
    }
}
