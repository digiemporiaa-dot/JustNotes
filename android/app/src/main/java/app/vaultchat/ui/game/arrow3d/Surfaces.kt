package app.vaultchat.ui.game.arrow3d

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The surface pictures of the 3D games (owner 2026-12-27: "normal maps … procedural noise, roughness map, ambient
 * occlusion"): one square tile each of castle stone, earth, rock and planks. They are worked out from noise when a game
 * is opened (no image files). Four bytes a pixel: the normal's lean along the tile's x and y (128: none), the roughness,
 * and how open the spot is to the light (ambient occlusion: joints and cracks are dark).
 */
object Surfaces {
    /** Pixels along a side of a tile. */
    const val SIZE = 512

    // The tiles, by layer; each repeats without a seam. Their sizes in metres are in [Shaders].
    const val STONE = 0
    const val EARTH = 1
    const val ROCK = 2
    const val PLANKS = 3
    const val LAYERS = 4

    /** Every tile one after the other, made once for both games. */
    val maps: ByteArray by lazy {
        val out = ByteArray(SIZE * SIZE * 4 * LAYERS)
        val threads = (0 until LAYERS).map { layer -> Thread { tile(layer, out) }.apply { start() } }
        threads.forEach { it.join() }
        out
    }

    /** Noise that repeats every [px] steps across and [py] steps up. */
    internal fun around(x: Float, y: Float, px: Int, py: Int, seed: Int): Float {
        val xf = floor(x)
        val yf = floor(y)
        val fx = x - xf
        val fy = y - yf
        val x0 = Math.floorMod(xf.toInt(), px)
        val y0 = Math.floorMod(yf.toInt(), py)
        val x1 = if (x0 + 1 == px) 0 else x0 + 1
        val y1 = if (y0 + 1 == py) 0 else y0 + 1
        val ux = fx * fx * (3f - 2f * fx)
        val uy = fy * fy * (3f - 2f * fy)
        val a = Noise.hash(x0, y0, seed)
        val b = Noise.hash(x1, y0, seed)
        val c = Noise.hash(x0, y1, seed)
        val d = Noise.hash(x1, y1, seed)
        return a + (b - a) * ux + (c - a) * uy + (a - b - c + d) * ux * uy
    }

    /** Layers of [around], each twice as fine; [u], [v] 0..1 over the tile. */
    internal fun layers(u: Float, v: Float, px: Int, py: Int, seed: Int, octaves: Int): Float {
        var sum = 0f
        var total = 0f
        var amp = 1f
        for (o in 0 until octaves) {
            sum += amp * around(u * (px shl o), v * (py shl o), px shl o, py shl o, seed + o * 31)
            total += amp
            amp *= 0.5f
        }
        return sum / total
    }

    /** One spot of a tile: its height in metres, its roughness and how open it is. */
    private class Spot(var height: Float = 0f, var rough: Float = 1f, var open: Float = 1f)

    private fun tile(layer: Int, out: ByteArray) {
        val n = SIZE
        val h = FloatArray(n * n)
        val rough = FloatArray(n * n)
        val open = FloatArray(n * n)
        val s = Spot()
        for (j in 0 until n) for (i in 0 until n) {
            val u = (i + 0.5f) / n
            val v = (j + 0.5f) / n
            when (layer) {
                STONE -> stone(u, v, s)
                EARTH -> earth(u, v, s)
                ROCK -> rock(u, v, s)
                else -> planks(u, v, s)
            }
            h[j * n + i] = s.height
            rough[j * n + i] = s.rough
            open[j * n + i] = s.open
        }
        val w = Shaders.TILE_W[layer] / n
        val t = Shaders.TILE_H[layer] / n
        val first = layer * n * n * 4
        for (j in 0 until n) for (i in 0 until n) {
            val l = h[j * n + (i + n - 1) % n]
            val r = h[j * n + (i + 1) % n]
            val d = h[(j + n - 1) % n * n + i]
            val up = h[(j + 1) % n * n + i]
            val nx = (l - r) / (2f * w)
            val ny = (d - up) / (2f * t)
            val k = 1f / sqrt(nx * nx + ny * ny + 1f)
            val o = first + (j * n + i) * 4
            out[o] = byte(nx * k * 0.5f + 0.5f)
            out[o + 1] = byte(ny * k * 0.5f + 0.5f)
            out[o + 2] = byte(rough[j * n + i])
            out[o + 3] = byte(open[j * n + i])
        }
    }

    private fun byte(v: Float): Byte = (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt().toByte()

    /** Castle stone: six rows of four blocks, no two alike, worn at the edges, with deep joints. */
    private fun stone(u: Float, v: Float, s: Spot) {
        val row = min(5, (v * 6f).toInt())
        val col = u * 4f + row * 0.5f + 0.3f * Noise.hash(row, 7, 601)
        val id = Math.floorMod(floor(col).toInt(), 4)
        val fx = (col - floor(col)) * 0.64f
        val fy = (v * 6f - row) * 0.34f
        val wear = layers(u, v, 24, 18, 605, 3)
        val edge = min(min(fx, 0.64f - fx), min(fy, 0.34f - fy)) + (wear - 0.5f) * 0.022f
        val face = Noise.smooth(0.006f, 0.034f, edge)
        val grain = layers(u, v, 48, 38, 611, 3)
        val big = layers(u, v, 9, 7, 617, 2)
        // Each block sits a little deeper or prouder and leans its own way.
        val tiltX = (Noise.hash(id, row, 621) - 0.5f) * 0.05f
        val tiltY = (Noise.hash(id, row, 622) - 0.5f) * 0.06f
        // Chips knocked out here and there.
        val chip = Noise.smooth(0.7f, 0.82f, layers(u, v, 15, 12, 631, 2))
        s.height = face * (0.022f + tiltX * (fx - 0.32f) + tiltY * (fy - 0.17f) + 0.011f * big - 0.009f * chip) + 0.0045f * grain
        val own = Noise.hash(id, row, 641)
        s.rough = if (face < 0.5f) 0.96f else 0.52f + 0.32f * own + 0.24f * (grain - 0.5f) + 0.1f * chip
        s.open = (0.16f + 0.84f * Noise.smooth(0f, 0.05f, edge)) * (1f - 0.35f * chip) * (0.84f + 0.16f * grain)
    }

    /** Earth with crumbs and pebbles in it. */
    private fun earth(u: Float, v: Float, s: Spot) {
        val lumps = layers(u, v, 11, 11, 701, 4)
        val crumbs = layers(u, v, 58, 58, 711, 2)
        var pebble = 0f
        // A pebble in some cells of a grid, each a flat dome.
        val g = 26
        val cx = floor(u * g).toInt()
        val cy = floor(v * g).toInt()
        for (y in cy - 1..cy + 1) for (x in cx - 1..cx + 1) {
            val kx = Math.floorMod(x, g)
            val ky = Math.floorMod(y, g)
            if (Noise.hash(kx, ky, 721) < 0.72f) continue
            val r = 0.2f + 0.34f * Noise.hash(kx, ky, 722)
            val dx = u * g - x - 0.5f - 0.5f * (Noise.hash(kx, ky, 723) - 0.5f)
            val dy = v * g - y - 0.5f - 0.5f * (Noise.hash(kx, ky, 724) - 0.5f)
            pebble = max(pebble, 1f - (dx * dx + dy * dy * 1.5f) / (r * r))
        }
        val dome = sqrt(max(pebble, 0f))
        s.height = 0.05f * lumps + 0.012f * crumbs + 0.02f * dome
        s.rough = if (pebble > 0f) 0.58f + 0.2f * crumbs else 0.86f + 0.14f * crumbs
        s.open = (0.62f + 0.38f * Noise.smooth(0.25f, 0.6f, lumps)) * (0.8f + 0.2f * crumbs)
    }

    /** Natural rock in uneven layers, split by cracks. */
    private fun rock(u: Float, v: Float, s: Spot) {
        val bend = layers(u, v, 4, 4, 801, 3)
        val strata = around(u * 3f, v * 17f + bend * 5f, 3, 17, 811)
        val bumps = layers(u, v, 9, 12, 821, 4)
        val crack = 1f - Noise.smooth(0f, 0.03f, abs(layers(u, v, 7, 10, 831, 4) - 0.5f))
        val grain = layers(u, v, 70, 70, 841, 2)
        s.height = 0.05f * strata + 0.08f * bumps - 0.012f * crack + 0.004f * grain
        s.rough = 0.62f + 0.3f * bumps + 0.12f * (grain - 0.5f)
        s.open = (0.58f + 0.42f * Noise.smooth(0.25f, 0.65f, bumps)) * (1f - 0.3f * crack) * (0.82f + 0.18f * strata)
    }

    /** Four planks along the tile, with their grain, a few knots and gaps between them. */
    private fun planks(u: Float, v: Float, s: Spot) {
        val id = min(3, (v * 4f).toInt())
        val f = v * 4f - id
        val gap = min(f, 1f - f) * 0.3f
        val wave = layers(u, v, 3, 8, 901, 2)
        val grain = around(u * 6f + id * 1.7f, v * 104f + wave * 7f, 6, 104, 911)
        val fine = around(u * 24f, v * 208f, 24, 208, 921)
        val face = Noise.smooth(0.002f, 0.014f, gap)
        s.height = face * (0.012f + 0.0035f * grain + 0.0012f * fine + 0.004f * Noise.hash(id, 1, 931))
        s.rough = 0.5f + 0.2f * grain + 0.18f * Noise.hash(id, 2, 931) + 0.1f * fine
        s.open = (0.2f + 0.8f * face) * (0.72f + 0.28f * grain)
    }
}

/** A solid box of the world, for [Occlusion]. */
class Solid(val x0: Float, val x1: Float, val y0: Float, val y1: Float, val z0: Float, val z1: Float)

/**
 * Ambient occlusion of what stands still (owner 2026-12-27): how much of the sky a spot cannot see because of the boxes
 * round it and the ground, worked out once when the game is opened and kept in the vertices' aux.
 */
internal object Occlusion {
    /** What is farther than this hides nothing. */
    private const val REACH = 1.9f

    /** Directions spread evenly over the half ball round +y, more of them where the light counts more. */
    private val RAYS: List<V3> = List(28) { i ->
        val r = sqrt((i + 0.5f) / 28f)
        val a = i * 2.3999632f
        V3(cos(a) * r, sqrt(1f - r * r), sin(a) * r)
    }

    /** How hidden the spot [p] facing [n] is, 0 (open) to 1; [ground]: also by the level ground at y = 0. */
    fun at(p: V3, n: V3, solids: List<Solid>, ground: Boolean): Float {
        val near = solids.filter {
            p.x > it.x0 - REACH && p.x < it.x1 + REACH && p.y > it.y0 - REACH && p.y < it.y1 + REACH && p.z > it.z0 - REACH && p.z < it.z1 + REACH
        }
        if (near.isEmpty() && !(ground && p.y < REACH)) return 0f
        val u = (if (abs(n.y) < 0.9f) V3(0f, 1f, 0f) else V3(1f, 0f, 0f)).cross(n).unit()
        val w = n.cross(u)
        val from = p + n * 0.02f
        var hidden = 0f
        for (r in RAYS) {
            val d = u * r.x + n * r.y + w * r.z
            var t = REACH
            if (ground && d.y < -1e-4f) t = min(t, max(0f, -from.y / d.y))
            for (b in near) t = min(t, hit(b, from, d))
            hidden += 1f - t / REACH
        }
        return hidden / RAYS.size
    }

    /** How far along [d] from [p] the box is met; [REACH] when it is not. A spot inside a box is not hidden by it. */
    private fun hit(b: Solid, p: V3, d: V3): Float {
        var lo = 0f
        var hi = REACH
        fun slab(o: Float, k: Float, a: Float, c: Float): Boolean {
            if (abs(k) < 1e-6f) return o > a && o < c
            val s = (a - o) / k
            val e = (c - o) / k
            lo = max(lo, min(s, e))
            hi = min(hi, max(s, e))
            return lo < hi
        }
        if (!slab(p.x, d.x, b.x0, b.x1) || !slab(p.y, d.y, b.y0, b.y1) || !slab(p.z, d.z, b.z0, b.z1)) return REACH
        return if (lo > 0f) lo else REACH
    }

    /** [parts] with the occlusion by [solids] in the vertices of those materials that read it. */
    fun bake(parts: List<StaticPart>, solids: List<Solid>): List<StaticPart> = parts.map { part ->
        if (part.material !in MATERIALS) return@map part
        val v = part.mesh.vertices
        val s = Shaders.STRIDE
        for (i in 0 until part.mesh.vertexCount) {
            val o = i * s
            v[o + 9] = at(V3(v[o], v[o + 1], v[o + 2]), V3(v[o + 3], v[o + 4], v[o + 5]).unit(), solids, part.material != Shaders.TERRAIN)
        }
        part
    }

    private val MATERIALS = setOf(Shaders.BRICK, Shaders.TERRAIN, Shaders.ROCK, Shaders.WOOD)
}
