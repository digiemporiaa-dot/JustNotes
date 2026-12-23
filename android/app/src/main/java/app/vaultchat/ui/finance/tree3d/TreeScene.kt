package app.vaultchat.ui.finance.tree3d

import app.vaultchat.ui.game.arrow3d.Mat4
import app.vaultchat.ui.game.arrow3d.Mesh
import app.vaultchat.ui.game.arrow3d.MeshBuilder
import app.vaultchat.ui.game.arrow3d.Noise
import app.vaultchat.ui.game.arrow3d.V3
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** How the money tree stands, each 0..1 (D-39, owner 2026-12-23: a tree of coins, bigger and greener the more is saved). */
data class TreeLook(
    val size: Float,
    /** How many of its leaves it has. */
    val leaves: Float,
    /** How many gold coins hang in it. */
    val coins: Float,
    /** The heap at its foot: money put aside. */
    val heap: Float,
    /** Brown and losing leaves: more was spent than came in. */
    val dry: Float,
    /** The saving goal is reached. */
    val glow: Float,
) {
    companion object {
        /** The tree of a month, from its sums in paise. */
        fun of(income: Long, expense: Long, putAside: Long, goal: Long?): TreeLook {
            val heap = when {
                putAside <= 0 -> 0f
                income <= 0 -> 0.4f
                else -> (0.2f + 0.8f * putAside / (income * 0.3f)).coerceIn(0f, 1f)
            }
            if (income <= 0 && expense <= 0) return TreeLook(0.5f, 0.55f, 0f, heap, 0f, 0f)
            val saved = income - expense
            if (saved < 0) {
                val over = (-saved.toFloat() / max(income, expense)).coerceIn(0f, 1f)
                return TreeLook(0.85f, 0.42f - 0.28f * over, 0f, heap, 0.55f + 0.45f * over, 0f)
            }
            // Full at the goal or, without one, at three tenths of the income, as in the score.
            val share = (saved / (goal?.toFloat() ?: (income * 0.3f)).coerceAtLeast(1f)).coerceIn(0f, 1f)
            return TreeLook(0.62f + 0.38f * share, 0.5f + 0.5f * share, share, heap, 0f, if (goal != null && saved >= goal) 1f else 0f)
        }

        fun mix(a: TreeLook, b: TreeLook, k: Float): TreeLook {
            fun m(x: Float, y: Float) = x + (y - x) * k
            return TreeLook(m(a.size, b.size), m(a.leaves, b.leaves), m(a.coins, b.coins), m(a.heap, b.heap), m(a.dry, b.dry), m(a.glow, b.glow))
        }
    }
}

/** Coins on their way: into the tree with income, away with an expense, down to the heap when put aside. */
enum class CoinFlight { IN, OUT, ASIDE }

/** A [flight] that began [age] seconds ago. */
class Flying(val flight: CoinFlight, val age: Float)

/** One picture of the tree. */
internal class TreeFrame(
    val viewProj: FloatArray,
    val inverse: FloatArray,
    val eye: V3,
    val look: TreeLook,
    val island: FloatArray,
    val tree: FloatArray,
    /** Coins and leaves in the air, a model matrix each. */
    val coins: List<FloatArray>,
    val leaves: List<FloatArray>,
    /** 8 floats each: x, y, z, size, r, g, b, a. */
    val points: FloatArray,
    val pointCount: Int,
    val pointScale: Float,
)

/** The money tree on its small island, made in code. Leaves and coins are one mesh each; the shader says how many are out. */
internal class TreeScene {
    private val tips = ArrayList<V3>()
    private val hanging = ArrayList<V3>()

    val wood = wood()
    val island = island()
    val leaves = leaves()
    val hangingCoins = hangingCoins()
    val heap = heap()
    val grass = grass()
    val coin = MeshBuilder().also { disc(it, V3(0f, 0f, 0f), 1f, 0f, 30) }.build(false)
    val leaf = MeshBuilder().also { leaf(it, V3(0f, 0f, 0f), V3(1f, 0f, 0f), V3(0f, 1f, 0f), V3(0f, 0f, 1f), 0f) }.build(false)

    private var points = FloatArray(8 * 128)
    private var count = 0

    /** [covered] and [header] are the shares of the picture under the sheet and under the title. */
    fun frame(look: TreeLook, flying: List<Flying>, turn: Float, timeS: Float, width: Float, height: Float, covered: Float, header: Float): TreeFrame {
        count = 0
        val band = (1f - covered - header).coerceAtLeast(0.2f)
        // A small tree is looked at from a little nearer, but still looks small.
        val low = -0.55f
        val high = 3.9f + 2.35f * look.size
        val perPixel = max((high - low) / (band * height), 6.3f / width)
        val near = 1f
        val halfH = perPixel * height / 2f * near / FAR_AWAY
        val halfW = halfH * width / height
        val eye = V3(0.8f * sin(timeS * 0.13f), 5.6f + 0.2f * sin(timeS * 0.21f), FAR_AWAY)
        val view = Mat4.lookAt(eye, V3(0f, (low + high) / 2f, 0f), V3(0f, 1f, 0f))
        val shift = (0.5f - (covered + band / 2f)) * 2f * halfH
        val viewProj = Mat4.mul(Mat4.frustum(-halfW, halfW, -halfH + shift, halfH + shift, near, 60f), view)
        val island = Mat4.rotationY(turn + 0.16f * sin(timeS * 0.17f))
        val tree = Mat4.mul(island, Mat4.scale(look.size, look.size, look.size))
        val coins = ArrayList<FloatArray>()
        for (f in flying) fly(f, tree, island, look, coins)
        sparkle(look, tree, timeS)
        return TreeFrame(viewProj, Mat4.invert(viewProj), eye, look, island, tree, coins, falling(look, tree, timeS), points, count, near / (2f * halfH) * height)
    }

    private fun point(at: V3, size: Float, k: Float, r: Float = 1f, g: Float = 0.78f, b: Float = 0.34f) {
        if (k <= 0.01f) return
        if ((count + 1) * 8 > points.size) points = points.copyOf(points.size * 2)
        val i = count++ * 8
        points[i] = at.x; points[i + 1] = at.y; points[i + 2] = at.z; points[i + 3] = size
        points[i + 4] = r * k; points[i + 5] = g * k; points[i + 6] = b * k; points[i + 7] = 0f
    }

    private fun place(m: FloatArray, p: V3): V3 = Mat4.transform(m, p.x, p.y, p.z).let { V3(it[0], it[1], it[2]) }

    private fun fly(f: Flying, tree: FloatArray, island: FloatArray, look: TreeLook, out: MutableList<FloatArray>) {
        val n = if (f.flight == CoinFlight.IN) 24 else 15
        for (k in 0 until n) {
            val h0 = Noise.hash(k, 1, 911); val h1 = Noise.hash(k, 2, 911); val h2 = Noise.hash(k, 3, 911)
            val t = (f.age - k * 0.055f - 0.05f * h0) / when (f.flight) { CoinFlight.IN -> 1.05f; CoinFlight.OUT -> 1.7f; CoinFlight.ASIDE -> 1.35f }
            if (t <= 0f) continue
            val hung = place(tree, hanging[k * 7 % hanging.size])
            val at: V3
            var size = COIN
            when (f.flight) {
                CoinFlight.IN -> {
                    if (t in 1f..1.5f) point(hung, 0.9f, (1.5f - t) * 2f)
                    if (t >= 1f) continue
                    at = hung + V3((h1 - 0.5f) * 2.2f * (1f - t), 6.5f * (1f - t * t), 0.7f + (h2 - 0.3f) * (1f - t))
                }
                CoinFlight.OUT -> {
                    if (t >= 1f) continue
                    val side = if (h1 < 0.5f) -1f else 1f
                    at = hung + V3(side * (1.2f + 3.6f * h0) * t, 2.6f * t - 8.5f * t * t, 1.4f * t + 0.5f)
                    size *= min(1f, (1f - t) * 4f)
                }
                CoinFlight.ASIDE -> {
                    val land = place(island, HEAP + V3((h1 - 0.5f) * 0.9f, 0.12f + 0.62f * look.heap, (h2 - 0.5f) * 0.7f))
                    if (t >= 1.25f) continue
                    // Falls, then one small hop.
                    val fall = min(1f, t / 0.75f)
                    val hop = if (t > 0.75f) abs(sin((t - 0.75f) / 0.5f * PI.toFloat())) * 0.28f else 0f
                    at = V3(hung.x + (land.x - hung.x) * fall, hung.y + (land.y - hung.y) * fall * fall + hop, hung.z + (land.z - hung.z) * fall)
                    size *= min(1f, (1.25f - t) * 6f)
                }
            }
            val spin = f.age * (5f + 4f * h2) + k
            out += Mat4.mul(Mat4.mul(Mat4.translation(at.x, at.y, at.z), Mat4.mul(Mat4.rotationY(spin), Mat4.rotationX(0.5f * sin(spin * 0.6f + k)))), Mat4.scale(size, size, size))
        }
    }

    /** Glints among the coins, and golden dust rising when the goal is reached. */
    private fun sparkle(look: TreeLook, tree: FloatArray, timeS: Float) {
        for (k in 0 until 26) {
            val blink = max(0f, sin(timeS * (0.9f + 0.8f * Noise.hash(k, 4, 911)) + k * 2.1f)).pow(14)
            point(place(tree, hanging[k * 5 % hanging.size]) + V3(0f, 0f, 0.35f), 0.55f, blink * look.coins * 0.9f)
        }
        for (k in 0 until 44) {
            val h0 = Noise.hash(k, 5, 911); val h1 = Noise.hash(k, 6, 911)
            val p = (timeS * (0.05f + 0.05f * h0) + h1) % 1f
            val a = 6.283f * h0 + timeS * 0.12f
            val r = 1.2f + 1.7f * h1
            point(V3(cos(a) * r, 0.2f + 5.6f * p, sin(a) * r), 0.07f + 0.07f * h1, (0.16f * look.leaves * (1f - look.dry) + 0.95f * look.glow) * sin(p * PI.toFloat()))
        }
    }

    private fun falling(look: TreeLook, tree: FloatArray, timeS: Float): List<FloatArray> {
        if (look.dry < 0.1f) return emptyList()
        return List(16) { k ->
            val h0 = Noise.hash(k, 7, 911); val h1 = Noise.hash(k, 8, 911)
            val t = (timeS * (0.10f + 0.05f * h0) + h1) % 1f
            val from = place(tree, tips[k * 11 % tips.size])
            val s = 0.15f * look.dry * min(1f, min(t * 12f, (1f - t) * 12f))
            val swing = timeS * (1.3f + h0) + k * 2f
            Mat4.mul(
                Mat4.mul(Mat4.translation(from.x + 0.45f * sin(swing) + 0.9f * t, from.y * (1f - t) + 0.06f, from.z + 0.3f * cos(swing * 0.8f)), Mat4.mul(Mat4.rotationY(swing), Mat4.rotationX(1.1f * sin(swing * 1.3f)))),
                Mat4.scale(s, s, s),
            )
        }
    }

    // ---- The shapes ------------------------------------------------------------------------------------------------

    private fun wood(): Mesh {
        val b = MeshBuilder()
        branch(b, V3(0f, -0.1f, 0f), V3(0.10f, 1f, 0.02f).unit(), 1.55f, 0.36f, 0, 1)
        return b.build()
    }

    private fun branch(b: MeshBuilder, from: V3, dir: V3, length: Float, radius: Float, depth: Int, seed: Int) {
        val steps = if (depth == 0) 9 else 5
        val sides = if (depth < 2) 12 else 6
        var at = from
        var d = dir
        var ring = -1
        var thick = radius
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            // The foot of the trunk spreads into the ground.
            thick = radius * (1f - 0.38f * t) * (if (depth == 0) 1f + 0.95f * (1f - t).pow(7) else 1f)
            val side = d.cross(if (abs(d.y) > 0.95f) V3(1f, 0f, 0f) else V3(0f, 1f, 0f)).unit()
            val up = side.cross(d).unit()
            val first = b.count
            for (j in 0..sides) {
                val a = 2f * PI.toFloat() * j / sides
                val bark = 1f + (if (depth == 0) 0.13f else 0.05f) * sin(a * 5f + t * 3f + seed) * (1.2f - t)
                val n = side * cos(a) + up * sin(a)
                val p = at + n * (thick * bark)
                val shade = 0.75f + 0.5f * Noise.hash(j % sides, i + depth * 7, 921)
                b.vertex(p.x, p.y, p.z, n.x, n.y, n.z, 0.17f * shade, 0.098f * shade, 0.055f * shade, 0f)
            }
            if (ring >= 0) for (j in 0 until sides) b.quad(ring + j, ring + j + 1, first + j + 1, first + j)
            ring = first
            if (i < steps) {
                at += d * (length / steps)
                val bend = 0.20f
                d = (d + V3((Noise.hash(seed, i, 923) - 0.5f) * bend, (if (depth == 0) 0f else 0.05f), (Noise.hash(seed, i, 925) - 0.5f) * bend)).unit()
            }
        }
        if (depth == 4) {
            tips += at
            return
        }
        if (depth >= 2) tips += at
        val children = if (depth == 0) 5 else 3
        for (c in 0 until children) {
            val a = 6.283f * (c + 0.55f * Noise.hash(seed, c, 927)) / children + seed * 1.3f
            val open = if (depth == 0) 0.75f + 0.3f * Noise.hash(seed, c, 929) else 0.55f + 0.35f * Noise.hash(seed, c, 929)
            val side = d.cross(if (abs(d.y) > 0.9f) V3(1f, 0f, 0f) else V3(0f, 1f, 0f)).unit()
            val out = side * cos(a) + side.cross(d).unit() * sin(a)
            val to = (d * cos(open) + out * sin(open) + V3(0f, if (depth == 0) 0.10f else 0.32f, 0f)).unit()
            branch(b, at - d * (thick * 0.4f), to, length * (if (depth == 0) 0.74f else 0.72f), thick * 0.74f, depth + 1, seed * 5 + c + 3)
        }
        // One goes on upwards, so the crown is round.
        if (depth == 0) branch(b, at - d * (thick * 0.4f), V3(-0.12f, 1f, 0.05f).unit(), length * 0.8f, thick * 0.8f, 1, 97)
    }

    /**
     * A leaf at [at], growing along [along]. In the leaf and coin meshes the normal holds the corner's way from the middle, so the
     * shader can turn and shrink each on its own; the colour holds the real normal, and aux when it comes out.
     */
    private fun leaf(b: MeshBuilder, at: V3, wide: V3, along: V3, n: V3, whenOut: Float) {
        fun corner(p: V3, m: V3) = b.vertex(at.x, at.y, at.z, p.x, p.y, p.z, m.x, m.y, m.z, whenOut)
        fun side(s: Float) = listOf(-0.62f to 0.36f, -0.05f to 0.56f, 0.55f to 0.36f).map { (up, out) ->
            corner(wide * (out * s) + along * up + n * 0.14f, (n + wide * (0.45f * s)).unit())
        }
        val foot = corner(along * -1f, n)
        val rib = corner(along * 0.05f, n)
        val end = corner(along * 1.05f + n * -0.12f, n)
        for (rim in listOf(listOf(foot) + side(1f) + end, listOf(end) + side(-1f).reversed() + foot)) for (i in 0 until rim.size - 1) b.tri(rib, rim[i], rim[i + 1])
    }

    private fun leaves(): Mesh {
        val b = MeshBuilder()
        tips.forEachIndexed { t, tip ->
            val some = 26
            for (k in 0 until some) {
                val i = t * some + k
                val a = 6.283f * Noise.hash(i, 1, 931)
                val y = Noise.hash(i, 2, 931) * 2f - 1f
                val r = 0.50f * Noise.hash(i, 3, 931).pow(0.4f)
                val flat = sqrt(1f - y * y)
                val off = V3(cos(a) * flat, y * 0.8f, sin(a) * flat)
                val at = tip + off * r
                // Lit like a round crown made of round tufts.
                val n = ((at - CROWN).unit() * 0.75f + off * 0.55f + V3(0f, 0.15f, 0f)).unit()
                val face = (n + V3(Noise.hash(i, 4, 931) - 0.5f, Noise.hash(i, 5, 931) - 0.5f, Noise.hash(i, 6, 931) - 0.5f) * 1.5f).unit()
                val wide = face.cross(V3(sin(i * 1.7f), 0.3f, cos(i * 1.7f))).unit()
                val along = wide.cross(face).unit()
                val size = 0.105f + 0.055f * Noise.hash(i, 7, 931)
                // Whole twigs go bare first, then single leaves.
                leaf(b, at, wide * size, along * size, n, 0.02f + 0.93f * (0.55f * Noise.hash(t, 8, 931) + 0.45f * Noise.hash(i, 9, 931)))
            }
        }
        return b.build(false)
    }

    /** A coin with a raised rim around [at], [r] in radius, facing +z; it comes out at [whenOut]. */
    private fun disc(b: MeshBuilder, at: V3, r: Float, whenOut: Float, sides: Int) {
        val thick = r * 0.11f
        fun v(x: Float, y: Float, z: Float, n: V3) = b.vertex(at.x, at.y, at.z, x, y, z, n.x, n.y, n.z, whenOut)
        for (s in intArrayOf(1, -1)) {
            val n = V3(0f, 0f, s.toFloat())
            val mid = v(0f, 0f, thick * s, n)
            val ring = List(sides + 1) { j -> (2f * PI.toFloat() * j / sides).let { v(cos(it) * r, sin(it) * r, thick * s, n) } }
            for (j in 0 until sides) if (s > 0) b.tri(mid, ring[j], ring[j + 1]) else b.tri(mid, ring[j + 1], ring[j])
        }
        for (j in 0 until sides) {
            val a0 = 2f * PI.toFloat() * j / sides; val a1 = 2f * PI.toFloat() * (j + 1) / sides
            val n0 = V3(cos(a0), sin(a0), 0f); val n1 = V3(cos(a1), sin(a1), 0f)
            b.quad(v(n0.x * r, n0.y * r, -thick, n0), v(n1.x * r, n1.y * r, -thick, n1), v(n1.x * r, n1.y * r, thick, n1), v(n0.x * r, n0.y * r, thick, n0))
        }
    }

    private fun hangingCoins(): Mesh {
        val b = MeshBuilder()
        val outer = tips.filter { (it - CROWN).length() > 1.25f }
        var i = 0
        while (hanging.size < 120 && i < 4000) {
            i++
            val tip = outer[(Noise.hash(i, 1, 941) * outer.size).toInt().coerceAtMost(outer.size - 1)]
            val at = tip + (tip - CROWN).unit() * 0.36f + V3(Noise.hash(i, 2, 941) - 0.5f, Noise.hash(i, 3, 941) - 0.9f, Noise.hash(i, 4, 941) - 0.5f) * 0.45f
            if (at.y < 1.75f || hanging.any { (it - at).length() < 0.46f }) continue
            hanging += at
            disc(b, at, COIN * (0.85f + 0.3f * Noise.hash(i, 5, 941)), 0.03f + 0.92f * Noise.hash(i, 6, 941), 20)
        }
        return b.build(false)
    }

    /** Coins thrown on a pile; the lower ones come out first. */
    private fun heap(): Mesh {
        val b = MeshBuilder()
        for (i in 0 until 190) {
            val up = (i / 190f).pow(0.8f)
            val a = 6.283f * Noise.hash(i, 1, 951)
            val r = (1f - up * 0.9f) * 0.92f * sqrt(Noise.hash(i, 2, 951))
            disc(b, HEAP + V3(cos(a) * r, 0.03f + up * 0.62f * (1f - 0.35f * r), sin(a) * r * 0.8f), COIN, up * 0.95f, 16)
        }
        return b.build(false)
    }

    private fun island(): Mesh {
        val b = MeshBuilder()
        val sides = 96
        val rings = 26
        for (r in 0..rings) for (s in 0..sides) {
            val a = 2f * PI.toFloat() * s / sides
            val x = cos(a) * EDGE * r / rings
            val z = sin(a) * EDGE * r / rings
            val rim = rimAt(a)
            b.vertex(x * rim, groundAt(x, z), z * rim, 0f, 1f, 0f, 0f, 0f, 0f, 0f)
        }
        val w = sides + 1
        for (r in 0 until rings) for (s in 0 until sides) (r * w + s).let { b.quad(it, it + 1, it + w + 1, it + w) }
        b.smoothNormals { V3(0f, 1f, 0f) }
        // Rock hanging under it.
        val from = b.count
        val down = 14
        for (r in 0..down) for (s in 0..sides) {
            val a = 2f * PI.toFloat() * s / sides
            val t = r / down.toFloat()
            val rough = 1f + 0.34f * (Noise.fbm(cos(a) * 2.2f + 7f, sin(a) * 2.2f + t * 2.6f, 961) - 0.5f) * min(1f, t * 5f)
            val m = EDGE * rimAt(a) * (1f - t).pow(0.62f) * rough
            b.vertex(cos(a) * m, groundAt(cos(a) * EDGE, sin(a) * EDGE) - 2.5f * t, sin(a) * m, cos(a), 0f, sin(a), 0f, 0f, 0f, 1f)
        }
        for (r in 0 until down) for (s in 0 until sides) (from + r * w + s).let { b.quad(it, it + 1, it + w + 1, it + w) }
        b.smoothNormals(from) { V3(it.x, -0.3f, it.z) }
        return b.build()
    }

    private fun grass(): Mesh {
        val b = MeshBuilder()
        for (i in 0 until 6500) {
            val a = 6.283f * Noise.hash(i, 1, 971)
            val m = sqrt(Noise.hash(i, 2, 971)) * 0.985f
            val x = cos(a) * EDGE * m; val z = sin(a) * EDGE * m
            if (x * x + z * z < 0.16f) continue
            val y = groundAt(x, z)
            val rim = rimAt(a)
            val tall = 0.10f + 0.15f * Noise.hash(i, 3, 971)
            val yaw = 6.283f * Noise.hash(i, 4, 971)
            val dx = cos(yaw) * 0.014f; val dz = sin(yaw) * 0.014f
            val lean = tall * 0.8f * (Noise.hash(i, 5, 971) - 0.5f)
            val dry = Noise.hash(i, 6, 971)
            val r = 0.05f + 0.07f * dry; val g = 0.16f + 0.05f * dry; val bl = 0.03f
            val px = x * rim; val pz = z * rim
            val v0 = b.vertex(px - dx, y - 0.02f, pz - dz, 0f, 1f, 0.2f, r * 0.4f, g * 0.4f, bl * 0.4f, 0f)
            val v1 = b.vertex(px + dx, y - 0.02f, pz + dz, 0f, 1f, 0.2f, r * 0.4f, g * 0.4f, bl * 0.4f, 0f)
            val v2 = b.vertex(px + lean, y + tall, pz + lean * 0.4f, 0f, 1f, 0.2f, r * 1.3f, g * 1.3f, bl, 1f)
            b.tri(v0, v1, v2)
        }
        return b.build()
    }

    companion object {
        const val COIN = 0.20f
        const val EDGE = 2.75f
        private const val FAR_AWAY = 22f
        private val CROWN = V3(0.1f, 3.6f, 0f)
        private val HEAP = V3(-1.35f, 0.13f, 1.25f)

        private fun rimAt(a: Float) = 1f + 0.10f * sin(a * 3f + 1f) + 0.05f * sin(a * 7f)

        private fun groundAt(x: Float, z: Float): Float {
            val r = sqrt(x * x + z * z) / EDGE
            return 0.16f * (1f - r * r) + 0.12f * (Noise.fbm(x * 0.9f + 4f, z * 0.9f, 963) - 0.5f) - 0.14f * Noise.smooth(0.85f, 1f, r)
        }
    }
}
