package app.vaultchat.ui.wellness.body3d

import app.vaultchat.ui.game.arrow3d.Mesh
import app.vaultchat.ui.game.arrow3d.MeshBuilder
import app.vaultchat.ui.game.arrow3d.V3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** How far a point is from a shape's surface: negative inside. */
internal fun interface Field3 {
    fun at(x: Float, y: Float, z: Float): Float
}

/**
 * The human figure of the water and medicine screens (D-37, owner 2026-12-22): a plain mannequin 1.8 m tall, its feet at
 * y = 0, facing +z, melted together from rounded limbs. Made in code (no model files); every shape here is original.
 */
internal object BodyShape {
    const val HEIGHT = 1.79f

    /** Where what is swallowed travels: the lips, the throat, down the food pipe, into the stomach. */
    val SWALLOW = listOf(V3(0f, 1.612f, 0.135f), V3(0f, 1.607f, 0.07f), V3(0f, 1.565f, 0.022f), V3(0f, 1.45f, 0.0f), V3(0.004f, 1.32f, 0.0f), V3(0.022f, 1.22f, 0.012f), V3(0.045f, 1.165f, 0.022f))
    val STOMACH = V3(0.045f, 1.15f, 0.022f)
    val HEART = V3(0.022f, 1.335f, 0.03f)

    private fun smin(a: Float, b: Float, k: Float): Float {
        val h = max(k - abs(a - b), 0f) / k
        return min(a, b) - h * h * k * 0.25f
    }

    /** A limb from a to b, [ra] thick at a and [rb] at b. */
    private fun limb(x: Float, y: Float, z: Float, ax: Float, ay: Float, az: Float, ra: Float, bx: Float, by: Float, bz: Float, rb: Float): Float {
        val dx = bx - ax; val dy = by - ay; val dz = bz - az
        val px = x - ax; val py = y - ay; val pz = z - az
        val t = ((px * dx + py * dy + pz * dz) / (dx * dx + dy * dy + dz * dz)).coerceIn(0f, 1f)
        val ex = px - dx * t; val ey = py - dy * t; val ez = pz - dz * t
        return sqrt(ex * ex + ey * ey + ez * ez) - (ra + (rb - ra) * t)
    }

    private fun egg(x: Float, y: Float, z: Float, cx: Float, cy: Float, cz: Float, rx: Float, ry: Float, rz: Float): Float {
        val a = (x - cx) / rx; val b = (y - cy) / ry; val c = (z - cz) / rz
        val k0 = sqrt(a * a + b * b + c * c)
        val a2 = a / rx; val b2 = b / ry; val c2 = c / rz
        val k1 = sqrt(a2 * a2 + b2 * b2 + c2 * c2)
        return if (k1 < 1e-6f) -min(rx, min(ry, rz)) else k0 * (k0 - 1f) / k1
    }

    /** The whole figure. It is the same left and right. */
    fun body(sx: Float, y: Float, z: Float): Float {
        val x = abs(sx)
        // Trunk.
        var d = egg(x, y, z, 0f, 1.305f, 0.002f, 0.158f, 0.185f, 0.104f)
        d = smin(d, limb(x, y, z, 0f, 1.435f, -0.014f, 0.062f, 0.162f, 1.418f, -0.012f, 0.056f), 0.07f)
        d = smin(d, egg(x, y, z, 0.066f, 1.335f, 0.06f, 0.078f, 0.06f, 0.044f), 0.05f)
        d = smin(d, egg(x, y, z, 0f, 1.11f, 0f, 0.128f, 0.17f, 0.088f), 0.08f)
        d = smin(d, egg(x, y, z, 0f, 0.955f, -0.004f, 0.15f, 0.115f, 0.1f), 0.08f)
        d = smin(d, egg(x, y, z, 0.066f, 0.915f, -0.045f, 0.078f, 0.088f, 0.075f), 0.05f)
        // Neck and head.
        d = smin(d, limb(x, y, z, 0f, 1.45f, -0.018f, 0.06f, 0f, 1.585f, 0.0f, 0.05f), 0.05f)
        var h = egg(x, y, z, 0f, 1.68f, -0.004f, 0.076f, 0.106f, 0.094f)
        h = smin(h, egg(x, y, z, 0f, 1.617f, 0.03f, 0.052f, 0.052f, 0.058f), 0.045f)
        h = smin(h, limb(x, y, z, 0f, 1.69f, 0.082f, 0.007f, 0f, 1.652f, 0.095f, 0.0125f), 0.035f)
        h = smin(h, egg(x, y, z, 0.079f, 1.665f, -0.008f, 0.01f, 0.03f, 0.018f), 0.012f)
        d = smin(d, h, 0.03f)
        // Leg.
        var l = limb(x, y, z, 0.084f, 0.89f, 0.002f, 0.086f, 0.098f, 0.5f, 0.008f, 0.053f)
        l = smin(l, limb(x, y, z, 0.098f, 0.5f, 0.006f, 0.052f, 0.104f, 0.1f, -0.018f, 0.034f), 0.03f)
        l = smin(l, egg(x, y, z, 0.101f, 0.36f, -0.024f, 0.05f, 0.115f, 0.05f), 0.04f)
        l = smin(l, limb(x, y, z, 0.106f, 0.043f, -0.036f, 0.037f, 0.117f, 0.02f, 0.13f, 0.018f), 0.05f)
        l = smin(l, limb(x, y, z, 0.106f, 0.034f, 0.0f, 0.03f, 0.134f, 0.018f, 0.108f, 0.017f), 0.03f)
        d = smin(d, l, 0.045f)
        // Arm, hanging a little away from the side.
        var a = limb(x, y, z, 0.196f, 1.4f, -0.012f, 0.054f, 0.254f, 1.13f, -0.024f, 0.037f)
        a = smin(a, egg(x, y, z, 0.226f, 1.27f, -0.008f, 0.046f, 0.1f, 0.048f), 0.03f)
        a = smin(a, limb(x, y, z, 0.254f, 1.13f, -0.024f, 0.037f, 0.302f, 0.885f, 0.022f, 0.024f), 0.03f)
        a = smin(a, egg(x, y, z, 0.268f, 1.06f, -0.01f, 0.038f, 0.085f, 0.038f), 0.03f)
        a = smin(a, egg(x, y, z, 0.312f, 0.825f, 0.03f, 0.018f, 0.046f, 0.036f), 0.025f)
        for (f in 0 until 4) {
            val fz = 0.006f + f * 0.0175f
            val len = if (f == 0) 0.062f else if (f == 3) 0.07f else 0.082f
            a = smin(a, limb(x, y, z, 0.315f, 0.793f, fz + 0.004f, 0.0095f, 0.322f, 0.793f - len, fz + 0.008f, 0.0075f), 0.006f)
        }
        a = smin(a, limb(x, y, z, 0.306f, 0.845f, 0.055f, 0.011f, 0.3f, 0.785f, 0.083f, 0.0085f), 0.014f)
        return smin(d, a, 0.04f)
    }

    fun stomach(x: Float, y: Float, z: Float): Float {
        var d = limb(x, y, z, 0.05f, 1.2f, 0.01f, 0.03f, 0.058f, 1.15f, 0.018f, 0.036f)
        d = smin(d, limb(x, y, z, 0.056f, 1.14f, 0.02f, 0.033f, 0.0f, 1.105f, 0.03f, 0.019f), 0.03f)
        return smin(d, limb(x, y, z, 0.0f, 1.105f, 0.03f, 0.016f, -0.03f, 1.115f, 0.026f, 0.011f), 0.02f)
    }

    fun lungs(sx: Float, y: Float, z: Float): Float {
        val x = abs(sx)
        val d = smin(egg(x, y, z, 0.074f, 1.3f, -0.012f, 0.05f, 0.1f, 0.062f), egg(x, y, z, 0.058f, 1.37f, -0.016f, 0.034f, 0.06f, 0.042f), 0.05f)
        // Hollowed where the heart lies.
        return max(d, 0.034f - sqrt((sx - HEART.x) * (sx - HEART.x) + (y - HEART.y + 0.012f) * (y - HEART.y + 0.012f) + (z - HEART.z) * (z - HEART.z)))
    }

    fun heart(x: Float, y: Float, z: Float): Float {
        var d = limb(x, y, z, 0.012f, 1.345f, 0.03f, 0.025f, 0.04f, 1.305f, 0.042f, 0.013f)
        d = smin(d, egg(x, y, z, 0.034f, 1.35f, 0.026f, 0.02f, 0.02f, 0.02f), 0.015f)
        return smin(d, limb(x, y, z, 0.014f, 1.36f, 0.026f, 0.01f, 0.006f, 1.392f, 0.016f, 0.008f), 0.012f)
    }

    fun brain(sx: Float, y: Float, z: Float): Float {
        val x = abs(sx)
        val fold = 0.0022f * sin(x * 210f + 2f * sin(z * 120f)) * sin(y * 190f + z * 90f)
        val d = egg(x, y, z, 0.027f, 1.71f, -0.006f, 0.032f, 0.047f, 0.068f)
        return smin(d, egg(x, y, z, 0f, 1.664f, -0.042f, 0.034f, 0.022f, 0.026f), 0.01f) + fold
    }

    fun liver(x: Float, y: Float, z: Float): Float =
        smin(egg(x, y, z, -0.056f, 1.185f, 0.012f, 0.058f, 0.04f, 0.05f), egg(x, y, z, 0.0f, 1.2f, 0.022f, 0.045f, 0.022f, 0.034f), 0.04f)
}

/** Turns a [Field3] into a smooth mesh ("surface nets": one vertex in every cell the surface crosses). */
internal object SurfaceNets {
    fun mesh(lo: V3, hi: V3, cell: Float, field: Field3): Mesh {
        val nx = ceil((hi.x - lo.x) / cell).toInt() + 1
        val ny = ceil((hi.y - lo.y) / cell).toInt() + 1
        val nz = ceil((hi.z - lo.z) / cell).toInt() + 1
        val v = FloatArray(nx * ny * nz)
        fun at(i: Int, j: Int, k: Int) = (j * nz + k) * nx + i
        for (j in 0 until ny) for (k in 0 until nz) {
            var i = 0
            while (i < nx) {
                val d = field.at(lo.x + i * cell, lo.y + j * cell, lo.z + k * cell)
                v[at(i, j, k)] = d
                // Far from the surface the next few points cannot reach it: skip them.
                val skip = ((abs(d) / cell - 2f) * 0.7f).toInt().coerceIn(0, nx - 1 - i)
                for (s in 1..skip) v[at(i + s, j, k)] = d
                i += skip + 1
            }
        }
        val b = MeshBuilder()
        val ids = IntArray(v.size) { -1 }
        val e = cell * 0.5f
        for (j in 0 until ny - 1) for (k in 0 until nz - 1) for (i in 0 until nx - 1) {
            var mask = 0
            for (c in 0 until 8) if (v[at(i + (c and 1), j + (c shr 1 and 1), k + (c shr 2 and 1))] < 0f) mask = mask or (1 shl c)
            if (mask == 0 || mask == 255) continue
            var x = 0f; var y = 0f; var z = 0f; var n = 0
            for (c in 0 until 8) for (axis in 0 until 3) {
                val o = c or (1 shl axis)
                if (o == c || (mask shr c and 1) == (mask shr o and 1)) continue
                val va = v[at(i + (c and 1), j + (c shr 1 and 1), k + (c shr 2 and 1))]
                val vb = v[at(i + (o and 1), j + (o shr 1 and 1), k + (o shr 2 and 1))]
                val t = (va / (va - vb)).coerceIn(0f, 1f)
                x += (c and 1) + if (axis == 0) t else 0f
                y += (c shr 1 and 1) + if (axis == 1) t else 0f
                z += (c shr 2 and 1) + if (axis == 2) t else 0f
                n++
            }
            val px = lo.x + (i + x / n) * cell
            val py = lo.y + (j + y / n) * cell
            val pz = lo.z + (k + z / n) * cell
            val g = V3(
                field.at(px + e, py, pz) - field.at(px - e, py, pz),
                field.at(px, py + e, pz) - field.at(px, py - e, pz),
                field.at(px, py, pz + e) - field.at(px, py, pz - e),
            ).unit()
            ids[at(i, j, k)] = b.vertex(px, py, pz, g.x, g.y, g.z)
        }
        for (j in 1 until ny - 1) for (k in 1 until nz - 1) for (i in 1 until nx - 1) {
            val inside = v[at(i, j, k)] < 0f
            if (inside != (v[at(i + 1, j, k)] < 0f)) quad(b, ids[at(i, j - 1, k - 1)], ids[at(i, j, k - 1)], ids[at(i, j, k)], ids[at(i, j - 1, k)])
            if (inside != (v[at(i, j + 1, k)] < 0f)) quad(b, ids[at(i - 1, j, k - 1)], ids[at(i, j, k - 1)], ids[at(i, j, k)], ids[at(i - 1, j, k)])
            if (inside != (v[at(i, j, k + 1)] < 0f)) quad(b, ids[at(i - 1, j - 1, k)], ids[at(i, j - 1, k)], ids[at(i, j, k)], ids[at(i - 1, j, k)])
        }
        return b.build()
    }

    private fun quad(m: MeshBuilder, a: Int, b: Int, c: Int, d: Int) {
        if (a >= 0 && b >= 0 && c >= 0 && d >= 0) m.quad(a, b, c, d)
    }
}

/** Tubes through the body and the small things around it. */
internal object BodyParts {
    /** A smooth line through [points] (Catmull–Rom), [per] pieces between each two. */
    fun curve(points: List<V3>, per: Int): List<V3> {
        val out = ArrayList<V3>()
        for (i in 0 until points.size - 1) {
            val p0 = points[max(0, i - 1)]; val p1 = points[i]; val p2 = points[i + 1]; val p3 = points[min(points.size - 1, i + 2)]
            for (s in 0 until per) {
                val t = s.toFloat() / per
                val t2 = t * t; val t3 = t2 * t
                out += (p1 * 2f + (p2 - p0) * t + (p0 * 2f - p1 * 5f + p2 * 4f - p3) * t2 + (p1 * 3f - p0 - p2 * 3f + p3) * t3) * 0.5f
            }
        }
        out += points.last()
        return out
    }

    /** A tube along [line]; the vertices' aux is the way travelled along it in metres, from [start]. */
    fun tube(m: MeshBuilder, line: List<V3>, r0: Float, r1: Float, sides: Int, start: Float): Float {
        var travelled = start
        val first = m.count
        var u = V3(0f, 0f, 1f)
        for (i in line.indices) {
            val dir = (line[min(i + 1, line.size - 1)] - line[max(i - 1, 0)]).unit()
            u = (u - dir * u.dot(dir)).let { if (it.length() < 1e-3f) V3(1f, 0f, 0f) else it }.unit()
            val w = dir.cross(u)
            if (i > 0) travelled += (line[i] - line[i - 1]).length()
            val r = r0 + (r1 - r0) * i / (line.size - 1)
            for (s in 0 until sides) {
                val a = 2f * PI.toFloat() * s / sides
                val n = u * cos(a) + w * sin(a)
                val p = line[i] + n * r
                m.vertex(p.x, p.y, p.z, n.x, n.y, n.z, aux = travelled)
            }
        }
        for (i in 0 until line.size - 1) for (s in 0 until sides) {
            val a = first + i * sides + s
            val b = first + i * sides + (s + 1) % sides
            m.quad(a, b, b + sides, a + sides)
        }
        return travelled
    }

    /** The main vessels, from the heart to the head, hands and feet. */
    fun vessels(): Mesh {
        val m = MeshBuilder()
        val h = BodyShape.HEART
        for (side in floatArrayOf(-1f, 1f)) {
            fun p(x: Float, y: Float, z: Float) = V3(x * side, y, z)
            tube(m, curve(listOf(h, V3(0.008f * side, 1.42f, 0.0f), p(0.03f, 1.5f, 0.008f), p(0.034f, 1.6f, 0.0f), p(0.05f, 1.69f, 0.01f), p(0.03f, 1.755f, 0.01f)), 6), 0.0062f, 0.0028f, 6, 0f)
            val arm = listOf(h, V3(0.008f * side, 1.405f, 0.0f), p(0.09f, 1.43f, -0.006f), p(0.196f, 1.4f, -0.006f), p(0.232f, 1.25f, -0.006f), p(0.256f, 1.12f, -0.006f), p(0.282f, 0.99f, 0.006f), p(0.304f, 0.88f, 0.026f), p(0.314f, 0.81f, 0.032f))
            val end = tube(m, curve(arm, 6), 0.0066f, 0.003f, 6, 0f)
            for (f in 0 until 4) tube(m, curve(listOf(p(0.314f, 0.81f, 0.032f), p(0.317f, 0.77f, 0.012f + f * 0.0175f), p(0.321f, 0.735f, 0.014f + f * 0.0175f)), 4), 0.0024f, 0.0016f, 5, end)
            val leg = listOf(h, V3(0.004f * side, 1.24f, -0.03f), V3(0.004f * side, 1.06f, -0.03f), p(0.03f, 0.98f, -0.012f), p(0.08f, 0.88f, 0.012f), p(0.092f, 0.68f, 0.008f), p(0.098f, 0.5f, -0.006f), p(0.1f, 0.33f, -0.012f), p(0.105f, 0.11f, -0.016f), p(0.112f, 0.045f, 0.03f), p(0.12f, 0.03f, 0.1f))
            tube(m, curve(leg, 6), 0.0078f, 0.003f, 6, 0f)
            tube(m, curve(listOf(p(0.012f, 1.38f, 0.0f), p(0.05f, 1.36f, -0.01f), p(0.09f, 1.29f, -0.012f), p(0.1f, 1.23f, -0.012f)), 5), 0.0042f, 0.0022f, 5, 0.06f)
            tube(m, curve(listOf(V3(0.004f * side, 1.14f, -0.03f), p(0.05f, 1.12f, -0.02f), p(0.08f, 1.06f, 0.0f)), 5), 0.004f, 0.002f, 5, 0.24f)
        }
        return m.build()
    }

    fun foodPipe(): Mesh = MeshBuilder().also { tube(it, curve(BodyShape.SWALLOW.drop(1), 8), 0.0085f, 0.0105f, 10, 0f) }.build()

    /** A drinking glass, 1 high, its mouth 0.36 and its foot 0.27 wide (half), standing on y = 0. Aux 1 inside. */
    fun tumbler(): Mesh {
        val m = MeshBuilder()
        // Outline from the middle of the foot, up the outside, over the rim and down the inside.
        val line = listOf(0f to 0f, 0.27f to 0f, 0.36f to 1f, 0.345f to 1.012f, 0.33f to 1f, 0.247f to 0.09f, 0f to 0.09f)
        lathe(m, line, 28) { if (it >= 4) 1f else 0f }
        return m.build()
    }

    /** Half a capsule: a tube closed by a ball, from y = 0 up to 1 (radius 0.5). */
    fun halfPill(): Mesh {
        val m = MeshBuilder()
        val line = ArrayList<Pair<Float, Float>>()
        line += 0.5f to 0f
        line += 0.5f to 0.5f
        for (i in 1..8) (i * PI.toFloat() / 16f).let { line += 0.5f * cos(it) to 0.5f + 0.5f * sin(it) }
        lathe(m, line, 24) { 0f }
        return m.build()
    }

    /** Turns [line] (radius to height) round the y axis; sharp edges where it bends hard. */
    private fun lathe(m: MeshBuilder, line: List<Pair<Float, Float>>, sides: Int, aux: (Int) -> Float) {
        for (i in 0 until line.size - 1) {
            val (r0, y0) = line[i]; val (r1, y1) = line[i + 1]
            val l = sqrt((r1 - r0) * (r1 - r0) + (y1 - y0) * (y1 - y0))
            val nr = (y1 - y0) / l; val ny = -(r1 - r0) / l
            // Smooth where the neighbour piece bends only a little (the ball of the pill).
            fun normalAt(j: Int): Pair<Float, Float> {
                if (j <= 0 || j >= line.size - 1) return nr to ny
                val (a, b) = line[j - 1]; val (c, d) = line[j + 1]
                val q = sqrt((c - a) * (c - a) + (d - b) * (d - b))
                val sr = (d - b) / q; val sy = -(c - a) / q
                return if (sr * nr + sy * ny > 0.94f) sr to sy else nr to ny
            }
            val (na, nb) = normalAt(i); val (nc, nd) = normalAt(i + 1)
            val first = m.count
            for (s in 0..sides) {
                val a = 2f * PI.toFloat() * s / sides
                val c = cos(a); val q = sin(a)
                m.vertex(r0 * c, y0, r0 * q, na * c, nb, na * q, aux = aux(i))
                m.vertex(r1 * c, y1, r1 * q, nc * c, nd, nc * q, aux = aux(i))
            }
            for (s in 0 until sides) (first + s * 2).let { m.quad(it, it + 1, it + 3, it + 2) }
        }
    }
}
