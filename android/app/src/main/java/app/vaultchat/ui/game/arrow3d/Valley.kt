package app.vaultchat.ui.game.arrow3d

import app.vaultchat.domain.game.arrow.Field
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * What stands round the towers of the 3D Arrow Duel (owner 2026-12-24, "2nd game bhi kro"): a river, pines
 * on its banks, a far castle with blue roofs, boulders, ivy and doors on the towers. Original scenery made in code. All of
 * it stays behind the play line, or so low in front of it that it never hides an archer: only the rules' rocks stop arrows.
 */
internal object Valley {
    const val WATER_Y = -0.75f

    fun build(field: Field): List<StaticPart> {
        val white = floatArrayOf(1f, 1f, 1f)
        val leaves = MeshBuilder()
        val wood = MeshBuilder()
        val rock = MeshBuilder()
        val far = MeshBuilder()
        val windows = MeshBuilder()
        val iron = MeshBuilder()
        pines(leaves, wood, field)
        boulders(rock, field)
        castle(far, windows)
        field.rocks.forEachIndexed { i, r ->
            ivy(leaves, r.left.toFloat(), r.right.toFloat(), r.top.toFloat(), i)
            if (r.top >= 2.6) door(wood, iron, ((r.left + r.right) / 2).toFloat())
        }
        return listOf(
            StaticPart(water(), Shaders.WATER, floatArrayOf(0.12f, 0.42f, 0.56f), 0.1f, shadow = false, cull = false),
            StaticPart(leaves.build(), Shaders.FOLIAGE, white, 0.85f, shadow = true, cull = false),
            StaticPart(wood.build(), Shaders.WOOD, white, 0.8f, shadow = true, cull = false),
            StaticPart(rock.build(), Shaders.ROCK, white, 0.9f, shadow = true, cull = true),
            StaticPart(far.build(), Shaders.PLAIN, white, 0.95f, shadow = false, cull = false),
            StaticPart(windows.build(), Shaders.PLAIN, floatArrayOf(0.2f, 0.22f, 0.32f), 0.4f, shadow = false, cull = false),
            StaticPart(iron.build(), Shaders.METAL, floatArrayOf(0.3f, 0.3f, 0.33f), 0.45f, shadow = false, cull = false),
        )
    }

    private fun water(): Mesh {
        val b = MeshBuilder()
        val i0 = b.vertex(-260f, WATER_Y, -8f, 0f, 1f, 0f)
        val i1 = b.vertex(300f, WATER_Y, -8f, 0f, 1f, 0f)
        val i2 = b.vertex(300f, WATER_Y, -75f, 0f, 1f, 0f)
        val i3 = b.vertex(-260f, WATER_Y, -75f, 0f, 1f, 0f)
        b.quad(i0, i1, i2, i3)
        return b.build()
    }

    // ---- Pines -----------------------------------------------------------------------------------------------------

    private fun pines(leaves: MeshBuilder, wood: MeshBuilder, field: Field) {
        // The near bank: behind the play, and not right behind the archers' towers, so the archers stand out.
        for (i in 0 until 46) {
            val x = -20f + 80f * Noise.hash(i, 1, 301)
            val z = -6.5f - 4.5f * Noise.hash(i, 2, 301)
            if (field.rocks.take(2).any { abs(x - (it.left + it.right).toFloat() / 2f) < 3.6f }) continue
            pine(leaves, wood, V3(x, Scenery.groundAt(x, z) - 0.1f, z), 2.2f + 2.4f * Noise.hash(i, 3, 301), i, 5, 9)
        }
        // The far bank and up the hills, thicker in some places.
        var placed = 0
        var i = 0
        while (placed < 150 && i < 1500) {
            i++
            val x = -95f + 230f * Noise.hash(i, 4, 301)
            val z = -48f - 60f * Noise.hash(i, 5, 301)
            val y = Scenery.groundAt(x, z)
            if (y < WATER_Y + 0.4f || Noise.fbm(x * 0.05f, z * 0.05f, 303) < 0.48f) continue
            if (abs(x - CASTLE_X) < 16f && z < -80f) continue
            placed++
            pine(leaves, null, V3(x, y - 0.2f, z), 4f + 4.5f * Noise.hash(i, 6, 301), i, 3, 6)
        }
    }

    /** A pine of [tiers] skirts of branches, each with a ragged hem. */
    private fun pine(leaves: MeshBuilder, wood: MeshBuilder?, foot: V3, h: Float, seed: Int, tiers: Int, points: Int) {
        if (wood != null) {
            val first = wood.count
            Scenery.tube(wood, foot, foot + V3(0f, h * 0.4f, 0f), h * 0.035f, h * 0.02f, 6)
            for (i in first until wood.count) wood.setColor(i, 0.3f, 0.22f, 0.17f)
        }
        val tint = 0.8f + 0.4f * Noise.hash(seed, 1, 311)
        val segs = points * 2
        for (t in 0 until tiers) {
            val f = t.toFloat() / tiers
            val y0 = foot.y + h * (0.16f + 0.68f * f)
            val y1 = foot.y + h * (0.16f + 0.68f * f + 0.34f)
            val r = h * 0.23f * (1f - f * 0.72f)
            val turn = Noise.hash(seed, t, 312) * 6f
            val first = leaves.count
            for (j in 0..segs) {
                val a = 2f * PI.toFloat() * j / segs + turn
                val k = if (j % 2 == 0) 1f else 0.7f + 0.12f * Noise.hash(j % segs, t, seed + 313)
                val droop = if (j % 2 == 0) 0.05f * h else 0f
                leaves.vertex(foot.x + cos(a) * r * k, y0 - droop, foot.z + sin(a) * r * k, cos(a), 0.5f, sin(a), 0.3f * tint, 0.56f * tint, 0.3f * tint)
                leaves.vertex(foot.x, y1, foot.z, cos(a) * 0.6f, 0.9f, sin(a) * 0.6f, 0.2f * tint, 0.42f * tint, 0.25f * tint)
            }
            for (j in 0 until segs) leaves.tri(first + j * 2, first + j * 2 + 2, first + j * 2 + 1)
        }
    }

    // ---- Boulders --------------------------------------------------------------------------------------------------

    private fun boulders(m: MeshBuilder, field: Field) {
        for (i in 0 until 54) {
            val x = -14f + 68f * Noise.hash(i, 1, 321)
            val front = i % 3 == 0
            val z = if (front) 9.5f + 4.5f * Noise.hash(i, 2, 321) else -2.6f - 6.5f * Noise.hash(i, 2, 321)
            if (!front && field.rocks.any { x > it.left - 0.8 && x < it.right + 0.8 && z > -3f }) continue
            val r = if (front) 0.25f + 0.3f * Noise.hash(i, 3, 321) else 0.25f + 0.55f * Noise.hash(i, 3, 321) * Noise.hash(i, 4, 321)
            boulder(m, V3(x, Scenery.groundAt(x, z), z), r, r * (if (front) 0.7f else 0.8f), i)
        }
        // Rubble at the towers' feet, at the back corners.
        field.rocks.forEachIndexed { k, r ->
            for (j in 0 until 5) {
                val x = (if (j % 2 == 0) r.left - 0.35 else r.right + 0.35).toFloat() + 0.5f * (Noise.hash(j, k, 322) - 0.5f)
                boulder(m, V3(x, 0f, -1.2f - 0.6f * Noise.hash(j, k, 323)), 0.16f + 0.16f * Noise.hash(j, k, 324), 0.18f, 400 + j + k * 9)
            }
        }
    }

    private fun boulder(m: MeshBuilder, c: V3, r: Float, h: Float, seed: Int) {
        val first = m.count
        val rings = 5
        val segs = 8
        for (i in 0..rings) for (j in 0..segs) {
            val th = PI.toFloat() * i / rings
            val ph = 2f * PI.toFloat() * (j % segs) / segs
            val k = if (i == 0 || i == rings) 1f else 0.75f + 0.45f * Noise.hash(i, j % segs, seed + 331)
            m.vertex(c.x + sin(th) * cos(ph) * r * k, c.y + cos(th) * h * k, c.z + sin(th) * sin(ph) * r * k, 0f, 1f, 0f, 0.64f, 0.62f, 0.6f)
        }
        for (i in 0 until rings) for (j in 0 until segs) {
            val a = first + i * (segs + 1) + j
            m.quad(a, a + segs + 1, a + segs + 2, a + 1)
        }
        m.smoothNormals(first) { p -> p - c }
    }

    // ---- The far castle --------------------------------------------------------------------------------------------

    private const val CASTLE_X = 47f
    private const val CASTLE_Z = -112f

    private fun castle(m: MeshBuilder, windows: MeshBuilder) {
        val base = Scenery.groundAt(CASTLE_X, CASTLE_Z) - 1.5f
        val stone = floatArrayOf(0.82f, 0.78f, 0.72f)
        val roof = floatArrayOf(0.26f, 0.42f, 0.76f)
        fun tower(dx: Float, dz: Float, r: Float, h: Float, spire: Float, seed: Int) {
            val c = V3(CASTLE_X + dx, base, CASTLE_Z + dz)
            val first = m.count
            Scenery.tube(m, c, c + V3(0f, h, 0f), r * 1.06f, r, 12)
            Scenery.tube(m, c + V3(0f, h - 0.2f, 0f), c + V3(0f, h + 0.7f, 0f), r * 1.18f, r * 1.22f, 12)
            for (i in first until m.count) m.setColor(i, stone[0], stone[1], stone[2])
            val top = m.count
            Scenery.tube(m, c + V3(0f, h + 0.7f, 0f), c + V3(0f, h + 0.7f + spire, 0f), r * 1.35f, 0.03f, 12)
            for (i in top until m.count) m.setColor(i, roof[0], roof[1], roof[2])
            var y = 3f
            var k = 0
            while (y < h - 0.8f) {
                if (Noise.hash(seed, k, 341) > 0.35f) window(windows, c.x + r * 0.5f * (Noise.hash(seed, k, 342) - 0.5f), base + y, c.z + r * 1.08f)
                y += 1.9f
                k++
            }
        }
        fun wall(x0: Float, x1: Float, dz: Float, h: Float) {
            Scenery.box(m, CASTLE_X + x0, CASTLE_X + x1, base, base + h, CASTLE_Z + dz - 1f, CASTLE_Z + dz, 0.8f, 1f, stone)
            var x = x0
            while (x < x1 - 0.4f) {
                Scenery.box(m, CASTLE_X + x, CASTLE_X + x + 0.6f, base + h, base + h + 0.6f, CASTLE_Z + dz - 0.4f, CASTLE_Z + dz, 1f, 1f, stone)
                x += 1.2f
            }
        }
        wall(-11f, 11f, 3f, 5.5f)
        tower(-11f, 3f, 1.7f, 8f, 3.4f, 1)
        tower(11f, 3f, 1.7f, 7.2f, 3.2f, 2)
        tower(-4.6f, 0f, 1.6f, 12f, 4.4f, 3)
        tower(4.4f, -1f, 1.9f, 10f, 4f, 4)
        tower(0.4f, -3f, 2.5f, 15.5f, 5.6f, 5)
        // The gate, and windows along the wall.
        Scenery.box(windows, CASTLE_X - 0.8f, CASTLE_X + 0.8f, base + 1.4f, base + 3.4f, CASTLE_Z + 3f, CASTLE_Z + 3.05f, 0.55f, 0.8f, floatArrayOf(1f, 1f, 1f))
        for (k in 0 until 6) window(windows, CASTLE_X - 8.6f + k * 3.4f, base + 4f, CASTLE_Z + 3.05f)
    }

    private fun window(m: MeshBuilder, x: Float, y: Float, z: Float) =
        Scenery.box(m, x - 0.16f, x + 0.16f, y, y + 0.62f, z, z + 0.05f, 0.7f, 1f, floatArrayOf(1f, 1f, 1f))

    // ---- On the towers ---------------------------------------------------------------------------------------------

    /** Ivy climbing two corners of a tower's front. */
    private fun ivy(m: MeshBuilder, l: Float, r: Float, top: Float, index: Int) {
        if (top < 0.9f) return
        for (side in 0..1) {
            val height = (top - 0.35f) * (0.35f + 0.6f * Noise.hash(index, side, 351))
            val corner = if (side == 0) l else r
            val inward = if (side == 0) 1f else -1f
            for (k in 0 until (height * 90).toInt()) {
                val f = Noise.hash(k, side, 352 + index)
                val spread = 0.75f * (1f - f) + 0.12f
                val x = corner + inward * (spread * Noise.hash(k, side, 362 + index) - 0.14f)
                leaf(m, V3(x, height * f, Scenery.TOWER_HALF_D + 0.17f + 0.05f * Noise.hash(k, side, 372 + index)), 0.055f + 0.045f * Noise.hash(k, 3, 382 + index), k + index * 997)
            }
        }
    }

    private fun leaf(m: MeshBuilder, c: V3, r: Float, seed: Int) {
        val a = 2f * PI.toFloat() * Noise.hash(seed, 1, 391)
        val u = V3(cos(a), sin(a), 0.5f * (Noise.hash(seed, 2, 391) - 0.5f)) * r
        val w = V3(-sin(a), cos(a), 0.5f * (Noise.hash(seed, 3, 391) - 0.5f)) * (r * 0.75f)
        val s = 0.65f + 0.6f * Noise.hash(seed, 4, 391)
        val nx = Noise.hash(seed, 5, 391) - 0.5f
        fun p(q: V3) = m.vertex(q.x, q.y, q.z, nx, 0.5f, 0.8f, 0.3f * s, 0.6f * s, 0.2f * s)
        m.quad(p(c - u), p(c - w), p(c + u), p(c + w))
    }

    /** An arched plank door with iron bands at a tower's foot. */
    private fun door(wood: MeshBuilder, iron: MeshBuilder, cx: Float) {
        val z = Scenery.TOWER_HALF_D + 0.07f
        val tint = floatArrayOf(0.62f, 0.4f, 0.23f)
        Scenery.box(wood, cx - 0.36f, cx + 0.36f, 0f, 0.92f, z, z + 0.04f, 0.7f, 1f, tint)
        Scenery.box(wood, cx - 0.27f, cx + 0.27f, 0.92f, 1.08f, z, z + 0.04f, 1f, 1f, tint)
        for (y in floatArrayOf(0.2f, 0.7f)) Scenery.box(iron, cx - 0.37f, cx + 0.37f, y, y + 0.07f, z + 0.03f, z + 0.055f, 1f, 1f, floatArrayOf(1f, 1f, 1f))
        Scenery.blob(iron, V3(cx + 0.24f, 0.5f, z + 0.06f), 0.035f, 0.035f)
    }
}
