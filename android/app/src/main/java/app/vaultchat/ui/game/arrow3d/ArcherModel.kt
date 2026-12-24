package app.vaultchat.ui.game.arrow3d

import app.vaultchat.ui.game.arrow.ArcherBody
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** The shapes only the archers and the banners use. All made in code. */
internal object ArcherShapes {
    /** A bare arm or a leg with its muscle, radius about 1 at z = 0 and thinner at z = 1. */
    fun limb(): Mesh {
        val b = MeshBuilder()
        val segs = 16
        val profile = listOf(0f to 0.92f, 0.12f to 1.02f, 0.3f to 1.08f, 0.5f to 1f, 0.75f to 0.8f, 1f to 0.66f)
        for ((z, r) in profile) for (j in 0..segs) {
            val a = 2f * PI.toFloat() * j / segs
            b.vertex(cos(a) * r, sin(a) * r, z, cos(a), sin(a), 0.12f)
        }
        for (i in 0 until profile.size - 1) for (j in 0 until segs) {
            val p = i * (segs + 1) + j
            b.quad(p, p + 1, p + segs + 2, p + segs + 1)
        }
        return b.build()
    }

    // The body's outline in metres over the hip: height, half width, how far it stands out in front and behind.
    private val BODY = listOf(
        floatArrayOf(-0.17f, 0.13f, 0.1f, 0.11f), floatArrayOf(-0.06f, 0.19f, 0.125f, 0.15f), floatArrayOf(0.04f, 0.18f, 0.115f, 0.125f),
        floatArrayOf(0.17f, 0.14f, 0.1f, 0.095f), floatArrayOf(0.3f, 0.152f, 0.115f, 0.1f), floatArrayOf(0.44f, 0.18f, 0.158f, 0.115f),
        floatArrayOf(0.55f, 0.195f, 0.142f, 0.125f), floatArrayOf(0.66f, 0.19f, 0.105f, 0.115f), floatArrayOf(0.73f, 0.13f, 0.085f, 0.09f),
        floatArrayOf(0.8f, 0.07f, 0.066f, 0.07f), floatArrayOf(0.95f, 0.062f, 0.06f, 0.062f),
    )

    /** The body from the hips to the neck in metres: x to the front, y to the side, z up. In a sports top and dark trousers. */
    fun torso(top: FloatArray, skin: FloatArray): Mesh {
        val b = MeshBuilder()
        val rows = 100
        val segs = 48
        val trousers = floatArrayOf(0.2f, 0.2f, 0.21f)
        val band = floatArrayOf(0.1f, 0.1f, 0.12f)
        for (i in 0..rows) {
            val h = -0.17f + 1.12f * i / rows
            val k = (1 until BODY.size).first { h <= BODY[it][0] + 1e-4f }
            val t = Noise.smooth(BODY[k - 1][0], BODY[k][0], h)
            fun at(c: Int) = BODY[k - 1][c] + (BODY[k][c] - BODY[k - 1][c]) * t
            for (j in 0..segs) {
                val a = 2f * PI.toFloat() * j / segs
                val x = cos(a) * (if (cos(a) > 0f) at(2) else at(3))
                val y = sin(a) * at(1)
                // The neckline: a scoop in front (the straps are drawn on their own). Every edge blends over a centimetre.
                val cloth = 0.545f + 1.2f * y * y - h
                fun step(edge: Float) = Noise.smooth(-0.007f, 0.007f, h - edge)
                val dark = if (h < 0.285f) 0.8f else 0.94f + 0.06f * sin(y * 90f + h * 25f)
                val line = if (h < 0.25f && cos(a) > 0.5f) 1f - 0.1f * exp(-(y / 0.012f).pow(2)) else 1f
                val c = FloatArray(3) { n ->
                    val above = skin[n] + (top[n] * dark - skin[n]) * Noise.smooth(-0.007f, 0.007f, cloth)
                    var v = trousers[n] + (band[n] - trousers[n]) * step(0.035f)
                    v += (skin[n] * line - v) * step(0.075f)
                    v + (above - v) * step(0.245f)
                }
                b.vertex(x, y, h, cos(a), sin(a), 0f, c[0], c[1], c[2])
            }
        }
        for (i in 0 until rows) for (j in 0 until segs) {
            val p = i * (segs + 1) + j
            b.quad(p, p + 1, p + segs + 2, p + segs + 1)
        }
        b.smoothNormals { p -> V3(p.x, p.y, 0f) }
        return b.build()
    }

    /** A bell curve, 1 at 0. */
    private fun bell(x: Float) = exp(-x * x)

    /** The head in metres round its middle: x to the front, y up. A face with a jaw, cheeks, a nose and lips. */
    fun head(skin: FloatArray): Mesh {
        val b = MeshBuilder()
        val rings = 64
        val segs = 60
        for (i in 0..rings) for (j in 0..segs) {
            val th = PI.toFloat() * i / rings
            // Closer together at the face than at the back.
            val s = 2f * j / segs - 1f
            val ph = PI.toFloat() * (if (s < 0f) -1f else 1f) * abs(s).pow(1.5f)
            val d = V3(sin(th) * cos(ph), cos(th), sin(th) * sin(ph))
            val low = Noise.smooth(0.05f, -0.95f, d.y)
            var x = d.x * (if (d.x > 0f) 0.205f else 0.22f)
            val y = d.y * (if (d.y < 0f) 0.226f else 0.255f)
            val z = d.z * 0.19f * (1f - 0.46f * low)
            var r = 1f
            var g = 1f
            var bl = 1f
            if (d.x > 0f) {
                val side = abs(d.z)
                x += 0.02f * bell(d.z / 0.3f) * bell((d.y + 0.8f) / 0.2f) + 0.012f * low
                x += 0.05f * bell(d.z / 0.085f) * bell((d.y + 0.17f) / 0.09f) + 0.018f * bell(d.z / 0.08f) * bell((d.y - 0.02f) / 0.16f)
                x -= 0.016f * bell((side - 0.36f) / 0.15f) * bell((d.y - 0.08f) / 0.1f)
                x += 0.006f * bell((side - 0.5f) / 0.2f) * bell((d.y + 0.15f) / 0.15f)
                val lips = bell(d.z / 0.21f) * bell((d.y + 0.5f) / 0.075f)
                x += 0.016f * lips - 0.008f * bell(d.z / 0.17f) * bell((d.y + 0.5f) / 0.014f)
                // Rosy lips and cheeks, a darker line between the lips and a shade round the eyes.
                val red = Noise.smooth(0.35f, 0.6f, lips)
                val blush = 0.5f * bell((side - 0.52f) / 0.16f) * bell((d.y + 0.2f) / 0.13f)
                val line = bell(d.z / 0.16f) * bell((d.y + 0.5f) / 0.014f)
                val lid = 0.3f * bell((side - 0.36f) / 0.15f) * bell((d.y - 0.12f) / 0.09f)
                r = (1f - 0.12f * red) * (1f - 0.35f * line) * (1f - 0.4f * lid)
                g = (1f - 0.42f * red - 0.16f * blush) * (1f - 0.5f * line) * (1f - 0.6f * lid)
                bl = (1f - 0.36f * red - 0.14f * blush) * (1f - 0.5f * line) * (1f - 0.6f * lid)
            }
            b.vertex(x, y, z, d.x, d.y, d.z, skin[0] * r, skin[1] * g, skin[2] * bl)
        }
        for (i in 0 until rings) for (j in 0 until segs) {
            val a = i * (segs + 1) + j
            b.quad(a, a + segs + 1, a + segs + 2, a + 1)
        }
        b.smoothNormals { it }
        return b.build()
    }

    /** Hair combed back from the face to a high tie, in strands; the same axes as [head]. */
    fun hair(): Mesh {
        val b = MeshBuilder()
        val open = V3(1f, 0f, 0f)
        val segs = 96
        val rows = 16
        val tie = V3(-0.8f, 0.6f, 0f)
        for (i in 0..rows + 2) for (j in 0..segs) {
            val ph = 2f * PI.toFloat() * j / segs
            val c = cos(ph)
            // How far from the front the hair begins: at the forehead, before the ears, and at the nape.
            val from = if (c > 0f) 41f + 33f * (1f - c) else 74f + 52f * -c
            val edge = PI.toFloat() - from * PI.toFloat() / 180f
            val f = (i.toFloat() / rows).coerceAtMost(1f)
            val th = edge * f
            val d = open * -cos(th) + V3(0f, c * sin(th), sin(ph) * sin(th))
            val low = Noise.smooth(0.05f, -0.95f, d.y)
            // Strands from the hairline to the tie: ridges that fade where they meet.
            val ridge = sin(ph * 24f + 5f * Noise.value(f * 3f, ph * 2f, 411)) * Noise.smooth(0.05f, 0.4f, f)
            val out = (when (i) { rows + 1 -> 1.0f; rows + 2 -> 0.9f; else -> 1.1f }) + 0.009f * ridge + 0.05f * bell(d.cross(tie).length() / 0.35f) * (if (d.dot(tie) > 0f) 1f else 0f)
            val p = V3(d.x * (if (d.x > 0f) 0.205f else 0.22f) * out, d.y * (if (d.y < 0f) 0.226f else 0.255f) * out + 0.006f * d.y, d.z * 0.19f * (1f - 0.36f * low) * out)
            val shade = 0.92f + 0.2f * ridge
            b.vertex(p.x, p.y, p.z, d.x, d.y, d.z, shade, shade, shade)
        }
        for (i in 0 until rows + 2) for (j in 0 until segs) {
            val a = i * (segs + 1) + j
            b.quad(a, a + segs + 1, a + segs + 2, a + 1)
        }
        b.smoothNormals { it }
        return b.build()
    }

    /** A ponytail in metres from its tie at the origin: out along x, over and down, in strands that end in points. */
    fun ponytail(): Mesh {
        val b = MeshBuilder()
        val rows = 22
        val segs = 30
        for (lock in 0 until 4) {
            val first = b.count
            val turn = (lock - 1.5f) * 0.22f
            val long = 0.62f - 0.05f * abs(lock - 1.2f)
            fun along(f: Float): V3 {
                val a = 0.8f - 2.25f * f.pow(0.6f)
                // The path is the sum of its steps; a short closed form that rises, turns over and falls.
                return V3(long * (0.5f * f + 0.1f * sin(PI.toFloat() * f)), long * (0.42f * sin(2.2f * f.pow(0.7f)) * (1f - 0.55f * f) - 0.78f * f * f + 0.02f * a), 0f) +
                    V3(0f, 0f, turn * 0.28f * sin(PI.toFloat() * f.pow(0.8f)))
            }
            for (i in 0..rows) {
                val f = i.toFloat() / rows
                val axis = (along((f + 0.02f).coerceAtMost(1f)) - along((f - 0.02f).coerceAtLeast(0f))).unit()
                val u = axis.cross(V3(0f, 0f, 1f)).unit()
                val w = axis.cross(u)
                val c = along(f)
                val thick = 0.04f + 0.05f * sin(PI.toFloat() * f.pow(0.75f))
                val r = thick * (1f - Noise.smooth(0.6f + 0.05f * lock, 1f, f) * 0.97f)
                for (j in 0..segs) {
                    val a = 2f * PI.toFloat() * j / segs
                    val ridge = sin(a * 9f + f * 4f + lock)
                    val d = u * cos(a) + w * sin(a)
                    val p = c + d * (r * (1f + 0.08f * ridge))
                    val shade = 0.92f + 0.2f * ridge
                    b.vertex(p.x, p.y, p.z, d.x, d.y, d.z, shade, shade, shade)
                }
            }
            for (i in 0 until rows) for (j in 0 until segs) {
                val a = first + i * (segs + 1) + j
                b.quad(a, a + 1, a + segs + 2, a + segs + 1)
            }
        }
        return b.build()
    }

    /** A hanging cloth, 1 wide and 1 long from y = 0 down, ending in a point, with gentle folds. */
    fun banner(): Mesh {
        val b = MeshBuilder()
        val cols = 12
        val rows = 6
        for (i in 0..rows) for (j in 0..cols) {
            val u = j.toFloat() / cols - 0.5f
            val v = i.toFloat() / rows
            val length = 1f - 0.22f * abs(u) * 2f
            val z = 0.05f * v * cos(u * 16f)
            val shade = 0.86f + 0.14f * cos(u * 16f) * v
            b.vertex(u, -v * length, z, 0.35f * v * sin(u * 16f), 0f, 1f, shade, shade, shade)
        }
        for (i in 0 until rows) for (j in 0 until cols) {
            val a = i * (cols + 1) + j
            b.quad(a, a + 1, a + cols + 2, a + cols + 1)
        }
        return b.build()
    }
}

/**
 * The archers of the 3D Arrow Duel after the owner's picture (2026-12-24, "need this type of graphics"): an athletic archer
 * in a sports top and dark trousers with a ponytail, wrist wraps, a leather quiver and a wooden bow, turned towards the
 * viewer. Mine wears green, the other red. They keep the jetpack and stay inside the rules' hit areas.
 */
internal class ArcherModel(private val ids: Ids, private val wind: Float) {
    /** Where the archers' own shapes are among the scene's meshes; [torso] and [head] are two each, mine first. */
    class Ids(first: Int) {
        val limb = first
        val torso = first + 1
        val head = first + 3
        val hair = first + 5
        val ponytail = first + 6
        val banner = first + 7
    }

    class Dress(val top: FloatArray, val skin: FloatArray, val hair: FloatArray, val accent: FloatArray)

    fun draw(out: MutableList<Draw>, fx: Particles, a: ArcherLook, timeS: Float) {
        val pose = a.pose
        // A fallen body lies on what is under it, not in it.
        val lie = if (a.fallen) 0.13f else 0f
        fun at(i: Int, z: Float) = V3(pose[i].x.toFloat(), pose[i].y.toFloat() + lie, z)
        val hip = at(ArcherBody.HIP, 0f)
        val neck = at(ArcherBody.NECK, 0f)
        val head = at(ArcherBody.HEAD, 0f)
        val up = (neck - hip).unit()
        val perp = V3(-up.y, up.x, 0f)
        val fwd = if ((at(ArcherBody.BOW_HAND, 0f) - head).dot(perp) >= 0f) perp else perp * -1f
        val zz = V3(0f, 0f, 1f)
        val dress = if (a.mine) MINE else OTHER
        // An archer stands side on: the chest towards the viewer, the face between the viewer and the target.
        val chest = (fwd * 0.6f + zz * 0.8f).unit()
        val look = (fwd * 0.8f + zz * 0.6f).unit()
        val other = if (a.mine) 0 else 1

        legs(out, ::at, hip, zz, chest)
        out += Draw(ids.torso + other, Scene3d.frame(hip, chest, up.cross(chest), up), WHITE, Shaders.SKIN, 0.55f)
        val across = up.cross(chest)
        fun body(x: Float, y: Float, h: Float) = hip + chest * x + across * y + up * h
        for (y in floatArrayOf(-0.095f, 0.095f)) {
            limb(out, body(0.125f, y, 0.53f), body(0.075f, y, 0.68f), 0.019f, dress.top, Shaders.CLOTH, 0.8f)
            limb(out, body(0.075f, y, 0.68f), body(-0.07f, y, 0.69f), 0.019f, dress.top, Shaders.CLOTH, 0.8f)
            limb(out, body(-0.07f, y, 0.69f), body(-0.11f, y, 0.53f), 0.019f, dress.top, Shaders.CLOTH, 0.8f)
        }
        jetpack(out, fx, a, neck, up, chest, zz, dress, timeS)
        quiver(out, hip, neck, up, fwd, chest)
        head(out, head, up, look, dress, ids.head + other)
        ponytail(out, head + up * 0.15f - look * 0.19f, look, dress, if (a.fallen) 0f else timeS + (if (a.mine) 0f else 3f), a.fallen)
        arms(out, neck, up, fwd, zz, dress, ::at)
    }

    private fun legs(out: MutableList<Draw>, at: (Int, Float) -> V3, hip: V3, zz: V3, chest: V3) {
        for ((knee, foot, z) in listOf(Triple(ArcherBody.BACK_KNEE, ArcherBody.BACK_FOOT, -0.09f), Triple(ArcherBody.FRONT_KNEE, ArcherBody.FRONT_FOOT, 0.09f))) {
            val k = at(knee, z)
            val f = at(foot, z)
            val h = hip + V3((k.x - hip.x) * 0.45f, -0.04f, z * 0.8f)
            out += Draw(ids.limb, Mat4.along(h, k, 0.128f), TROUSERS, Shaders.CLOTH, 0.75f)
            ball(out, k, 0.086f, TROUSERS, Shaders.CLOTH, 0.75f)
            out += Draw(ids.limb, Mat4.along(k, f, 0.093f), TROUSERS, Shaders.CLOTH, 0.75f)
            // Leather boots with a cuff, laces and a sole, the toes turned a little to the viewer.
            val shin = (k - f).unit()
            val side = if (abs(k.x - f.x) > 0.02f && f.x < k.x) -1f else 1f
            val toe = V3(chest.x * 1.2f + side * 0.15f, 0f, 0.6f).unit()
            out += Draw(Scene3d.CYLINDER, Mat4.along(f + V3(0f, 0.05f, 0f), f + shin * 0.24f, 0.09f), BOOT, Shaders.PLAIN, 0.6f)
            out += Draw(Scene3d.CYLINDER, Mat4.along(f + shin * 0.21f, f + shin * 0.27f, 0.104f), LEATHER_LIGHT, Shaders.PLAIN, 0.6f)
            ellipsoid(out, f + toe * 0.07f + V3(0f, 0.06f, 0f), toe * 0.17f, V3(0f, 0.07f, 0f), toe.cross(V3(0f, 1f, 0f)) * 0.078f, BOOT, Shaders.PLAIN, 0.55f)
            out += Draw(Scene3d.BOX, Scene3d.frame(f + toe * 0.06f + V3(0f, 0.013f, 0f), toe * 0.3f, V3(0f, 0.026f, 0f), toe.cross(V3(0f, 1f, 0f)) * 0.14f), SOLE, Shaders.PLAIN, 0.8f)
        }
    }

    private fun quiver(out: MutableList<Draw>, hip: V3, neck: V3, up: V3, fwd: V3, chest: V3) {
        val base = hip + up * 0.16f - chest * 0.24f - fwd * 0.02f
        val top = neck + up * 0.0f - chest * 0.24f - fwd * 0.34f
        val axis = (top - base).unit()
        out += Draw(Scene3d.CYLINDER, Mat4.along(base, top, 0.088f), LEATHER, Shaders.PLAIN, 0.55f)
        ball(out, base, 0.088f, LEATHER, Shaders.PLAIN, 0.55f)
        for (t in floatArrayOf(0.04f, 0.6f, 0.94f)) {
            val c = base + (top - base) * t
            out += Draw(Scene3d.CYLINDER, Mat4.along(c - axis * 0.028f, c + axis * 0.028f, 0.096f), LEATHER_LIGHT, Shaders.PLAIN, 0.5f)
        }
        val across = axis.cross(chest).unit()
        val deep = axis.cross(across)
        for (k in 0 until 5) {
            val o = across * ((k - 2f) * 0.033f) + deep * (if (k % 2 == 0) 0.028f else -0.028f)
            val tip = top + axis * (0.25f + 0.07f * Noise.hash(k, 1, 401)) + o * 1.5f
            out += Draw(Scene3d.CYLINDER, Mat4.along(top - axis * 0.05f + o, tip, 0.01f), SHAFT, Shaders.PLAIN, 0.6f)
            for (turn in 0..1) {
                val v = if (turn == 0) across else deep
                val n = if (turn == 0) deep else across
                out += Draw(Scene3d.BOX, Scene3d.frame(tip - axis * 0.075f, v * 0.075f, axis * 0.13f, n * 0.006f), FEATHER, Shaders.CLOTH, 0.8f)
            }
        }
        // Its strap over the chest.
        val from = neck - up * 0.06f - fwd * 0.13f + chest * 0.1f
        val mid = hip + up * 0.46f + chest * 0.187f
        val to = hip + up * 0.2f + chest * 0.1f + fwd * 0.11f
        for ((p, q) in listOf(from to mid, mid to to)) out += Draw(Scene3d.CYLINDER, Mat4.along(p, q, 0.022f), LEATHER, Shaders.PLAIN, 0.5f)
    }

    private fun jetpack(out: MutableList<Draw>, fx: Particles, a: ArcherLook, neck: V3, up: V3, chest: V3, zz: V3, dress: Dress, timeS: Float) {
        val pack = neck - up * 0.36f - chest * 0.2f
        val across = up.cross(chest)
        out += Draw(Scene3d.BOX, Scene3d.frame(pack + chest * 0.03f, chest * 0.08f, up * 0.28f, across * 0.22f), DARK_METAL, Shaders.METAL, 0.45f)
        for (side in floatArrayOf(-0.13f, 0.13f)) {
            val top = pack + up * 0.17f + across * side
            val bottom = pack - up * 0.17f + across * side
            out += Draw(Scene3d.CYLINDER, Mat4.along(bottom, top, 0.072f), STEEL, Shaders.METAL, 0.3f)
            ball(out, top, 0.072f, dress.accent, Shaders.PLAIN, 0.35f)
            ball(out, bottom, 0.072f, STEEL, Shaders.METAL, 0.3f)
            val nozzle = bottom - up * 0.15f
            out += Draw(Scene3d.CONE, Mat4.along(nozzle, bottom, 0.06f), DARK_METAL, Shaders.METAL, 0.4f)
            if (!a.jet || a.fallen) continue
            val flicker = 0.75f + 0.25f * sin(timeS * 47f + side * 30f)
            for (k in 0 until 18) {
                val t = k / 18f
                val p = nozzle - up * (t * 1.05f * flicker) + zz * (0.03f * sin(timeS * 31f + k))
                val (r, g, b) = when {
                    t < 0.12f -> Triple(0.75f, 0.9f, 1f)
                    t < 0.4f -> Triple(1f, 0.85f, 0.4f)
                    else -> Triple(1f, 0.45f, 0.1f)
                }
                fx.add(p, 0.2f * (1f - t * 0.55f), r, g, b, (1f - t) * 0.9f)
            }
            fx.add(nozzle - up * 0.15f, 0.6f, 1f, 0.6f, 0.2f, 0.3f)
            // Smoke rolling away below.
            for (k in 0 until 5) {
                val t = (timeS * 1.4f + k / 5f + side) % 1f
                fx.add(nozzle - up * (0.8f + 1.1f * t) + V3(sin(k * 2.4f + timeS) * 0.25f * t + wind * 0.08f * t, 0f, 0f), 0.2f + 0.5f * t, 0.85f, 0.86f, 0.9f, 0.3f * (1f - t))
            }
        }
    }

    private fun head(out: MutableList<Draw>, head: V3, up: V3, look: V3, dress: Dress, mesh: Int) {
        val side = look.cross(up)
        fun p(x: Float, y: Float, z: Float) = head + look * x + up * y + side * z
        out += Draw(mesh, Scene3d.frame(head, look, up, side), WHITE, Shaders.SKIN, 0.5f)
        for (s in floatArrayOf(-1f, 1f)) {
            // Each eye turns a little outwards with the face: white, iris, pupil, a glint, a dark lash line and a set brow.
            val out1 = (look * 0.94f + side * (0.3f * s)).unit()
            val along = up.cross(out1).unit()
            val eye = p(0.166f, 0.018f, 0.068f * s)
            ellipsoid(out, eye, out1 * 0.022f, up * 0.031f, along * 0.046f, EYE_WHITE, Shaders.PLAIN, 0.3f)
            ellipsoid(out, eye + out1 * 0.012f, out1 * 0.013f, up * 0.0275f, along * 0.0255f, IRIS, Shaders.PLAIN, 0.2f)
            ellipsoid(out, eye + out1 * 0.018f, out1 * 0.01f, up * 0.0155f, along * 0.0145f, PUPIL, Shaders.PLAIN, 0.1f)
            ball(out, eye + out1 * 0.025f + up * 0.011f + look.cross(up) * 0.006f, 0.0062f, EYE_WHITE, Shaders.GLOW, 0.1f)
            val slant = (along * s + up * 0.22f).let { if (it.dot(side * s) < 0f) (along * -s + up * 0.22f) else it }.unit()
            ellipsoid(out, eye + up * 0.0285f + out1 * 0.011f, slant * 0.051f, up * 0.0085f, out1 * 0.014f, PUPIL, Shaders.PLAIN, 0.7f)
            // Lower at the nose than at the temple: a determined look.
            val brow = p(0.176f, 0.074f, 0.074f * s)
            val lift = (slant + up * 0.12f).unit()
            ellipsoid(out, brow, lift * 0.052f, up * 0.0105f, out1 * 0.014f, dress.hair, Shaders.PLAIN, 0.8f)
            // The ear, before the hairline.
            ellipsoid(out, p(0.04f, -0.01f, 0.18f * s), look * 0.03f, up * 0.05f, side * 0.018f, dress.skin, Shaders.SKIN, 0.6f)
            // A loose lock by the temple.
            var q = p(0.105f, 0.13f, 0.155f * s)
            for (k in 0 until 6) {
                val step = (up * -1f + look * (0.35f - 0.16f * k) + side * (s * (0.28f - 0.09f * k))).unit() * 0.045f
                ellipsoid(out, q + step * 0.5f, step * 0.75f, look * (0.013f - 0.0015f * k), side * (0.011f - 0.0012f * k), dress.hair, Shaders.PLAIN, 0.45f)
                q += step
            }
        }
        out += Draw(ids.hair, Scene3d.frame(head, look, up, side), dress.hair, Shaders.PLAIN, 0.5f, cull = false)
    }

    /** The ponytail from its tie at [from]: it swings, and the wind carries it. */
    private fun ponytail(out: MutableList<Draw>, from: V3, look: V3, dress: Dress, t: Float, limp: Boolean) {
        val back = V3(-look.x, 0f, 0f).unit()
        ellipsoid(out, from, V3(0.035f, 0f, 0f), V3(0f, 0.055f, 0f), V3(0f, 0f, 0.055f), dress.accent, Shaders.CLOTH, 0.7f)
        val swing = 0.14f * sin(t * 2.6f) + 0.05f * sin(t * 5.3f) + (if (limp) 0.5f else -0.09f * wind * back.x)
        val x = back * cos(swing) - V3(0f, sin(swing), 0f)
        val y = back * sin(swing) + V3(0f, cos(swing), 0f)
        val z = x.cross(y)
        out += Draw(ids.ponytail, Scene3d.frame(from, x, y, (z + x * (0.12f * sin(t * 1.9f))).unit()), dress.hair, Shaders.PLAIN, 0.5f)
    }

    private fun arms(out: MutableList<Draw>, neck: V3, up: V3, fwd: V3, zz: V3, dress: Dress, at: (Int, Float) -> V3) {
        val shoulder = neck - up * 0.12f
        val bow = Triple(shoulder + fwd * 0.16f + zz * 0.07f, at(ArcherBody.BOW_ELBOW, 0.2f), at(ArcherBody.BOW_HAND, BOW_Z))
        val draw = Triple(shoulder - fwd * 0.16f + zz * 0.03f, at(ArcherBody.BACK_ELBOW, 0.2f), at(ArcherBody.BACK_HAND, BOW_Z + 0.02f))
        for ((i, arm) in listOf(draw, bow).withIndex()) {
            val (s, e, h) = arm
            ellipsoid(out, s, fwd * 0.085f, up * 0.088f, zz * 0.082f, dress.skin, Shaders.SKIN, 0.5f)
            out += Draw(ids.limb, Mat4.along(s, e, 0.074f), dress.skin, Shaders.SKIN, 0.5f)
            ball(out, e, 0.055f, dress.skin, Shaders.SKIN, 0.5f)
            out += Draw(ids.limb, Mat4.along(e, h, 0.062f), dress.skin, Shaders.SKIN, 0.5f)
            // The black wrap round the wrist and the palm.
            val fore = (h - e).unit()
            out += Draw(Scene3d.CYLINDER, Mat4.along(h - fore * 0.15f, h - fore * 0.03f, 0.056f), WRAP, Shaders.CLOTH, 0.7f)
            ellipsoid(out, h, fore * 0.058f, up * 0.056f, zz * 0.042f, if (i == 0) WRAP else dress.skin, if (i == 0) Shaders.CLOTH else Shaders.SKIN, 0.6f)
            // Fingers closed round the grip, or hooked on the string.
            val v = zz.cross(fore).unit()
            for (k in 0 until 4) {
                val base = h + v * ((k - 1.5f) * 0.027f) + zz * 0.034f - fore * 0.01f
                val tip = base + (if (i == 0) fore * 0.055f else fore * 0.05f) + zz * 0.012f
                limb(out, base, tip, 0.0145f, dress.skin, Shaders.SKIN, 0.5f)
            }
            limb(out, h - fore * 0.01f + v * 0.045f, h + fore * 0.05f + v * 0.058f, 0.0155f, dress.skin, Shaders.SKIN, 0.5f)
        }
    }

    /** The banner on the archer's own tower: its colour, a gold rod and an arrow for a crest. */
    fun banner(out: MutableList<Draw>, mine: Boolean, cx: Float, top: Float, timeS: Float) {
        val length = min(top - 1.95f, 1.9f)
        if (length < 0.7f) return
        val dress = if (mine) MINE else OTHER
        val y = top - 0.72f
        val z = Scenery.TOWER_HALF_D + 0.24f
        val swing = V3(0.012f * wind + 0.02f * sin(timeS * 1.7f + cx), -1f, 0.05f + 0.03f * sin(timeS * 2.3f + cx)).unit()
        out += Draw(Scene3d.CYLINDER, Mat4.along(V3(cx - 0.52f, y, z), V3(cx + 0.52f, y, z), 0.028f), GOLD, Shaders.METAL, 0.3f)
        for (s in floatArrayOf(-0.53f, 0.53f)) ball(out, V3(cx + s, y, z), 0.05f, GOLD, Shaders.METAL, 0.3f)
        out += Draw(ids.banner, Scene3d.frame(V3(cx, y, z), V3(0.88f, 0f, 0f), swing * -length, V3(0f, 0f, 1f)), dress.accent, Shaders.CLOTH, 0.85f, cull = false)
        val mid = V3(cx, y, z + 0.07f) + swing * (length * 0.47f)
        val u = swing * -1f
        val x = V3(1f, 0f, 0f)
        val k = min(length / 1.6f, 1f)
        val front = V3(0f, 0f, 0.012f)
        out += Draw(Scene3d.BOX, Scene3d.frame(mid, x * (0.045f * k), u * (0.75f * k), front), GOLD, Shaders.METAL, 0.35f)
        for (s in floatArrayOf(-1f, 1f)) {
            val d = (x * s - u).unit()
            out += Draw(Scene3d.BOX, Scene3d.frame(mid + u * (0.3f * k) + d * (0.1f * k), d * (0.24f * k), d.cross(V3(0f, 0f, 1f)) * (0.05f * k), front), GOLD, Shaders.METAL, 0.35f)
            out += Draw(Scene3d.BOX, Scene3d.frame(mid - u * (0.28f * k) + d * (0.07f * k), d * (0.17f * k), d.cross(V3(0f, 0f, 1f)) * (0.045f * k), front), GOLD, Shaders.METAL, 0.35f)
        }
    }

    /** A flag at the back of the middle tower: it flies the way the wind of the rules blows, and higher the stronger it is. */
    fun windFlag(out: MutableList<Draw>, foot: V3, timeS: Float) {
        val tip = foot + V3(0f, 2.3f, 0f)
        out += Draw(Scene3d.CYLINDER, Mat4.along(foot, tip, 0.03f), SHAFT, Shaders.PLAIN, 0.6f)
        ball(out, tip, 0.06f, GOLD, Shaders.METAL, 0.3f)
        val strong = abs(wind) / 3.5f
        val droop = 1.45f - 1.35f * sqrt(strong.coerceIn(0f, 1f))
        var p = tip - V3(0f, 0.36f, 0f)
        for (k in 0 until 12) {
            val wave = (0.1f + 0.3f * strong) * sin(timeS * (3f + 5f * strong) - k * 0.8f) * (k + 1) / 12f
            val a = -droop + wave * 0.6f
            val step = V3((if (wind < 0f) -1f else 1f) * cos(a), sin(a), wave).unit() * 0.12f
            val q = p + step
            val shade = 1f + 0.25f * wave
            val color = if (k in 4..6) floatArrayOf(0.8f * shade, 0.6f * shade, 0.26f * shade) else floatArrayOf(0.78f * shade, 0.76f * shade, 0.7f * shade)
            out += Draw(Scene3d.BOX, Scene3d.frame((p + q) / 2f, step * 1.04f, V3(0f, 0.56f - 0.025f * k, 0f), V3(0f, 0f, 0.012f)), color, Shaders.CLOTH, 0.85f)
            p = q
        }
    }

    companion object {
        /** The plane the bow is drawn in. */
        const val BOW_Z = 0.25f

        private fun min(a: Float, b: Float) = if (a < b) a else b

        val MINE = Dress(
            top = floatArrayOf(0.24f, 0.86f, 0.16f), skin = floatArrayOf(0.88f, 0.61f, 0.44f), hair = floatArrayOf(0.17f, 0.12f, 0.11f),
            accent = floatArrayOf(0.16f, 0.7f, 0.16f),
        )
        val OTHER = Dress(
            top = floatArrayOf(0.94f, 0.2f, 0.17f), skin = floatArrayOf(0.82f, 0.55f, 0.39f), hair = floatArrayOf(0.44f, 0.22f, 0.11f),
            accent = floatArrayOf(0.86f, 0.15f, 0.14f),
        )
        private val WHITE = floatArrayOf(1f, 1f, 1f)
        private val GOLD = floatArrayOf(0.95f, 0.75f, 0.34f)
        private val TROUSERS = floatArrayOf(0.2f, 0.2f, 0.21f)
        private val WRAP = floatArrayOf(0.13f, 0.13f, 0.15f)
        private val EYE_WHITE = floatArrayOf(0.96f, 0.95f, 0.93f)
        private val IRIS = floatArrayOf(0.5f, 0.34f, 0.18f)
        private val PUPIL = floatArrayOf(0.08f, 0.06f, 0.06f)
        private val BOOT = floatArrayOf(0.4f, 0.25f, 0.16f)
        private val SOLE = floatArrayOf(0.16f, 0.13f, 0.11f)
        private val LEATHER = floatArrayOf(0.47f, 0.29f, 0.18f)
        private val LEATHER_LIGHT = floatArrayOf(0.62f, 0.41f, 0.26f)
        private val SHAFT = floatArrayOf(0.72f, 0.53f, 0.33f)
        private val FEATHER = floatArrayOf(0.66f, 0.62f, 0.58f)
        private val STEEL = floatArrayOf(0.74f, 0.78f, 0.84f)
        private val DARK_METAL = floatArrayOf(0.34f, 0.36f, 0.4f)
    }
}
