package app.vaultchat.ui.wellness.nature3d

import app.vaultchat.ui.game.arrow3d.Mat4
import app.vaultchat.ui.game.arrow3d.Mesh
import app.vaultchat.ui.game.arrow3d.MeshBuilder
import app.vaultchat.ui.game.arrow3d.Noise
import app.vaultchat.ui.game.arrow3d.V3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** One flying bird: where, which way, and where its wings are. */
internal class Bird(val model: FloatArray, val flap: Float)

internal class ValleyFrame(
    val viewProj: FloatArray,
    /** The world upside down under the lake's surface, for the mirror picture. */
    val mirrored: FloatArray,
    val inverse: FloatArray,
    val eye: V3,
    val sun: V3,
    /** Where the sun is on the screen, 0..1 from the bottom left. */
    val sunAt: FloatArray,
    val day: Float,
    val birds: List<Bird>,
    /** 8 floats each: x, y, z, size in metres, r, g, b, a. */
    val points: FloatArray,
    val pointCount: Int,
    val pointScale: Float,
)

/**
 * The clock alarm's valley (D-38, owner 2026-12-22: "clock alarm with cool animation with Nature", a sunrise valley): a
 * lake between meadows and pines, mountains behind it, and the sky from the last stars to full day. [frame]'s day runs from 0
 * (night) over about 0.6 (the sun comes over the saddle) to 1. Made in code, no picture or model files.
 */
internal class ValleyScene {
    val land = land()
    val trees = trees()
    val meadow = meadow()
    val flowers = flowers()
    val bird = bird()
    val water = Mesh(
        floatArrayOf(-60f, 0f, 14f, 60f, 0f, 14f, 60f, 0f, -75f, -60f, 0f, -75f).let { p -> FloatArray(40) { i -> if (i % 10 < 3) p[i / 10 * 3 + i % 10] else 0f } },
        intArrayOf(0, 1, 2, 0, 2, 3),
    )

    private var points = FloatArray(8 * 160)
    private var count = 0

    fun frame(day: Float, timeS: Float, width: Float, height: Float, covered: Float, header: Float, look: Float = 0f): ValleyFrame {
        count = 0
        // The horizon a little under the middle of what is not covered.
        val horizon = covered + (1f - covered - header) * 0.30f
        val near = 0.25f
        // Never less than about 34 degrees across, so a tall phone still sees the mountains on both sides.
        val halfW = near * max(0.31f, 0.46f * width / height)
        val halfH = halfW * height / width
        val sway = sin(timeS * 0.11f)
        val eye = V3(0.25f * sway + look * 1.2f, heightAt(0f, EYE_Z) + 1.75f + 0.05f * sin(timeS * 0.17f), EYE_Z)
        val at = V3(eye.x * 0.4f - 3.2f + look * 16f, eye.y, -60f)
        val view = Mat4.lookAt(eye, at, V3(0f, 1f, 0f))
        val shift = (0.5f - horizon) * 2f * halfH
        val proj = Mat4.frustum(-halfW, halfW, -halfH + shift, halfH + shift, near, 420f)
        val viewProj = Mat4.mul(proj, view)
        val sun = sunAt(day)
        val s = Mat4.transform(viewProj, eye.x + sun.x * 300f, eye.y + sun.y * 300f, eye.z + sun.z * 300f)
        lights(day, timeS)
        return ValleyFrame(
            viewProj, Mat4.mul(viewProj, Mat4.scale(1f, -1f, 1f)), Mat4.invert(viewProj), eye, sun,
            floatArrayOf(s[0] / s[3] * 0.5f + 0.5f, s[1] / s[3] * 0.5f + 0.5f),
            day, birds(day, timeS), points, count, near / (2f * halfH) * height,
        )
    }

    private fun birds(day: Float, timeS: Float): List<Bird> {
        if (day < 0.3f) return emptyList()
        return List(9) { k ->
            // A loose V crossing from the left, again and again; each strays a little.
            val row = (k + 1) / 2
            val side = if (k % 2 == 0) 1f else -1f
            val go = ((timeS * 2.6f + 14f) % 92f) - 46f
            val x = go - row * 1.7f + 0.3f * sin(timeS * 0.7f + k)
            val z = -34f + side * row * 1.6f
            val y = 12.5f + 2.2f * sin(go * 0.06f) + 0.35f * sin(timeS * 0.9f + k * 1.7f) - (1f - Noise.smooth(0.3f, 0.5f, day)) * 6f
            // Beating their wings, with a glide in between.
            val beat = timeS * (8.5f + 0.7f * Noise.hash(k, 1, 5)) + k * 1.9f
            val glide = Noise.smooth(0.55f, 0.8f, sin(timeS * 0.5f + k * 0.9f) * 0.5f + 0.5f)
            val size = 0.85f
            Bird(
                Mat4.mul(Mat4.translation(x, y, z), Mat4.mul(Mat4.mul(Mat4.rotationY(0.95f), Mat4.rotationZ(0.06f * cos(go * 0.06f))), Mat4.scale(size, size * (1f - 0.75f * glide), size))),
                beat,
            )
        }
    }

    private fun point(x: Float, y: Float, z: Float, size: Float, r: Float, g: Float, b: Float, k: Float, a: Float = 0f) {
        if (k <= 0.004f && a <= 0.004f) return
        if ((count + 1) * 8 > points.size) points = points.copyOf(points.size * 2)
        val i = count++ * 8
        points[i] = x; points[i + 1] = y; points[i + 2] = z; points[i + 3] = size
        points[i + 4] = r * k; points[i + 5] = g * k; points[i + 6] = b * k; points[i + 7] = a
    }

    /** Fireflies at night, mist on the lake at sunrise, golden dust in the first sun. */
    private fun lights(day: Float, timeS: Float) {
        val mist = Noise.smooth(0.12f, 0.4f, day) * (1f - 0.75f * Noise.smooth(0.7f, 1f, day))
        for (k in 0 until 26) {
            val h = Noise.hash(k, 1, 71)
            val x = -26f + 52f * ((Noise.hash(k, 2, 71) + timeS * 0.004f * (0.5f + h)) % 1f)
            val z = -42f + 36f * h
            val warm = Noise.smooth(0.35f, 0.75f, day)
            point(x, 0.7f + 0.6f * Noise.hash(k, 3, 71), z, 9f + 7f * h, 0.62f + 0.33f * warm, 0.55f + 0.2f * warm, 0.66f - 0.1f * warm, 0.17f * mist, 0.20f * mist)
        }
        val night = 1f - Noise.smooth(0.15f, 0.45f, day)
        for (k in 0 until 34) {
            val h0 = Noise.hash(k, 4, 71); val h1 = Noise.hash(k, 5, 71)
            val x = -3.2f + 6.4f * h0 + 0.5f * sin(timeS * (0.3f + 0.3f * h1) + k)
            val z = 1.5f + 8.5f * h1
            val y = heightAt(x, z) + 0.35f + 1.1f * Noise.hash(k, 6, 71) + 0.2f * sin(timeS * 0.7f + k * 2f)
            val blink = (sin(timeS * (1.1f + h0) + k * 2.4f) * 0.5f + 0.5f).pow(3)
            point(x, y, z, 0.16f, 0.75f, 1f, 0.35f, 0.95f * night * blink)
        }
        val gold = Noise.smooth(0.5f, 0.75f, day)
        for (k in 0 until 46) {
            val h0 = Noise.hash(k, 7, 71); val h1 = Noise.hash(k, 8, 71)
            val p = (timeS * (0.03f + 0.03f * h0) + h1) % 1f
            val x = -3f + 6f * h1 + 0.6f * sin(timeS * 0.4f + k)
            val z = 1f + 9f * h0
            point(x, heightAt(x, z) + 0.2f + 2.6f * p, z, 0.035f + 0.045f * h0, 1f, 0.82f, 0.45f, 0.8f * gold * sin(p * PI.toFloat()))
        }
    }

    // ---- The land --------------------------------------------------------------------------------------------------

    private fun land(): Mesh {
        val b = MeshBuilder()
        val rows = 210
        val cols = 150
        for (r in 0..rows) {
            val t = r / rows.toFloat()
            // Fine near the viewer, coarser far away.
            val away = 1.5f + 243f * t.pow(1.9f)
            val z = EYE_Z + 3f - away
            for (c in 0..cols) {
                val x = (c / cols.toFloat() * 2f - 1f) * (9f + away * 0.62f) - away * 0.03f
                val y = heightAt(x, z)
                val e = 0.06f + away * 0.006f
                val n = V3(heightAt(x - e, z) - heightAt(x + e, z), 2f * e, heightAt(x, z - e) - heightAt(x, z + e)).unit()
                b.vertex(x, y, z, n.x, n.y, n.z)
            }
        }
        for (r in 0 until rows) for (c in 0 until cols) (r * (cols + 1) + c).let { b.quad(it, it + 1, it + cols + 2, it + cols + 1) }
        return b.build()
    }

    private fun trees(): Mesh {
        val b = MeshBuilder()
        var i = 0
        var placed = 0
        while (placed < 460 && i < 9000) {
            i++
            val away = 13f + 92f * Noise.hash(i, 1, 201).pow(1.3f)
            val x = (Noise.hash(i, 2, 201) * 2f - 1f) * (4f + away * 0.5f) - away * 0.03f
            val z = EYE_Z - away
            val y = heightAt(x, z)
            if (y < 0.55f || y > 17f) continue
            // In groups, leaving glades; none in the way of the view over the lake.
            if (Noise.fbm(x * 0.07f + 5f, z * 0.07f, 203) < 0.46f) continue
            if (z > -4f && abs(x) < 2.6f) continue
            placed++
            val tall = (2.6f + 3.4f * Noise.hash(i, 3, 201)) * (if (away < 25f) 0.8f else 1f)
            pine(b, x, y - 0.1f, z, tall, i)
        }
        return b.build()
    }

    private fun pine(b: MeshBuilder, x: Float, y: Float, z: Float, tall: Float, seed: Int) {
        val shade = 0.75f + 0.5f * Noise.hash(seed, 4, 201)
        val tiers = 5
        val sides = 8
        // Trunk.
        for (s in 0 until 4) {
            val a0 = 2f * PI.toFloat() * s / 4; val a1 = 2f * PI.toFloat() * (s + 1) / 4
            val w = tall * 0.022f
            val p = b.vertex(x + cos(a0) * w, y, z + sin(a0) * w, cos(a0), 0f, sin(a0), 0.09f, 0.055f, 0.035f)
            val q = b.vertex(x + cos(a1) * w, y, z + sin(a1) * w, cos(a1), 0f, sin(a1), 0.09f, 0.055f, 0.035f)
            val t = b.vertex(x, y + tall * 0.4f, z, cos(a0), 0f, sin(a0), 0.09f, 0.055f, 0.035f, 0.3f)
            b.tri(p, q, t)
        }
        for (k in 0 until tiers) {
            val low = y + tall * (0.13f + 0.155f * k)
            val high = low + tall * (0.34f - 0.022f * k)
            val r = tall * (0.21f - 0.034f * k)
            val turn = seed * 0.7f + k * 0.9f
            for (s in 0 until sides) {
                fun rim(j: Int): V3 {
                    val a = turn + 2f * PI.toFloat() * j / sides
                    val m = r * (0.8f + 0.4f * Noise.hash(seed + j % sides, k, 207))
                    return V3(x + cos(a) * m, low - tall * 0.03f * Noise.hash(seed + j % sides, k, 209), z + sin(a) * m)
                }
                val p = rim(s); val q = rim(s + 1)
                val a = turn + 2f * PI.toFloat() * (s + 0.5f) / sides
                val n = V3(cos(a), 0.55f, sin(a)).unit()
                val lo = 0.55f * shade; val hi = 1.25f * shade
                val v0 = b.vertex(p.x, p.y, p.z, n.x, n.y, n.z, 0.030f * lo, 0.070f * lo, 0.034f * lo, k / 5f)
                val v1 = b.vertex(q.x, q.y, q.z, n.x, n.y, n.z, 0.030f * lo, 0.070f * lo, 0.034f * lo, k / 5f)
                val v2 = b.vertex(x, high, z, n.x, n.y, n.z, 0.042f * hi, 0.095f * hi, 0.040f * hi, (k + 1.6f) / 5f)
                b.tri(v0, v1, v2)
            }
        }
    }

    private fun meadow(): Mesh {
        val b = MeshBuilder()
        for (i in 0 until 13000) {
            val away = 1.6f + 15f * Noise.hash(i, 1, 301).pow(1.6f)
            val x = (Noise.hash(i, 2, 301) * 2f - 1f) * (1.2f + away * 0.42f)
            val z = EYE_Z - away
            val y = heightAt(x, z)
            if (y < 0.13f) continue
            val tall = (0.13f + 0.24f * Noise.hash(i, 3, 301)) * (0.55f + 0.9f * Noise.fbm(x * 0.8f, z * 0.8f, 303))
            val yaw = 6.283f * Noise.hash(i, 4, 301)
            val w = 0.006f + 0.0012f * away
            val dx = cos(yaw) * w; val dz = sin(yaw) * w
            val lean = tall * 0.45f * (Noise.hash(i, 5, 301) - 0.5f)
            val dry = Noise.hash(i, 6, 301)
            val r = 0.10f + 0.12f * dry * dry; val g = 0.19f + 0.05f * dry; val bl = 0.035f + 0.02f * dry
            val v0 = b.vertex(x - dx, y - 0.02f, z - dz, 0f, 1f, 0.2f, r * 0.35f, g * 0.35f, bl * 0.35f, 0f)
            val v1 = b.vertex(x + dx, y - 0.02f, z + dz, 0f, 1f, 0.2f, r * 0.35f, g * 0.35f, bl * 0.35f, 0f)
            val v2 = b.vertex(x + dx * 0.6f + lean * 0.4f, y + tall * 0.6f, z + dz * 0.6f, 0f, 1f, 0.2f, r * 0.9f, g * 0.9f, bl, 0.5f)
            val v3 = b.vertex(x - dx * 0.6f + lean * 0.4f, y + tall * 0.6f, z - dz * 0.6f, 0f, 1f, 0.2f, r * 0.9f, g * 0.9f, bl, 0.5f)
            val v4 = b.vertex(x + lean, y + tall, z, 0f, 1f, 0.2f, r * 1.3f, g * 1.3f, bl * 1.2f, 1f)
            b.quad(v0, v1, v2, v3)
            b.tri(v3, v2, v4)
        }
        return b.build()
    }

    private fun flowers(): Mesh {
        val b = MeshBuilder()
        val kinds = listOf(floatArrayOf(0.86f, 0.84f, 0.80f), floatArrayOf(0.78f, 0.12f, 0.08f), floatArrayOf(0.42f, 0.22f, 0.72f), floatArrayOf(0.92f, 0.62f, 0.10f))
        for (i in 0 until 420) {
            val away = 2.1f + 9f * Noise.hash(i, 1, 401).pow(1.3f)
            val x = (Noise.hash(i, 2, 401) * 2f - 1f) * (1.0f + away * 0.36f)
            val z = EYE_Z - away
            val ground = heightAt(x, z)
            if (ground < 0.16f) continue
            val c = kinds[(Noise.fbm(x * 0.5f + 9f, z * 0.5f, 403) * 23f + Noise.hash(i, 3, 401)).toInt() % kinds.size]
            val tall = 0.24f + 0.2f * Noise.hash(i, 4, 401)
            val y = ground + tall
            val r = 0.034f + 0.024f * Noise.hash(i, 5, 401)
            // Stem.
            val s0 = b.vertex(x - 0.004f, ground, z, 0f, 1f, 0f, 0.05f, 0.1f, 0.03f, 0f)
            val s1 = b.vertex(x + 0.004f, ground, z, 0f, 1f, 0f, 0.05f, 0.1f, 0.03f, 0f)
            val s2 = b.vertex(x, y, z, 0f, 1f, 0f, 0.08f, 0.16f, 0.04f, 1f)
            b.tri(s0, s1, s2)
            // Petals, turned a little to the viewer.
            val petals = 7
            val turn = 6.28f * Noise.hash(i, 6, 401)
            fun at(a: Float, m: Float, lift: Float) = V3(x + cos(a) * m, y + sin(a) * m * 0.62f + lift, z + sin(a) * m * -0.5f + lift)
            for (k in 0 until petals) {
                val a = turn + 6.283f * k / petals
                val mid = at(a, 0f, 0f)
                val l = at(a - 0.36f, r * 0.75f, 0.002f); val o = at(a, r * 1.15f, 0.006f); val q = at(a + 0.36f, r * 0.75f, 0.002f)
                val ids = listOf(mid, l, o, q).mapIndexed { j, p -> (if (j == 0) 0.6f else 1f).let { d -> b.vertex(p.x, p.y, p.z, 0f, 0.8f, 0.6f, c[0] * d, c[1] * d, c[2] * d, 1f) } }
                b.quad(ids[0], ids[1], ids[2], ids[3])
            }
            val heart = (0 until 6).map { k -> at(6.283f * k / 6, r * 0.32f, 0.009f).let { b.vertex(it.x, it.y, it.z, 0f, 0.8f, 0.6f, 0.75f, 0.5f, 0.06f, 1f) } }
            for (k in 1 until 5) b.tri(heart[0], heart[k], heart[k + 1])
        }
        return b.build()
    }

    /** A bird flying along +x, 2 wide; aux is how far out on the wing. */
    private fun bird(): Mesh {
        val b = MeshBuilder()
        fun v(x: Float, y: Float, z: Float, aux: Float, k: Float = 1f) = b.vertex(x, y, z, 0f, 1f, 0f, 0.05f * k, 0.05f * k, 0.06f * k, aux)
        val nose = v(0.42f, 0.02f, 0f, 0f); val tail = v(-0.45f, 0.02f, 0f, 0f)
        for (s in floatArrayOf(-1f, 1f)) {
            val side = v(0.05f, -0.02f, 0.07f * s, 0f)
            b.tri(nose, side, tail)
            b.tri(tail, v(-0.62f, 0.02f, 0.10f * s, 0f), v(-0.62f, 0.02f, 0f, 0f))
            val front = v(0.18f, 0.03f, 0.03f * s, 0f); val back = v(-0.14f, 0.03f, 0.03f * s, 0f)
            val elbowF = v(0.22f, 0.05f, 0.5f * s, 0.5f * s, 1.3f); val elbowB = v(-0.10f, 0.05f, 0.5f * s, 0.5f * s, 1.3f)
            val tip = v(-0.05f, 0.05f, 1.05f * s, 1.05f * s, 1.6f)
            b.quad(front, elbowF, elbowB, back)
            b.tri(elbowF, tip, elbowB)
        }
        return b.build()
    }

    companion object {
        const val EYE_Z = 12f

        /** Towards the sun: from below the mountains to well over the saddle between them. */
        fun sunAt(day: Float): V3 {
            val up = -0.16f + 0.42f * Noise.smooth(0f, 1.15f, day)
            return V3(-0.075f - 0.03f * day, up, -1f).unit()
        }

        /** The land's height; the lake lies where it is below 0. */
        fun heightAt(x: Float, z: Float): Float {
            val ex = (x - 1f) / 21f
            val ez = (z + 24f) / 25f
            val e = sqrt(ex * ex + ez * ez) + 0.16f * (Noise.fbm(x * 0.07f, z * 0.07f, 101) - 0.5f)
            var h = -1.6f * (1f - Noise.smooth(0.70f, 1.03f, e)) + 5.2f * Noise.smooth(0.98f, 2.1f, e)
            h += (0.55f * Noise.fbm(x * 0.13f, z * 0.13f, 103) - 0.2f) * Noise.smooth(0.98f, 1.2f, e)
            // Hills on both sides of the valley.
            val aside = Noise.smooth(12f, 60f, abs(x + 2f + z * 0.02f))
            h += aside * (5f + 16f * Noise.fbm(x * 0.035f, z * 0.035f, 105)) * Noise.smooth(4f, -30f, z)
            // The mountains, with a saddle where the sun comes up.
            val m = Noise.smooth(-52f, -150f, z)
            if (m > 0f) {
                val ridge = 1f - abs(2f * Noise.fbm(x * 0.017f + 3.3f, z * 0.017f, 107, 5) - 1f)
                val saddle = 1f - 0.66f * exp(-((x + 15f) / 17f).let { it * it })
                h += m * (6f + 66f * ridge.pow(2.2f)) * saddle
            }
            return h
        }
    }
}
