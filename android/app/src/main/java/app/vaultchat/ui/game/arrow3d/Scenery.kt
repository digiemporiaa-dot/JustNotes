package app.vaultchat.ui.game.arrow3d

import app.vaultchat.domain.game.arrow.Field
import app.vaultchat.domain.game.arrow.Rock
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** One fixed part of the world: a [mesh] in world space shaded as [material]. */
class StaticPart(
    val mesh: Mesh,
    val material: Int,
    val color: FloatArray,
    val rough: Float,
    /** Casts a shadow. */
    val shadow: Boolean,
    /** Seen from one side only (closed shapes). */
    val cull: Boolean,
)

/** A torch's flame, where its light comes from. */
class Torch(val flame: V3, val seed: Int)

/**
 * The night valley of the 3D Arrow Duel (owner 2026-12-10, a dark look after the owner's mood picture), built once per
 * game from its [Field]: stony ground that is flat where the archers play and rolls into dark hills behind, square
 * towers of old stone blocks over the rules' rocks (their tops exactly where the rules have them) with battlements on the
 * back edge, burning torches, sparse dark grass and far mountains in the mist. Original scenery; only the screen reads it.
 *
 * The rules play on the plane z = 0; the camera looks along −z, so z > 0 is nearer the viewer.
 */
object Scenery {
    /** How deep the towers are (front to back), half. */
    const val TOWER_HALF_D = 1.25f

    /** The ground's height at ([x], [z]): flat where the game is played, hills behind and around. */
    fun groundAt(x: Float, z: Float): Float {
        val behind = Noise.smooth(-5f, -30f, z)
        val front = Noise.smooth(10f, 22f, z)
        val hills = 0.8f + 4.5f * Noise.fbm(x * 0.022f, z * 0.022f, 7) + 6f * Noise.smooth(-60f, -200f, z) * Noise.fbm(x * 0.008f + 3f, z * 0.008f, 11)
        val ripple = 0.08f * (Noise.value(x * 0.5f, z * 0.5f, 3) - 0.5f)
        return behind * hills + front * 0.6f * Noise.fbm(x * 0.05f, z * 0.05f, 5) + ripple * (1f - behind)
    }

    /** The torches: one on top of each archer's tower (at its back, on the far side from the other), one on the middle one's wall. */
    fun torches(field: Field): List<Torch> = field.rocks.mapIndexed { i, r ->
        val top = r.top.toFloat()
        when (i) {
            0 -> Torch(V3(r.left.toFloat() + 0.3f, top + 1.72f, -0.75f), i)
            1 -> Torch(V3(r.right.toFloat() - 0.3f, top + 1.72f, -0.75f), i)
            else -> Torch(V3(((r.left + r.right) / 2).toFloat(), top - 0.42f, TOWER_HALF_D + 0.34f), i)
        }
    }

    fun build(field: Field): List<StaticPart> {
        val stone = MeshBuilder()
        field.rocks.forEachIndexed { i, r -> tower(stone, r, i) }
        val wood = MeshBuilder()
        val iron = MeshBuilder()
        val torches = torches(field)
        field.rocks.forEachIndexed { i, r -> torchStand(wood, iron, r, torches[i]) }
        return listOf(
            StaticPart(terrain(), Shaders.TERRAIN, floatArrayOf(1f, 1f, 1f), 0.95f, shadow = false, cull = true),
            StaticPart(mountains(), Shaders.FAR, floatArrayOf(1f, 1f, 1f), 0.9f, shadow = false, cull = false),
            StaticPart(stone.build(), Shaders.BRICK, floatArrayOf(1f, 1f, 1f), 0.9f, shadow = true, cull = true),
            StaticPart(wood.build(), Shaders.PLAIN, floatArrayOf(0.3f, 0.22f, 0.16f), 0.85f, shadow = true, cull = true),
            StaticPart(iron.build(), Shaders.METAL, floatArrayOf(0.35f, 0.34f, 0.33f), 0.45f, shadow = true, cull = false),
            StaticPart(grass(field), Shaders.GRASS, floatArrayOf(1f, 1f, 1f), 0.7f, shadow = false, cull = false),
        )
    }

    // ---- The ground ------------------------------------------------------------------------------------------------

    private fun terrain(): Mesh {
        val xs = ArrayList<Float>()
        run {
            var x = -24f
            while (x <= 64f) { xs.add(x); x += 0.6f }
            var step = 0.6f
            var l = -24f
            var r = 64f
            while (l > -1100f) { step *= 1.12f; l -= step; r += step; xs.add(0, l); xs.add(r) }
        }
        val zs = ArrayList<Float>()
        run {
            var z = 16f
            while (z >= -12f) { zs.add(z); z -= 0.5f }
            var step = 0.5f
            var zz = -12f
            while (zz > -900f) { step *= 1.1f; zz -= step; zs.add(zz) }
        }
        val b = MeshBuilder()
        val moss = floatArrayOf(0.14f, 0.17f, 0.11f)
        val rock = floatArrayOf(0.23f, 0.23f, 0.23f)
        val soil = floatArrayOf(0.19f, 0.17f, 0.15f)
        for (z in zs) for (x in xs) {
            val y = groundAt(x, z)
            val e = 0.3f
            val nx = groundAt(x - e, z) - groundAt(x + e, z)
            val nz = groundAt(x, z - e) - groundAt(x, z + e)
            val n = V3(nx, 2f * e, nz).unit()
            val p = Noise.fbm(x * 0.09f, z * 0.09f, 21)
            val s = Noise.smooth(0.55f, 0.75f, Noise.fbm(x * 0.3f + 4f, z * 0.3f, 23))
            // Stony on the slopes and up the hills, mossy in the hollows, bare soil about.
            val stony = (Noise.smooth(0.4f, 0.7f, p) + 0.4f * Noise.smooth(2f, 10f, y)).coerceAtMost(1f)
            val c = FloatArray(3) { k -> (moss[k] + (rock[k] - moss[k]) * stony).let { it + (soil[k] - it) * s * 0.7f } }
            b.vertex(x, y, z, n.x, n.y, n.z, c[0], c[1], c[2])
        }
        val w = xs.size
        for (i in 0 until zs.size - 1) for (j in 0 until w - 1) {
            val a = i * w + j
            b.quad(a, a + 1, a + w + 1, a + w)
        }
        return b.build()
    }

    // ---- The towers ------------------------------------------------------------------------------------------------

    /** A square tower of stone blocks over [rock]: its flat top exactly at [Rock.top], battlements on the back edge. */
    private fun tower(b: MeshBuilder, rock: Rock, index: Int) {
        val l = rock.left.toFloat()
        val r = rock.right.toFloat()
        val top = rock.top.toFloat()
        val d = TOWER_HALF_D
        val bottom = -0.6f
        // The wall, darker towards the ground.
        box(b, l + 0.06f, r - 0.06f, bottom, top - 0.3f, -d, d, 0.62f, 1f)
        // A wider course of stone round the top; the archer stands on it.
        box(b, l - 0.06f, r + 0.06f, top - 0.34f, top, -d - 0.08f, d + 0.08f, 0.95f, 1.05f)
        // A plinth at the foot.
        box(b, l - 0.04f, r + 0.04f, bottom, 0.28f, -d - 0.05f, d + 0.05f, 0.5f, 0.7f)
        // Battlements: blocks along the back edge, a gap between each.
        val span = r - l + 0.12f
        val count = maxOf(2, ((span + 0.36f) / 0.8f).toInt())
        val w = 0.44f
        val gap = (span - count * w) / (count - 1)
        for (k in 0 until count) {
            val x0 = l - 0.06f + k * (w + gap)
            val h = 0.5f + 0.06f * Noise.hash(index, k, 131)
            box(b, x0, x0 + w, top, top + h, -d - 0.08f, -d + 0.28f, 0.9f, 1f)
        }
    }

    /** A box with flat faces; its colour runs from [low] at the bottom to [high] at the top. */
    private fun box(b: MeshBuilder, x0: Float, x1: Float, y0: Float, y1: Float, z0: Float, z1: Float, low: Float, high: Float) {
        val faces = listOf(
            V3(1f, 0f, 0f), V3(-1f, 0f, 0f), V3(0f, 1f, 0f), V3(0f, -1f, 0f), V3(0f, 0f, 1f), V3(0f, 0f, -1f),
        )
        val stone = floatArrayOf(0.4f, 0.4f, 0.42f)
        for (n in faces) {
            val corners = ArrayList<V3>(4)
            when {
                n.x != 0f -> { val x = if (n.x > 0) x1 else x0; corners += listOf(V3(x, y0, z0), V3(x, y0, z1), V3(x, y1, z1), V3(x, y1, z0)) }
                n.y != 0f -> { val y = if (n.y > 0) y1 else y0; corners += listOf(V3(x0, y, z0), V3(x1, y, z0), V3(x1, y, z1), V3(x0, y, z1)) }
                else -> { val z = if (n.z > 0) z1 else z0; corners += listOf(V3(x0, y0, z), V3(x1, y0, z), V3(x1, y1, z), V3(x0, y1, z)) }
            }
            val first = b.count
            for (p in corners) {
                val k = if (y1 - y0 < 1e-4f) high else low + (high - low) * ((p.y - y0) / (y1 - y0))
                b.vertex(p.x, p.y, p.z, n.x, n.y, n.z, stone[0] * k, stone[1] * k, stone[2] * k)
            }
            b.quad(first, first + 1, first + 2, first + 3)
        }
    }

    /** A torch: a wooden pole with an iron basket, or (the middle tower) an iron bracket on the wall. */
    private fun torchStand(wood: MeshBuilder, iron: MeshBuilder, rock: Rock, torch: Torch) {
        val top = rock.top.toFloat()
        val flame = torch.flame
        if (torch.seed < 2) {
            tube(wood, V3(flame.x, top, flame.z), V3(flame.x, flame.y - 0.28f, flame.z), 0.045f, 0.035f, 8)
        } else {
            // A bracket out of the wall, then up.
            tube(iron, V3(flame.x, flame.y - 0.5f, TOWER_HALF_D - 0.02f), V3(flame.x, flame.y - 0.5f, flame.z), 0.03f, 0.03f, 6)
            tube(wood, V3(flame.x, flame.y - 0.55f, flame.z), V3(flame.x, flame.y - 0.26f, flame.z), 0.04f, 0.035f, 8)
        }
        // The basket: wider at the top.
        tube(iron, V3(flame.x, flame.y - 0.3f, flame.z), V3(flame.x, flame.y - 0.08f, flame.z), 0.06f, 0.13f, 10)
    }

    /** A tapering tube from [a] to [b] (no ends). */
    private fun tube(m: MeshBuilder, a: V3, b: V3, ra: Float, rb: Float, sides: Int) {
        val axis = (b - a).unit()
        val helper = if (abs(axis.y) < 0.9f) V3(0f, 1f, 0f) else V3(1f, 0f, 0f)
        val u = helper.cross(axis).unit()
        val w = axis.cross(u)
        val first = m.count
        for (j in 0 until sides) {
            val ang = 2f * PI.toFloat() * j / sides
            val dir = u * cos(ang) + w * sin(ang)
            val p0 = a + dir * ra
            val p1 = b + dir * rb
            m.vertex(p0.x, p0.y, p0.z, dir.x, dir.y, dir.z)
            m.vertex(p1.x, p1.y, p1.z, dir.x, dir.y, dir.z)
        }
        for (j in 0 until sides) {
            val i0 = first + j * 2
            val i1 = first + ((j + 1) % sides) * 2
            m.quad(i0, i1, i1 + 1, i0 + 1)
        }
    }

    // ---- Grass -----------------------------------------------------------------------------------------------------

    private fun grass(field: Field): Mesh {
        val b = MeshBuilder()
        var placed = 0
        var i = 0
        while (placed < 5000 && i < 40000) {
            i++
            val x = -14f + 68f * Noise.hash(i, 1, 41)
            // More grass close to the play line, thinning far behind.
            val t = Noise.hash(i, 2, 41)
            val z = 9f - 21f * t * t
            if (field.rocks.any { x > it.left - 0.15 && x < it.right + 0.15 && abs(z) < TOWER_HALF_D + 0.2f }) continue
            // In tufts and patches, with bare stony ground between.
            if (Noise.fbm(x * 0.25f, z * 0.25f, 43) < 0.48f + 0.2f * Noise.hash(i, 3, 41)) continue
            placed++
            val y = groundAt(x, z)
            val nearLine = abs(z) < 1.4f
            val h = (if (nearLine) 0.12f + 0.14f * Noise.hash(i, 4, 41) else 0.2f + 0.32f * Noise.hash(i, 4, 41)) * (0.7f + 0.6f * Noise.fbm(x * 0.4f, z * 0.4f, 47))
            val yaw = 2f * PI.toFloat() * Noise.hash(i, 5, 41)
            val lean = 0.4f * h * (Noise.hash(i, 6, 41) - 0.3f)
            val ax = cos(yaw)
            val az = sin(yaw)
            val w = 0.026f + 0.018f * Noise.hash(i, 7, 41)
            val dryness = Noise.hash(i, 8, 41)
            val r = 0.22f + 0.2f * dryness
            val g = 0.3f + 0.06f * dryness
            val bl = 0.16f + 0.08f * dryness
            // Light it as if it faced the sky and a little towards the viewer.
            val nx = -az * 0.3f
            val nz = 0.45f
            val ny = 1f
            val lx = -az * lean
            val lz = ax * lean
            val base0 = b.vertex(x - ax * w, y, z - az * w, nx, ny, nz, r * 0.5f, g * 0.5f, bl * 0.5f, 0f)
            val base1 = b.vertex(x + ax * w, y, z + az * w, nx, ny, nz, r * 0.5f, g * 0.5f, bl * 0.5f, 0f)
            val m0 = b.vertex(x - ax * w * 0.7f + lx * 0.35f, y + h * 0.5f, z - az * w * 0.7f + lz * 0.35f, nx, ny, nz, r * 0.8f, g * 0.8f, bl * 0.8f, 0.5f)
            val m1 = b.vertex(x + ax * w * 0.7f + lx * 0.35f, y + h * 0.5f, z + az * w * 0.7f + lz * 0.35f, nx, ny, nz, r * 0.8f, g * 0.8f, bl * 0.8f, 0.5f)
            val tip = b.vertex(x + lx, y + h, z + lz, nx, ny, nz, r * 1.05f, g * 1.05f, bl, 1f)
            b.quad(base0, base1, m1, m0)
            b.tri(m0, m1, tip)
        }
        return b.build()
    }

    // ---- Far mountains ---------------------------------------------------------------------------------------------

    private fun mountains(): Mesh {
        val b = MeshBuilder()
        for ((layer, z) in listOf(0 to -240f, 1 to -480f)) {
            val first = b.count
            val cols = 260
            val tint = if (layer == 0) floatArrayOf(0.1f, 0.11f, 0.13f) else floatArrayOf(0.14f, 0.16f, 0.2f)
            for (i in 0..cols) {
                val x = -1500f + 3040f * i / cols
                val ridge = 1f - abs(Noise.fbm(x * 0.004f + layer * 9f, layer.toFloat(), 81 + layer, 5) * 2f - 1f)
                val peak = (if (layer == 0) 6f else 16f) + (if (layer == 0) 16f else 42f) * ridge * ridge
                for (f in floatArrayOf(0f, 0.55f, 1f)) {
                    val y = -12f + (peak + 12f) * f
                    // The top leans back, so the slopes face the viewer and the moon.
                    val zz = z - 60f * f
                    val shade = 0.7f + 0.3f * f
                    b.vertex(x, y, zz, 0f, 0.6f, 1f, tint[0] * shade, tint[1] * shade, tint[2] * shade)
                }
            }
            for (i in 0 until cols) for (k in 0 until 2) {
                val a = first + i * 3 + k
                b.quad(a, a + 3, a + 4, a + 1)
            }
        }
        b.smoothNormals { V3(0f, 0.6f, 1f) }
        return b.build()
    }
}
