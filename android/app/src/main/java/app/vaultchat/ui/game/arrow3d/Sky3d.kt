package app.vaultchat.ui.game.arrow3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * The high dynamic range sky of a world (owner 2026-12-27: "HDRI sky"), worked out from its [Look3d] when a game is opened (no
 * photo): a picture of the clouds, the whole sky round the world as a cube of real light values, which
 * metal and water mirror (each smaller copy is blurrier, for rougher metal), and the light it throws on a surface facing
 * any way ([light]).
 */
class Sky3d(private val look: Look3d) {
    /** The cube's sides, [level] by level; each [FACES] × size × size × 4 floats (red, green, blue, 1). */
    val cube: List<FloatArray>

    /** The sky's light on a surface facing n: nine colours for 1, y, z, x, xy, yz, 3z²−1, xz, x²−y². */
    val light: FloatArray

    init {
        val first = FloatArray(FACES * CUBE * CUBE * 4)
        for (f in 0 until FACES) for (j in 0 until CUBE) for (i in 0 until CUBE) {
            val d = direction(f, (i + 0.5f) / CUBE * 2f - 1f, (j + 0.5f) / CUBE * 2f - 1f)
            val c = radiance(d)
            val o = ((f * CUBE + j) * CUBE + i) * 4
            for (k in 0 until 3) first[o + k] = c[k]
            first[o + 3] = 1f
        }
        val levels = arrayListOf(first)
        var n = CUBE
        while (n > 1) {
            levels += halved(levels.last(), n)
            n /= 2
        }
        cube = levels
        light = irradiance(levels[2], CUBE / 4)
    }

    /** The sky's colour towards [d], as the shader's skyColor. */
    fun sky(d: V3): FloatArray {
        val h = d.y.coerceIn(-0.2f, 1f)
        val glow = max(d.dot(look.glowDir), 0.0001f).pow(look.glowPower)
        val a = Noise.smooth(0f, 0.18f, h)
        val b = Noise.smooth(0.18f, 0.85f, h)
        val under = Noise.smooth(0f, 0.2f, -h)
        return FloatArray(3) { k ->
            var c = look.horizon[k] + (look.mid[k] - look.horizon[k]) * a
            c += (look.zenith[k] - c) * b
            c += look.glow[k] * glow
            c + (look.below[k] - c) * under
        }
    }

    /** All the light that comes from [d]: the sky with its clouds above, the ground below. */
    private fun radiance(d: V3): FloatArray {
        val c = sky(d)
        if (d.y > 0f) {
            val u = atan2(d.x, -d.z) / (2f * PI.toFloat()) * Clouds.TURNS
            val v = asin(d.y.coerceAtMost(1f)) / Clouds.TOP
            val at = Clouds.at(u, v)
            val k = at[1] * Noise.smooth(0f, 0.05f, d.y)
            for (i in 0 until 3) c[i] += (look.cloudShade[i] + (look.cloud[i] - look.cloudShade[i]) * at[0] - c[i]) * k
        } else {
            val k = Noise.smooth(0f, 0.12f, -d.y)
            for (i in 0 until 3) c[i] += (look.groundLight[i] * 1.5f - c[i]) * k
        }
        return c
    }

    private fun halved(from: FloatArray, n: Int): FloatArray {
        val m = n / 2
        val out = FloatArray(FACES * m * m * 4)
        for (f in 0 until FACES) for (j in 0 until m) for (i in 0 until m) for (k in 0 until 4) {
            fun p(x: Int, y: Int) = from[((f * n + y) * n + x) * 4 + k]
            out[((f * m + j) * m + i) * 4 + k] = (p(i * 2, j * 2) + p(i * 2 + 1, j * 2) + p(i * 2, j * 2 + 1) + p(i * 2 + 1, j * 2 + 1)) / 4f
        }
        return out
    }

    /**
     * The nine colours of [light] from one level of the cube: half the true light of the sky, as bright from above as the
     * world's own [Look3d.skyLight], half that and [Look3d.groundLight] as before, so the colours stay the world's.
     */
    private fun irradiance(level: FloatArray, n: Int): FloatArray {
        val above = FloatArray(27)
        val below = FloatArray(27)
        var total = 0f
        // The light on level ground: what comes from above, less the flatter it comes.
        var level0 = 0f
        for (f in 0 until FACES) for (j in 0 until n) for (i in 0 until n) {
            val a = (i + 0.5f) / n * 2f - 1f
            val b = (j + 0.5f) / n * 2f - 1f
            val d = direction(f, a, b)
            // How much of the ball round the world this pixel covers.
            val w = 1f / (1f + a * a + b * b).pow(1.5f)
            total += w
            val y = basis(d)
            val o = ((f * n + j) * n + i) * 4
            val to = if (d.y > 0f) above else below
            for (k in 0 until 3) {
                val c = if (d.y > 0f) level[o + k] else look.groundLight[k]
                for (q in 0 until 9) to[q * 3 + k] += c * y[q] * w
                if (d.y > 0f) level0 += c * d.y * w
            }
        }
        val mean = max(level0 * 4f / total / 3f, 1e-3f)
        val scale = (look.skyLight[0] + look.skyLight[1] + look.skyLight[2]) / 3f / mean
        val out = FloatArray(27) { (above[it] * scale + below[it]) * 4f * PI.toFloat() / total * WEIGHT[it / 3] * 0.5f }
        for (k in 0 until 3) {
            out[k] += (look.skyLight[k] + look.groundLight[k]) * 0.25f
            out[3 + k] += (look.skyLight[k] - look.groundLight[k]) * 0.25f
        }
        return out
    }

    /** The light on a surface facing [n], as the shader works it out. */
    fun lightOn(n: V3): FloatArray {
        val y = basis(n)
        return FloatArray(3) { k -> (0 until 9).sumOf { (light[it * 3 + k] * y[it]).toDouble() }.toFloat() }
    }

    companion object {
        const val FACES = 6

        /** Pixels along a side of the cube. */
        const val CUBE = 64

        // Spherical harmonics (Ramamoorthi and Hanrahan 2001): each constant squared, times how much of it a surface gathers.
        private val WEIGHT = floatArrayOf(
            0.079577f, 0.159155f, 0.159155f, 0.159155f, 0.298416f, 0.298416f, 0.024868f, 0.298416f, 0.074604f,
        )

        private fun basis(d: V3) = floatArrayOf(1f, d.y, d.z, d.x, d.x * d.y, d.y * d.z, 3f * d.z * d.z - 1f, d.x * d.z, d.x * d.x - d.y * d.y)

        /** Where the point ([a], [b]), each −1..1, of side [face] is seen: OpenGL's order (+x, −x, +y, −y, +z, −z) and turns. */
        fun direction(face: Int, a: Float, b: Float): V3 = when (face) {
            0 -> V3(1f, -b, -a)
            1 -> V3(-1f, -b, a)
            2 -> V3(a, 1f, b)
            3 -> V3(a, -1f, -b)
            4 -> V3(a, -b, 1f)
            else -> V3(-a, -b, -1f)
        }.unit()
    }
}

/**
 * Heaped summer clouds: a strip of the sky that repeats [TURNS] times round the world, from the horizon up to [TOP]. Two bytes a
 * pixel: how lit the cloud is there and how thick. Their colours are the world's ([Look3d.cloud], [Look3d.cloudShade]).
 */
object Clouds {
    const val WIDTH = 2048
    const val HEIGHT = 512
    const val TURNS = 4f

    /** The strip's top edge: this high over the horizon, in radians. */
    const val TOP = 0.7f

    private const val WIDE = 90f
    private const val HIGH = 40.107f

    val picture: ByteArray by lazy { draw() }

    /** One round puff of a heap: its middle, its radius (degrees). */
    private class Puff(val x: Float, val y: Float, val r: Float)

    private class Heap(val x: Float, val base: Float, val w: Float, val h: Float, val puffs: List<Puff>)

    /** Lit and thick at ([u], [v]) of the strip, 0..1 each ([u] repeats). */
    fun at(u: Float, v: Float): FloatArray {
        val x = Math.floorMod(floor(u * WIDTH).toInt(), WIDTH)
        val y = (v * HEIGHT).toInt()
        if (y !in 0 until HEIGHT) return floatArrayOf(1f, 0f)
        val o = (y * WIDTH + x) * 2
        return floatArrayOf((picture[o].toInt() and 255) / 255f, (picture[o + 1].toInt() and 255) / 255f)
    }

    /** The low ones are far away and small, the high ones near and big. */
    private fun heaps(): List<Heap> {
        val out = ArrayList<Heap>()
        fun row(count: Int, base: Float, spread: Float, w: Float, seed: Int) {
            for (i in 0 until count) {
                val half = w * (0.7f + 0.6f * Noise.hash(i, 1, seed))
                val high = half * (0.62f + 0.3f * Noise.hash(i, 4, seed))
                val x = (i + 0.7f * Noise.hash(i, 2, seed)) * WIDE / count
                val y = base + spread * Noise.hash(i, 3, seed)
                val puffs = List(22) { k ->
                    // Big ones low in the middle, small ones over and beside them.
                    val a = 2f * Noise.hash(k, 11 + i, seed) - 1f
                    val top = sqrt(max(0f, 1f - a * a))
                    val b = top * Noise.hash(k, 12 + i, seed) * 0.72f
                    val r = half * (0.13f + 0.27f * top * (1f - 0.55f * b) * (0.55f + 0.45f * Noise.hash(k, 13 + i, seed)))
                    Puff(x + a * half * 0.86f, y + b * high, r)
                }
                out += Heap(x, y, half, high, puffs)
            }
        }
        row(11, 1.6f, 1.6f, 3f, 1001)
        row(6, 5.2f, 2.4f, 5.4f, 1021)
        row(4, 11f, 3.5f, 8.5f, 1041)
        row(3, 21f, 5f, 12f, 1061)
        return out
    }

    private fun draw(): ByteArray {
        val out = ByteArray(WIDTH * HEIGHT * 2)
        val heaps = heaps()
        (0 until PARTS).map { p ->
            Thread { for (j in HEIGHT * p / PARTS until HEIGHT * (p + 1) / PARTS) row(j, heaps, out) }.apply { start() }
        }.forEach { it.join() }
        return out
    }

    private fun row(j: Int, heaps: List<Heap>, out: ByteArray) {
        val y = (j + 0.5f) * HIGH / HEIGHT
        val near = heaps.filter { y > it.base - it.h * 0.5f && y < it.base + it.h * 1.7f }
        if (near.isEmpty()) return
        for (i in 0 until WIDTH) {
            val x = (i + 0.5f) * WIDE / WIDTH
            var alpha = 0f
            var lit = 0f
            var warpX = 0f
            var warpY = 0f
            var fine = -1f
            for (c in near) {
                var dx = x - c.x
                if (dx > WIDE / 2f) dx -= WIDE
                if (dx < -WIDE / 2f) dx += WIDE
                if (abs(dx) > c.w * 1.5f) continue
                if (fine < 0f) {
                    // Noise pushes the round puffs about: big swirls, then small curls.
                    val u = x / WIDE
                    val v = y / WIDE
                    warpX = Surfaces.layers(u, v, 40, 40, 1101, 4) - 0.5f
                    warpY = Surfaces.layers(u, v, 40, 40, 1151, 4) - 0.5f
                    fine = Surfaces.layers(u, v, 160, 160, 1201, 3)
                }
                val size = c.w * 0.32f
                val px = dx + warpX * size
                // The base is flat: what hangs below it is pressed together.
                var py = y - c.base + warpY * size
                if (py < 0f) py *= 3.2f
                // The puff that bulges most towards the viewer.
                var most = 0f
                var nx = 0f
                var ny = 0f
                var nz = 1f
                for (p in c.puffs) {
                    val ax = px - (p.x - c.x)
                    val ay = py - (p.y - c.base)
                    val d = p.r * p.r - ax * ax - ay * ay
                    if (d <= 0f) continue
                    val z = sqrt(d)
                    if (z > most) {
                        most = z
                        nx = ax / p.r
                        ny = ay / p.r
                        nz = z / p.r
                    }
                }
                if (most <= 0f) continue
                val a = Noise.smooth(0.02f, 0.13f, most / c.w + (fine - 0.5f) * 0.09f)
                // The sun stands up on the left; the base lies in the cloud's own shade.
                val side = 0.5f + 0.5f * (nx * SUN_X + ny * SUN_Y + nz * SUN_Z)
                val up = Noise.smooth(-0.15f, 0.75f, py / c.h)
                val l = (side * side * (0.35f + 0.75f * up) + (fine - 0.5f) * 0.16f + 0.1f * up).coerceIn(0f, 1f)
                // The later heaps are nearer.
                lit = (l * a + lit * alpha * (1f - a)) / max(a + alpha * (1f - a), 1e-4f)
                alpha = a + alpha * (1f - a)
            }
            val o = (j * WIDTH + i) * 2
            out[o] = (lit * 255f).toInt().coerceIn(0, 255).toByte()
            // Gone before the strip's upper edge, so it ends without a line.
            out[o + 1] = (alpha * (1f - Noise.smooth(0.8f, 0.98f, j.toFloat() / HEIGHT)) * 255f).toInt().coerceIn(0, 255).toByte()
        }
    }

    private const val SUN_X = -0.5f
    private const val SUN_Y = 0.75f
    private const val SUN_Z = 0.43f
    private const val PARTS = 4
}
