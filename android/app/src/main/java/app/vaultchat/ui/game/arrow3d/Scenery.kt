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
 * The valley of the 3D Arrow Duel (owner 2026-12-10; in bright daylight since the owner's picture of 2026-12-24), built once per
 * game from its [Field]: stony ground that is flat where the archers play, then a river and green hills behind ([Valley]), square
 * castle watchtowers over the rules' rocks (their tops exactly where the rules have them, after the owner's tower model)
 * with battlements on the back edge, burning iron torches, grass and far mountains in the mist. Original scenery; only the screen reads it.
 *
 * The rules play on the plane z = 0; the camera looks along −z, so z > 0 is nearer the viewer.
 */
object Scenery {
    /** How deep the towers are (front to back), half. */
    const val TOWER_HALF_D = 1.25f

    /** The ground's height at ([x], [z]): flat where the game is played, hills behind and around. */
    fun groundAt(x: Float, z: Float): Float {
        // Level round the towers, down a bank to the river, then up into the hills.
        val behind = Noise.smooth(-4f, -9f, z)
        val roll = 0.7f * (Noise.fbm(x * 0.09f, z * 0.09f, 9) - 0.4f)
        val river = Noise.smooth(-11f, -19f, z) * (1f - Noise.smooth(-38f, -52f, z))
        val hills = Noise.smooth(-42f, -100f, z) * (1.5f + 9f * Noise.fbm(x * 0.022f, z * 0.022f, 7)) +
            7f * Noise.smooth(-110f, -220f, z) * Noise.fbm(x * 0.008f + 3f, z * 0.008f, 11)
        val ripple = 0.08f * (Noise.value(x * 0.5f, z * 0.5f, 3) - 0.5f)
        return behind * roll - river * 3.2f + hills + ripple * (1f - behind)
    }

    /** The torches: a standing iron torch on top of each archer's tower (behind the archer), one on the middle one's wall. */
    fun torches(field: Field): List<Torch> = field.rocks.mapIndexed { i, r ->
        val top = r.top.toFloat()
        when {
            i == 0 -> Torch(V3(r.left.toFloat() + 0.32f, top + STAND_FLAME, -TORCH_BACK), i)
            i == 1 -> Torch(V3(r.right.toFloat() - 0.32f, top + STAND_FLAME, -TORCH_BACK), i)
            // A low middle tower has no room on its wall: the torch stands on its top instead.
            top < 2.6f -> Torch(V3(((r.left + r.right) / 2).toFloat(), top + STAND_FLAME, -TORCH_BACK), i)
            else -> Torch(V3(((r.left + r.right) / 2).toFloat(), top - 0.95f, TOWER_HALF_D + 0.4f), i)
        }
    }

    /** How high a standing torch's flame is over the floor it stands on. */
    private const val STAND_FLAME = 1.72f

    /** How far behind the play line the standing torches are. */
    private const val TORCH_BACK = 0.88f

    fun build(field: Field): List<StaticPart> {
        val stone = MeshBuilder()
        val dark = MeshBuilder()
        field.rocks.forEachIndexed { i, r -> tower(stone, dark, r, i) }
        val iron = MeshBuilder()
        val coals = MeshBuilder()
        val torches = torches(field)
        field.rocks.forEachIndexed { i, r -> torchStand(iron, coals, r, torches[i]) }
        return listOf(
            StaticPart(terrain(), Shaders.TERRAIN, floatArrayOf(1f, 1f, 1f), 0.95f, shadow = false, cull = true),
            StaticPart(mountains(), Shaders.FAR, floatArrayOf(1f, 1f, 1f), 0.9f, shadow = false, cull = false),
            StaticPart(stone.build(), Shaders.BRICK, floatArrayOf(1f, 1f, 1f), 0.9f, shadow = true, cull = true),
            StaticPart(dark.build(), Shaders.PLAIN, floatArrayOf(0.02f, 0.022f, 0.03f), 1f, shadow = false, cull = true),
            StaticPart(iron.build(), Shaders.METAL, floatArrayOf(0.26f, 0.27f, 0.3f), 0.4f, shadow = true, cull = false),
            StaticPart(grass(field), Shaders.GRASS, floatArrayOf(1f, 1f, 1f), 0.7f, shadow = false, cull = false),
            StaticPart(coals.build(), Shaders.GLOW, floatArrayOf(1f, 0.36f, 0.08f), 0f, shadow = false, cull = true),
        ) + Valley.build(field)
    }

    // ---- The ground ------------------------------------------------------------------------------------------------

    /** How much of the trodden path runs through ([x], [z]), 0..1. */
    private fun path(x: Float, z: Float): Float {
        val middle = 5.2f + 1.1f * sin(x * 0.17f)
        return 1f - Noise.smooth(0.6f, 1.3f, abs(z - middle) + 0.5f * (Noise.value(x * 1.3f, z * 1.3f, 27) - 0.5f))
    }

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
            var z = 23f
            while (z >= -14f) { zs.add(z); z -= 0.6f }
            var step = 0.6f
            var zz = -14f
            while (zz > -700f) { step *= 1.12f; zz -= step; zs.add(zz) }
        }
        val b = MeshBuilder()
        val moss = floatArrayOf(0.32f, 0.58f, 0.2f)
        val rock = floatArrayOf(0.45f, 0.62f, 0.26f)
        val soil = floatArrayOf(0.7f, 0.56f, 0.38f)
        for (z in zs) for (x in xs) {
            val y = groundAt(x, z)
            val e = 0.3f
            val nx = groundAt(x - e, z) - groundAt(x + e, z)
            val nz = groundAt(x, z - e) - groundAt(x, z + e)
            val n = V3(nx, 2f * e, nz).unit()
            val p = Noise.fbm(x * 0.09f, z * 0.09f, 21)
            // Bare earth here and there, at the water's edge, and along the path in front of the towers.
            val s = maxOf(Noise.smooth(0.55f, 0.75f, Noise.fbm(x * 0.3f + 4f, z * 0.3f, 23)), Noise.smooth(-0.35f, -0.8f, y), path(x, z) * 1.3f)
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

    private val STONE = floatArrayOf(0.68f, 0.63f, 0.56f)
    private val STONE_TOP = floatArrayOf(0.78f, 0.73f, 0.65f)

    /**
     * A square castle watchtower over [rock], after the owner's tower model (2026-12-10): stone walls with jutting corner
     * stones, a ledge half way up, arrow slits under stone lintels, a row of corbels under an overhanging parapet whose
     * flat top is exactly [Rock.top], and battlements along the back edge (none in front, so the archer stays in view).
     * Slits go into [dark].
     */
    private fun tower(b: MeshBuilder, dark: MeshBuilder, rock: Rock, index: Int) {
        val l = rock.left.toFloat()
        val r = rock.right.toFloat()
        val top = rock.top.toFloat()
        val cx = (l + r) / 2f
        val d = TOWER_HALF_D
        val bottom = -0.6f
        val over = 0.17f
        val band = 0.32f
        // The wall, darker towards the ground, and a plinth at its foot.
        box(b, l, r, bottom, top - band, -d, d, 0.62f, 1f)
        box(b, l - 0.06f, r + 0.06f, bottom, 0.3f, -d - 0.06f, d + 0.06f, 0.5f, 0.7f)
        // The parapet: a wider course of stone round the top; the archer stands on it.
        box(b, l - over, r + over, top - band, top, -d - over, d + over, 0.95f, 1.05f, STONE_TOP)
        // Corbels under it, all round.
        val under = top - band
        if (under > 0.8f) {
            val n = if (r - l > 2.5f) 5 else 4
            for (k in 0 until n) {
                val ox = l + 0.25f + (r - l - 0.5f) * k / (n - 1)
                for (s in floatArrayOf(-1f, 1f)) {
                    box(b, ox - 0.1f, ox + 0.1f, under - 0.3f, under, if (s > 0) d else -d - 0.18f, if (s > 0) d + 0.18f else -d, 0.85f, 1f, STONE_TOP)
                }
            }
            for (k in 0 until 4) {
                val oz = -d + 0.25f + (2f * d - 0.5f) * k / 3f
                box(b, l - 0.18f, l, under - 0.3f, under, oz - 0.1f, oz + 0.1f, 0.85f, 1f, STONE_TOP)
                box(b, r, r + 0.18f, under - 0.3f, under, oz - 0.1f, oz + 0.1f, 0.85f, 1f, STONE_TOP)
            }
        }
        // Corner stones, wide and narrow in turn, up to the corbels.
        val height = top - band - 0.35f - bottom
        if (height > 0.6f) {
            val count = maxOf(2, (height / 0.55f).toInt())
            for (k in 0 until count) {
                val y = bottom + 0.35f + k * (height / count)
                if (y + 0.32f > top - band - 0.32f) break
                val w = if (k % 2 == 0) 0.18f else 0.12f
                for (x in floatArrayOf(l, r)) for (z in floatArrayOf(-d, d)) {
                    box(b, x - w, x + w, y, y + 0.32f, z - w, z + w, 0.9f, 1f, STONE_TOP)
                }
            }
        }
        // A ledge half way up (lower on the middle tower, under its wall torch).
        val ledge = top * (if (index < 2) 0.5f else 0.4f)
        if (top > 2.6f) {
            val y = ledge
            box(b, l - 0.07f, r + 0.07f, y - 0.08f, y + 0.08f, -d - 0.07f, d + 0.07f, 0.9f, 1f, STONE_TOP)
        }
        // Arrow slits in the front wall, each under a lintel; beside the banner, or the wall torch on the middle tower.
        val xs = if (index < 2) floatArrayOf(cx - 0.98f, cx + 0.98f) else floatArrayOf(cx - 0.55f, cx + 0.55f)
        val levels = if (index < 2) floatArrayOf(0.3f, 0.72f) else floatArrayOf(0.62f)
        if (top >= 2.6f) for (f in levels) {
            val y = top * f
            if (y + 0.5f > top - band - 0.3f || abs(y - ledge) < 0.45f) continue
            for (x in xs) {
                box(dark, x - 0.08f, x + 0.08f, y - 0.3f, y + 0.3f, d, d + 0.01f, 1f, 1f, floatArrayOf(1f, 1f, 1f))
                box(b, x - 0.2f, x + 0.2f, y + 0.3f, y + 0.44f, d - 0.02f, d + 0.06f, 0.9f, 1f, STONE_TOP)
                box(b, x - 0.13f, x + 0.13f, y - 0.38f, y - 0.3f, d - 0.02f, d + 0.04f, 0.9f, 1f, STONE_TOP)
            }
        }
        // Battlements: merlons along the back edge, a gap between each.
        val span = r - l + 2f * over
        val w = 0.48f
        val count = maxOf(2, ((span + 0.36f) / 0.84f).toInt())
        val gap = (span - count * w) / (count - 1)
        for (k in 0 until count) {
            val x0 = l - over + k * (w + gap)
            val h = 0.42f + 0.06f * Noise.hash(index, k, 131)
            box(b, x0, x0 + w, top, top + h, -d - over, -d - over + 0.26f, 0.9f, 1f, STONE_TOP)
        }
    }

    /** A box with flat faces; its colour runs from [low] at the bottom to [high] at the top. */
    internal fun box(b: MeshBuilder, x0: Float, x1: Float, y0: Float, y1: Float, z0: Float, z1: Float, low: Float, high: Float, tint: FloatArray = STONE) {
        val faces = listOf(
            V3(1f, 0f, 0f), V3(-1f, 0f, 0f), V3(0f, 1f, 0f), V3(0f, -1f, 0f), V3(0f, 0f, 1f), V3(0f, 0f, -1f),
        )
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
                b.vertex(p.x, p.y, p.z, n.x, n.y, n.z, tint[0] * k, tint[1] * k, tint[2] * k)
            }
            b.quad(first, first + 1, first + 2, first + 3)
        }
    }

    // ---- The torches -----------------------------------------------------------------------------------------------

    /**
     * An iron torch after the owner's torch set (2026-12-10): standing on scrolled feet with a twisted pole, or (the middle
     * tower) on a bracket from the wall; on top a caged basket of glowing coals ([coals]) where the flame burns.
     */
    private fun torchStand(iron: MeshBuilder, coals: MeshBuilder, rock: Rock, torch: Torch) {
        val c = torch.flame
        val basket = c.y - 0.27f
        val onWall = c.y < rock.top.toFloat()
        if (!onWall) {
            val floor = rock.top.toFloat()
            // A round foot ring and three legs ending in scrolls.
            ring(iron, V3(c.x, floor + 0.02f, c.z), V3(0f, 1f, 0f), 0.15f, 0.014f)
            for (k in 0 until 3) {
                val a = 2f * PI.toFloat() * k / 3f + 0.5f
                val out = V3(cos(a), 0f, sin(a))
                val foot = V3(c.x, floor + 0.05f, c.z) + out * 0.24f
                tube(iron, V3(c.x, floor + 0.36f, c.z) + out * 0.03f, foot, 0.018f, 0.014f, 6)
                ring(iron, foot + out * 0.03f + V3(0f, 0.0f, 0f), V3(-out.z, 0f, out.x), 0.04f, 0.011f)
            }
            twisted(iron, V3(c.x, floor + 0.2f, c.z), basket - 0.02f, 0.04f, 3.5f)
            for (y in floatArrayOf(floor + 0.36f, floor + 0.82f, basket - 0.06f)) ring(iron, V3(c.x, y, c.z), V3(0f, 1f, 0f), 0.05f, 0.014f)
        } else {
            // A plate on the wall, an arm out of it with a curl underneath, then a short twisted stem.
            val wall = TOWER_HALF_D
            val armY = c.y - 0.52f
            box(iron, c.x - 0.07f, c.x + 0.07f, armY - 0.16f, armY + 0.14f, wall, wall + 0.03f, 1f, 1f, floatArrayOf(1f, 1f, 1f))
            tube(iron, V3(c.x, armY, wall + 0.02f), V3(c.x, armY, c.z), 0.022f, 0.022f, 6)
            ring(iron, V3(c.x, armY - 0.07f, (wall + c.z) / 2f + 0.03f), V3(1f, 0f, 0f), 0.06f, 0.013f)
            twisted(iron, V3(c.x, armY - 0.02f, c.z), basket - 0.02f, 0.032f, 1.5f)
        }
        // The basket: a bowl, two hoops and eight bars, full of coals.
        tube(iron, V3(c.x, basket - 0.03f, c.z), V3(c.x, basket, c.z), 0.012f, 0.07f, 10)
        tube(iron, V3(c.x, basket, c.z), V3(c.x, basket + 0.13f, c.z), 0.07f, 0.15f, 12)
        for (y in floatArrayOf(basket + 0.14f, basket + 0.29f)) ring(iron, V3(c.x, y, c.z), V3(0f, 1f, 0f), 0.16f, 0.013f)
        for (k in 0 until 8) {
            val a = 2f * PI.toFloat() * k / 8f
            val o = V3(cos(a), 0f, sin(a)) * 0.16f
            tube(iron, V3(c.x, basket + 0.1f, c.z) + o, V3(c.x, basket + 0.32f, c.z) + o * 1.04f, 0.009f, 0.009f, 4)
        }
        for (k in 0 until 6) {
            val a = 2f * PI.toFloat() * k / 6f + torch.seed
            val o = if (k == 0) V3(0f, 0f, 0f) else V3(cos(a), 0f, sin(a)) * 0.075f
            blob(coals, V3(c.x, basket + 0.16f + 0.02f * Noise.hash(k, torch.seed, 161), c.z) + o, 0.055f + 0.02f * Noise.hash(k, 2, 161), 0.04f)
        }
    }

    /** A vertical iron bar of square section twisted [turns] times, from [a] up to the height [topY]. */
    private fun twisted(m: MeshBuilder, a: V3, topY: Float, r: Float, turns: Float) {
        val first = m.count
        val steps = (turns * 8f).toInt().coerceAtLeast(6)
        for (i in 0..steps) {
            val t = i.toFloat() / steps
            val y = a.y + (topY - a.y) * t
            val twist = turns * 2f * PI.toFloat() * t
            for (k in 0 until 4) {
                val ang = twist + k * PI.toFloat() / 2f
                m.vertex(a.x + cos(ang) * r, y, a.z + sin(ang) * r, cos(ang), 0f, sin(ang))
            }
        }
        for (i in 0 until steps) for (k in 0 until 4) {
            val p = first + i * 4
            val k1 = (k + 1) % 4
            m.quad(p + k, p + k1, p + 4 + k1, p + 4 + k)
        }
        m.smoothNormals(first) { p -> V3(p.x - a.x, 0f, p.z - a.z) }
    }

    /** A ring of iron (a torus) round [c], its hole along [axis]. */
    private fun ring(m: MeshBuilder, c: V3, axis: V3, radius: Float, thick: Float) {
        val n = axis.unit()
        val helper = if (abs(n.y) < 0.9f) V3(0f, 1f, 0f) else V3(1f, 0f, 0f)
        val u = helper.cross(n).unit()
        val w = n.cross(u)
        val segs = 14
        val sides = 6
        val first = m.count
        for (i in 0..segs) {
            val a = 2f * PI.toFloat() * i / segs
            val dir = u * cos(a) + w * sin(a)
            for (j in 0..sides) {
                val b = 2f * PI.toFloat() * j / sides
                val nn = dir * cos(b) + n * sin(b)
                val p = c + dir * radius + nn * thick
                m.vertex(p.x, p.y, p.z, nn.x, nn.y, nn.z)
            }
        }
        for (i in 0 until segs) for (j in 0 until sides) {
            val p = first + i * (sides + 1) + j
            m.quad(p, p + sides + 1, p + sides + 2, p + 1)
        }
    }

    /** A lump (a squashed ball): radius [r] across, [h] high. */
    internal fun blob(m: MeshBuilder, c: V3, r: Float, h: Float) {
        val first = m.count
        val rings = 5
        val segs = 7
        for (i in 0..rings) {
            val th = PI.toFloat() * i / rings
            for (j in 0..segs) {
                val ph = 2f * PI.toFloat() * j / segs
                val x = sin(th) * cos(ph)
                val y = cos(th)
                val z = sin(th) * sin(ph)
                m.vertex(c.x + x * r, c.y + y * h, c.z + z * r, x, y, z)
            }
        }
        for (i in 0 until rings) for (j in 0 until segs) {
            val a = first + i * (segs + 1) + j
            m.quad(a, a + segs + 1, a + segs + 2, a + 1)
        }
    }

    /** A tapering tube from [a] to [b] (no ends). */
    internal fun tube(m: MeshBuilder, a: V3, b: V3, ra: Float, rb: Float, sides: Int) {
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
        while (placed < 12000 && i < 60000) {
            i++
            val x = -14f + 68f * Noise.hash(i, 1, 41)
            // More grass close to the play line, thinning far behind.
            val t = Noise.hash(i, 2, 41)
            val z = if (i % 3 == 0) 4f + 17f * t else 6f - 17f * t * t
            if (field.rocks.any { x > it.left - 0.15 && x < it.right + 0.15 && abs(z) < TOWER_HALF_D + 0.2f }) continue
            if (path(x, z) > 0.35f * Noise.hash(i, 9, 41) + 0.1f || groundAt(x, z) < -0.6f) continue
            // In tufts and patches, with bare stony ground between.
            if (Noise.fbm(x * 0.25f, z * 0.25f, 43) < 0.4f + 0.2f * Noise.hash(i, 3, 41)) continue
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
            val r = 0.34f + 0.3f * dryness
            val g = 0.68f + 0.08f * dryness
            val bl = 0.2f + 0.06f * dryness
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
            val tint = if (layer == 0) floatArrayOf(0.4f, 0.56f, 0.5f) else floatArrayOf(0.5f, 0.6f, 0.78f)
            for (i in 0..cols) {
                val x = -1500f + 3040f * i / cols
                val ridge = 1f - abs(Noise.fbm(x * 0.004f + layer * 9f, layer.toFloat(), 81 + layer, 5) * 2f - 1f)
                val peak = (if (layer == 0) 6f else 16f) + (if (layer == 0) 16f else 42f) * ridge * ridge
                for (f in floatArrayOf(0f, 0.55f, 1f)) {
                    val y = -12f + (peak + 12f) * f
                    // The top leans back, so the slopes face the viewer and the light.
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
