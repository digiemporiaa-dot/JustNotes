package app.vaultchat.ui.game.jet3d

import app.vaultchat.domain.game.Arena
import app.vaultchat.domain.game.Block
import app.vaultchat.ui.game.arrow3d.Mesh
import app.vaultchat.ui.game.arrow3d.MeshBuilder
import app.vaultchat.ui.game.arrow3d.Noise
import app.vaultchat.ui.game.arrow3d.Occlusion
import app.vaultchat.ui.game.arrow3d.Scenery
import app.vaultchat.ui.game.arrow3d.Shaders
import app.vaultchat.ui.game.arrow3d.Solid
import app.vaultchat.ui.game.arrow3d.StaticPart
import app.vaultchat.ui.game.arrow3d.V3
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The dusk valley of the 3D Jet Duel (owner 2026-12-24: "games ko or better kro 3d"; picked the colourful dusk look the 2D
 * game had), built once per game from its [Arena]: grassy ground at a lake between hills, trees, floating rock ledges,
 * wooden crates, brick walls and lanterns. Original scenery made in code; only the screen reads it.
 *
 * The rules play on the plane z = 0 and the camera looks along −z. Every solid block shows its rule's outline at its front;
 * whatever hangs beyond that outline stays behind the play line, so nobody bumps into something they cannot see.
 */
object JetScenery {
    /** The front of the blocks, a little in front of the play line, and their back. */
    const val FRONT = 0.55f
    const val BACK = -1.9f

    /** The front edge of the ground, where it breaks off. */
    private const val CLIFF = 2.6f
    const val WATER_Y = -1.5f

    private val WHITE = floatArrayOf(1f, 1f, 1f)

    /** Where the lanterns glow: on some ledges, at the back, and by both starts. */
    fun lanterns(arena: Arena): List<V3> {
        val out = ArrayList<V3>()
        out += V3(1.4f, LAMP, -1.5f)
        out += V3(Arena.WIDTH.toFloat() - 1.4f, LAMP, -1.5f)
        arena.blocks.forEachIndexed { i, b ->
            if (b.kind == Block.Kind.LEDGE && Noise.hash(i, 1, 201) > 0.35f) {
                val x = (b.left + (b.right - b.left) * (0.2 + 0.6 * Noise.hash(i, 2, 201))).toFloat()
                out += V3(x, b.top.toFloat() + LAMP, -1.45f)
            }
        }
        return out
    }

    /** How high a lantern's light is over what it stands on. */
    private const val LAMP = 1.75f

    fun build(arena: Arena): List<StaticPart> {
        val rock = MeshBuilder()
        val brick = MeshBuilder()
        val wood = MeshBuilder()
        val iron = MeshBuilder()
        val leaves = MeshBuilder()
        val grass = MeshBuilder()
        val glow = MeshBuilder()
        arena.blocks.forEachIndexed { i, b ->
            when (b.kind) {
                Block.Kind.GROUND -> Unit
                Block.Kind.LEDGE -> ledge(rock, leaves, grass, b, i)
                Block.Kind.CRATE -> crate(wood, iron, b)
                Block.Kind.WALL -> wall(brick, leaves, b, i)
            }
        }
        for (l in lanterns(arena)) lantern(iron, glow, l)
        trees(wood, leaves)
        islands(rock, wood, leaves)
        cliff(rock)
        groundGrass(grass, arena)
        val parts = listOf(
            StaticPart(terrain(), Shaders.TERRAIN, WHITE, 0.95f, shadow = false, cull = true),
            StaticPart(mountains(), Shaders.FAR, WHITE, 0.9f, shadow = false, cull = false),
            StaticPart(water(), Shaders.WATER, floatArrayOf(0.12f, 0.2f, 0.32f), 0.1f, shadow = false, cull = false),
            StaticPart(rock.build(), Shaders.ROCK, WHITE, 0.9f, shadow = true, cull = true),
            StaticPart(brick.build(), Shaders.BRICK, WHITE, 0.9f, shadow = true, cull = true),
            StaticPart(wood.build(), Shaders.WOOD, WHITE, 0.75f, shadow = true, cull = false),
            StaticPart(iron.build(), Shaders.METAL, floatArrayOf(0.34f, 0.33f, 0.36f), 0.45f, shadow = true, cull = false),
            StaticPart(leaves.build(), Shaders.FOLIAGE, WHITE, 0.8f, shadow = true, cull = false),
            StaticPart(grass.build(), Shaders.GRASS, WHITE, 0.7f, shadow = false, cull = false),
            StaticPart(glow.build(), Shaders.GLOW, floatArrayOf(1f, 0.72f, 0.36f), 0f, shadow = false, cull = true),
        )
        val solids = arena.blocks.filter { it.kind != Block.Kind.GROUND }.map { Solid(it.left.toFloat(), it.right.toFloat(), it.bottom.toFloat(), it.top.toFloat(), BACK, FRONT) }
        return Occlusion.bake(parts, solids)
    }

    // ---- The ground, the lake and the mountains ---------------------------------------------------------------------

    /** The ground's height: flat where the game is played, down to a lake behind it, hills round the lake. */
    fun groundAt(x: Float, z: Float): Float {
        val behind = Noise.smooth(-2.4f, -9f, z)
        val roll = 1.1f * (Noise.fbm(x * 0.09f, z * 0.09f, 7) - 0.45f)
        val lake = Noise.smooth(-10f, -24f, z) * (1f - Noise.smooth(-95f, -150f, z)) * (1f - Noise.smooth(48f, 82f, kotlin.math.abs(x - 36f)))
        val hills = Noise.smooth(-85f, -190f, z) * (1f + 13f * Noise.fbm(x * 0.012f + 3f, z * 0.012f, 11)) +
            Noise.smooth(46f, 120f, kotlin.math.abs(x - 36f)) * Noise.smooth(-6f, -40f, z) * (2f + 12f * Noise.fbm(x * 0.02f, z * 0.02f, 13))
        return behind * roll - lake * 4.5f + hills
    }

    private fun terrain(): Mesh {
        val xs = ArrayList<Float>()
        var x = -14f
        while (x <= 86f) { xs.add(x); x += 0.8f }
        var step = 0.8f
        var l = -14f
        var r = 86f
        while (l > -420f) { step *= 1.15f; l -= step; r += step; xs.add(0, l); xs.add(r) }
        val zs = ArrayList<Float>()
        var z = CLIFF
        while (z >= -14f) { zs.add(z); z -= 0.6f }
        step = 0.6f
        z = -14f
        while (z > -330f) { step *= 1.12f; z -= step; zs.add(z) }
        val b = MeshBuilder()
        val green = floatArrayOf(0.27f, 0.44f, 0.2f)
        val dry = floatArrayOf(0.42f, 0.45f, 0.21f)
        val soil = floatArrayOf(0.42f, 0.3f, 0.21f)
        // Far hills in the evening's violet.
        val dusk = floatArrayOf(0.3f, 0.22f, 0.36f)
        for (pz in zs) for (px in xs) {
            val y = groundAt(px, pz)
            val e = 0.4f
            val n = V3(groundAt(px - e, pz) - groundAt(px + e, pz), 2f * e, groundAt(px, pz - e) - groundAt(px, pz + e)).unit()
            val p = Noise.smooth(0.4f, 0.7f, Noise.fbm(px * 0.12f, pz * 0.12f, 21))
            // Bare earth at the water's edge.
            val s = Noise.smooth(-0.7f, -1.6f, y)
            val far = Noise.smooth(-20f, -110f, pz) * 0.75f
            val c = FloatArray(3) { k -> (green[k] + (dry[k] - green[k]) * p).let { it + (soil[k] - it) * s }.let { it + (dusk[k] - it) * far } }
            b.vertex(px, y, pz, n.x, n.y, n.z, c[0], c[1], c[2])
        }
        val w = xs.size
        for (i in 0 until zs.size - 1) for (j in 0 until w - 1) {
            val a = i * w + j
            b.quad(a, a + 1, a + w + 1, a + w)
        }
        return b.build()
    }

    /** Where the ground breaks off in front: a rough bank of earth and stone. */
    private fun cliff(b: MeshBuilder) {
        val soil = floatArrayOf(0.5f, 0.36f, 0.27f)
        val first = b.count
        for (i in 0..200) {
            val px = -20f + 112f * i / 200
            for (k in 0..4) {
                val y = -5f * k / 4f
                val shade = 1f - 0.16f * k + 0.18f * (Noise.hash(i, k, 25) - 0.5f)
                val out = CLIFF + 0.9f * (Noise.hash(i, k, 26) - 0.6f) * (if (k == 0) 0f else 1f)
                b.vertex(px, y, out, 0.4f * (Noise.hash(i, k, 27) - 0.5f), 0.1f, 1f, soil[0] * shade, soil[1] * shade, soil[2] * shade)
            }
        }
        for (i in 0 until 200) for (k in 0 until 4) {
            val a = first + i * 5 + k
            b.quad(a, a + 5, a + 6, a + 1)
        }
        b.smoothNormals(first) { V3(0f, 0f, 1f) }
    }

    private fun water(): Mesh {
        val b = MeshBuilder()
        val i0 = b.vertex(-260f, WATER_Y, -8f, 0f, 1f, 0f)
        val i1 = b.vertex(332f, WATER_Y, -8f, 0f, 1f, 0f)
        val i2 = b.vertex(332f, WATER_Y, -230f, 0f, 1f, 0f)
        val i3 = b.vertex(-260f, WATER_Y, -230f, 0f, 1f, 0f)
        b.quad(i0, i1, i2, i3)
        return b.build()
    }

    private fun mountains(): Mesh {
        val b = MeshBuilder()
        for ((layer, z) in listOf(0 to -230f, 1 to -420f)) {
            val first = b.count
            val cols = 220
            val tint = if (layer == 0) floatArrayOf(0.34f, 0.25f, 0.42f) else floatArrayOf(0.46f, 0.34f, 0.52f)
            for (i in 0..cols) {
                val x = -760f + 1600f * i / cols
                val ridge = 1f - kotlin.math.abs(Noise.fbm(x * 0.007f + layer * 9f, layer.toFloat(), 81 + layer, 5) * 2f - 1f)
                val peak = (if (layer == 0) 10f else 26f) + (if (layer == 0) 34f else 74f) * ridge * ridge
                for (f in floatArrayOf(0f, 0.3f, 0.7f, 1f)) {
                    val snow = if (layer == 1 && f == 1f && peak > 66f) 1.7f else 1f
                    val shade = (0.75f + 0.3f * f) * snow
                    b.vertex(x + 5f * (Noise.hash(i, (f * 10).toInt(), 83) - 0.5f), -14f + (peak + 14f) * f, z - 50f * f, 0f, 0.6f, 1f, tint[0] * shade, tint[1] * shade, tint[2] * shade)
                }
            }
            for (i in 0 until cols) for (k in 0 until 3) {
                val a = first + i * 4 + k
                b.quad(a, a + 4, a + 5, a + 1)
            }
        }
        b.smoothNormals { V3(0f, 0.6f, 1f) }
        return b.build()
    }

    // ---- The blocks of the rules -----------------------------------------------------------------------------------

    private val STONE = floatArrayOf(0.52f, 0.47f, 0.54f)
    private val STONE_TRIM = floatArrayOf(0.6f, 0.54f, 0.58f)

    /** A floating slab of rock: its front shows the rule's block, the rest of the rock hangs down behind the play line. */
    private fun ledge(rock: MeshBuilder, leaves: MeshBuilder, grass: MeshBuilder, b: Block, index: Int) {
        val l = b.left.toFloat()
        val r = b.right.toFloat()
        val lo = b.bottom.toFloat()
        val top = b.top.toFloat()
        val w = r - l
        Scenery.box(rock, l, r, lo, top, BACK, FRONT, 0.7f, 1f, STONE)
        // Stones along the front edge, each a little proud of it.
        val n = (w / 0.8f).toInt().coerceAtLeast(3)
        for (k in 0 until n) {
            val x0 = l + w * k / n + 0.03f
            val x1 = l + w * (k + 1) / n - 0.03f
            val out = 0.03f + 0.09f * Noise.hash(index, k, 211)
            val drop = 0.16f + 0.3f * Noise.hash(index, k, 212)
            Scenery.box(rock, x0, x1, top - drop - 0.12f, top - 0.05f, FRONT - 0.1f, FRONT + out, 0.85f, 1.05f, STONE_TRIM)
        }
        // The rock below, behind the play line.
        val lumps = (w / 1.1f).toInt().coerceAtLeast(3)
        for (k in 0 until lumps) {
            val t = (k + 0.5f) / lumps
            val middle = 1f - (2f * t - 1f) * (2f * t - 1f)
            val deep = 0.35f + 1.5f * middle * (0.6f + 0.6f * Noise.hash(index, k, 213))
            stone(rock, V3(l + w * t, lo + 0.1f, -1.45f), 0.55f + 0.35f * w / lumps, deep, 0.5f, index * 31 + k, 0.62f)
        }
        // Bushes at the back, and vines down the front.
        for (k in 0 until (w / 2.2f).toInt() + 1) {
            if (Noise.hash(index, k, 214) < 0.3f) continue
            val x = l + 0.5f + (w - 1f) * Noise.hash(index, k, 215)
            bush(leaves, V3(x, top + 0.1f, -1.5f), 0.26f + 0.24f * Noise.hash(index, k, 216), index * 17 + k)
        }
        for (k in 0 until (w / 1.6f).toInt()) {
            if (Noise.hash(index, k, 217) < 0.45f) continue
            val x = l + 0.2f + (w - 0.4f) * Noise.hash(index, k, 218)
            val len = 0.35f + 0.5f * Noise.hash(index, k, 219)
            for (j in 0 until 6) leaf(leaves, V3(x + 0.05f * sin(j * 2.6f + k), top - len * j / 6f, FRONT + 0.1f), 0.05f - 0.004f * j, 0.8f + 0.3f * Noise.hash(k, j, 220))
        }
        blades(grass, l + 0.05f, r - 0.05f, top, (w * 48).toInt(), index)
    }

    /** A lump of rock: a ball squeezed and pushed about by noise, [r] across, hanging [down] metres. */
    private fun stone(m: MeshBuilder, c: V3, r: Float, down: Float, up: Float, seed: Int, shade: Float) {
        val first = m.count
        val rings = 6
        val segs = 8
        for (i in 0..rings) {
            val th = PI.toFloat() * i / rings
            for (j in 0..segs) {
                val ph = 2f * PI.toFloat() * (j % segs) / segs
                val k = 0.78f + 0.44f * Noise.hash(i * 3, j % segs, seed)
                val pinch = if (i == 0 || i == rings) 1f else k
                val y = cos(th)
                m.vertex(
                    c.x + sin(th) * cos(ph) * r * pinch, c.y + y * (if (y < 0) down else up) * pinch, c.z + sin(th) * sin(ph) * r * 0.75f * pinch,
                    0f, 1f, 0f, STONE[0] * shade, STONE[1] * shade, STONE[2] * shade,
                )
            }
        }
        for (i in 0 until rings) for (j in 0 until segs) {
            val a = first + i * (segs + 1) + j
            m.quad(a, a + segs + 1, a + segs + 2, a + 1)
        }
        m.smoothNormals(first) { p -> p - c }
    }

    private fun crate(wood: MeshBuilder, iron: MeshBuilder, b: Block) {
        val l = b.left.toFloat()
        val r = b.right.toFloat()
        val t = b.top.toFloat()
        val z0 = -1.25f
        val frame = floatArrayOf(0.5f, 0.3f, 0.15f)
        val g = 0.13f
        val o = 0.05f
        Scenery.box(wood, l + o, r - o, 0f, t - o, z0 + o, FRONT - o, 0.8f, 1.05f, floatArrayOf(0.74f, 0.49f, 0.27f))
        // Beams round every edge, and a brace across the front.
        for (y in floatArrayOf(0f, t - g)) {
            Scenery.box(wood, l, r, y, y + g, FRONT - g, FRONT, 0.95f, 1f, frame)
            Scenery.box(wood, l, r, y, y + g, z0, z0 + g, 0.95f, 1f, frame)
            Scenery.box(wood, l, l + g, y, y + g, z0, FRONT, 0.95f, 1f, frame)
            Scenery.box(wood, r - g, r, y, y + g, z0, FRONT, 0.95f, 1f, frame)
        }
        for (x in floatArrayOf(l, r - g)) for (z in floatArrayOf(z0, FRONT - g)) Scenery.box(wood, x, x + g, 0f, t, z, z + g, 0.85f, 1f, frame)
        Scenery.tube(wood, V3(l + g, g, FRONT - 0.04f), V3(r - g, t - g, FRONT - 0.04f), 0.065f, 0.065f, 4)
        for (x in floatArrayOf(l, r)) for (y in floatArrayOf(0.02f, t - 0.18f)) {
            val x0 = if (x == l) l - 0.012f else r - 0.18f
            Scenery.box(iron, x0, x0 + 0.192f, y, y + 0.16f, FRONT - 0.02f, FRONT + 0.015f, 1f, 1f, WHITE)
        }
    }

    private fun wall(brick: MeshBuilder, leaves: MeshBuilder, b: Block, index: Int) {
        val l = b.left.toFloat()
        val r = b.right.toFloat()
        val t = b.top.toFloat()
        Scenery.box(brick, l, r, -0.3f, t, -1.3f, FRONT, 0.75f, 1f, floatArrayOf(0.74f, 0.6f, 0.58f))
        Scenery.box(brick, l - 0.05f, r + 0.05f, t - 0.22f, t, -1.38f, FRONT + 0.07f, 1f, 1.05f, floatArrayOf(0.8f, 0.7f, 0.68f))
        for (k in 0 until 9) {
            val f = Noise.hash(index, k, 221)
            leaf(leaves, V3(l + 0.12f + (r - l) * 0.5f * f, t - 0.15f - 1.5f * Noise.hash(index, k, 222), FRONT + 0.05f), 0.08f + 0.06f * f, 0.9f)
        }
    }

    private fun lantern(iron: MeshBuilder, glow: MeshBuilder, at: V3) {
        val floor = at.y - LAMP
        Scenery.tube(iron, V3(at.x, floor, at.z), V3(at.x, floor + 0.12f, at.z), 0.11f, 0.05f, 8)
        Scenery.tube(iron, V3(at.x, floor + 0.1f, at.z), V3(at.x, at.y - 0.2f, at.z), 0.035f, 0.03f, 6)
        Scenery.box(iron, at.x - 0.13f, at.x + 0.13f, at.y - 0.2f, at.y - 0.16f, at.z - 0.13f, at.z + 0.13f, 1f, 1f, WHITE)
        Scenery.box(glow, at.x - 0.085f, at.x + 0.085f, at.y - 0.16f, at.y + 0.12f, at.z - 0.085f, at.z + 0.085f, 1f, 1f, WHITE)
        for (sx in floatArrayOf(-0.11f, 0.11f)) for (sz in floatArrayOf(-0.11f, 0.11f)) Scenery.tube(iron, V3(at.x + sx, at.y - 0.18f, at.z + sz), V3(at.x + sx, at.y + 0.14f, at.z + sz), 0.012f, 0.012f, 4)
        Scenery.tube(iron, V3(at.x, at.y + 0.12f, at.z), V3(at.x, at.y + 0.3f, at.z), 0.18f, 0.01f, 4)
    }

    // ---- Plants ----------------------------------------------------------------------------------------------------

    private fun leaf(m: MeshBuilder, c: V3, r: Float, shade: Float) {
        val first = m.count
        Scenery.blob(m, c, r, r * 1.1f)
        for (i in first until m.count) m.setColor(i, 0.3f * shade, 0.5f * shade, 0.2f * shade)
    }

    /** A round clump of leaves; [warm] towards autumn. */
    private fun clump(m: MeshBuilder, c: V3, r: Float, seed: Int, warm: Float) {
        val first = m.count
        val rings = 6
        val segs = 8
        for (i in 0..rings) {
            val th = PI.toFloat() * i / rings
            for (j in 0..segs) {
                val ph = 2f * PI.toFloat() * (j % segs) / segs
                val k = if (i == 0 || i == rings) 1f else 0.82f + 0.36f * Noise.hash(i, j % segs, seed)
                val n = V3(sin(th) * cos(ph), cos(th), sin(th) * sin(ph))
                // Darker underneath, warmer at the top.
                val up = 0.55f + 0.45f * (n.y * 0.5f + 0.5f)
                m.vertex(c.x + n.x * r * k, c.y + n.y * r * 0.86f * k, c.z + n.z * r * k, n.x, n.y, n.z, (0.3f + 0.42f * warm) * up, (0.46f - 0.1f * warm) * up, 0.18f * up)
            }
        }
        for (i in 0 until rings) for (j in 0 until segs) {
            val a = first + i * (segs + 1) + j
            m.quad(a, a + segs + 1, a + segs + 2, a + 1)
        }
    }

    private fun bush(m: MeshBuilder, c: V3, r: Float, seed: Int) {
        clump(m, c, r, seed, 0.1f)
        clump(m, c + V3(r * 0.8f, -r * 0.2f, 0.05f), r * 0.7f, seed + 1, 0.25f)
        clump(m, c + V3(-r * 0.75f, -r * 0.25f, 0f), r * 0.65f, seed + 2, 0f)
    }

    private fun tree(wood: MeshBuilder, leaves: MeshBuilder, foot: V3, h: Float, seed: Int) {
        val warm = Noise.hash(seed, 1, 231).let { if (it > 0.6f) it else it * 0.4f }
        val lean = V3((Noise.hash(seed, 2, 231) - 0.5f) * 0.25f * h, h * 0.62f, 0f)
        val crown = foot + lean
        val first = wood.count
        Scenery.tube(wood, foot - V3(0f, 0.3f, 0f), crown, h * 0.05f, h * 0.025f, 7)
        Scenery.tube(wood, foot + lean * 0.6f, crown + V3(h * 0.17f, h * 0.05f, 0f), h * 0.02f, h * 0.01f, 5)
        Scenery.tube(wood, foot + lean * 0.7f, crown + V3(-h * 0.17f, h * 0.02f, 0f), h * 0.02f, h * 0.01f, 5)
        for (i in first until wood.count) wood.setColor(i, 0.4f, 0.27f, 0.2f)
        val r = h * 0.2f
        clump(leaves, crown + V3(0f, r * 0.7f, 0f), r, seed * 7, warm)
        clump(leaves, crown + V3(r * 0.95f, r * 0.05f, r * 0.2f), r * 0.75f, seed * 7 + 1, warm * 0.8f)
        clump(leaves, crown + V3(-r * 0.95f, 0f, r * 0.1f), r * 0.78f, seed * 7 + 2, warm)
        clump(leaves, crown + V3(0f, -r * 0.1f, r * 0.55f), r * 0.7f, seed * 7 + 3, warm * 0.9f)
    }

    private fun trees(wood: MeshBuilder, leaves: MeshBuilder) {
        var placed = 0
        var i = 0
        while (placed < 46 && i < 400) {
            i++
            val x = -22f + 116f * Noise.hash(i, 1, 241)
            val z = -5.5f - 10f * Noise.hash(i, 2, 241)
            val y = groundAt(x, z)
            if (y < -0.9f) continue
            placed++
            tree(wood, leaves, V3(x, y, z), 3f + 3.6f * Noise.hash(i, 3, 241), i)
        }
        for (k in 0 until 40) {
            val x = -8f + 88f * Noise.hash(k, 4, 241)
            val z = -2.9f - 3f * Noise.hash(k, 5, 241)
            bush(leaves, V3(x, groundAt(x, z) + 0.15f, z), 0.3f + 0.35f * Noise.hash(k, 6, 241), k * 5 + 900)
        }
    }

    /** Small islands floating far behind the arena, with trees on them. */
    private fun islands(rock: MeshBuilder, wood: MeshBuilder, leaves: MeshBuilder) {
        for (k in 0 until 9) {
            val c = V3(-24f + 15f * k + 7f * Noise.hash(k, 1, 251), 7f + 24f * Noise.hash(k, 2, 251), -26f - 34f * Noise.hash(k, 3, 251))
            val r = 2.4f + 2.6f * Noise.hash(k, 4, 251)
            stone(rock, c, r, r * 1.5f, r * 0.3f, k + 700, 0.85f)
            stone(rock, c + V3(r * 0.7f, -0.1f, 0.4f), r * 0.55f, r * 0.8f, r * 0.2f, k + 720, 0.85f)
            tree(wood, leaves, c + V3(-r * 0.2f, r * 0.2f, 0.2f), r * 1.1f, k + 800)
            tree(wood, leaves, c + V3(r * 0.45f, r * 0.15f, 0.5f), r * 0.8f, k + 820)
        }
    }

    /** [n] blades of grass on a flat top at height [y]; short in front of the play line, so nobody's feet are hidden. */
    private fun blades(m: MeshBuilder, x0: Float, x1: Float, y: Float, n: Int, seed: Int, zBack: Float = BACK, zFront: Float = FRONT) {
        for (i in 0 until n) {
            val x = x0 + (x1 - x0) * Noise.hash(i, 1, 261 + seed)
            val z = zBack + (zFront - zBack) * Noise.hash(i, 2, 261 + seed)
            blade(m, x, y, z, if (z > -0.4f) 0.07f + 0.07f * Noise.hash(i, 3, 261 + seed) else 0.16f + 0.22f * Noise.hash(i, 3, 261 + seed), i, seed)
        }
    }

    private fun blade(m: MeshBuilder, x: Float, y: Float, z: Float, h: Float, i: Int, seed: Int) {
        val yaw = PI.toFloat() * Noise.hash(i, 4, 261 + seed)
        val ax = cos(yaw)
        val az = sin(yaw) * 0.5f
        val w = 0.03f + 0.02f * Noise.hash(i, 5, 261 + seed)
        val lean = h * (Noise.hash(i, 6, 261 + seed) - 0.4f)
        val dry = Noise.hash(i, 7, 261 + seed)
        val r = 0.3f + 0.26f * dry
        val g = 0.56f + 0.04f * dry
        val b = 0.2f
        val p0 = m.vertex(x - ax * w, y, z - az * w, 0f, 1f, 0.45f, r * 0.8f, g * 0.8f, b * 0.8f, 0.3f)
        val p1 = m.vertex(x + ax * w, y, z + az * w, 0f, 1f, 0.45f, r * 0.8f, g * 0.8f, b * 0.8f, 0.3f)
        val tip = m.vertex(x + lean, y + h, z, 0f, 1f, 0.45f, r * 1.1f, g * 1.1f, b, 1f)
        m.tri(p0, p1, tip)
    }

    private fun groundGrass(m: MeshBuilder, arena: Arena) {
        for (i in 0 until 14000) {
            val x = -14f + 100f * Noise.hash(i, 1, 271)
            val t = Noise.hash(i, 2, 271)
            val z = CLIFF - 9.5f * t * t * 1.4f
            if (z < FRONT + 0.1f && z > BACK && arena.blocks.any { it.kind != Block.Kind.GROUND && it.bottom < 0.1 && x > it.left && x < it.right }) continue
            if (Noise.fbm(x * 0.3f, z * 0.3f, 273) < 0.36f + 0.16f * Noise.hash(i, 3, 271)) continue
            val near = z > -0.6f
            blade(m, x, groundAt(x, z), z, if (near) 0.1f + 0.09f * Noise.hash(i, 4, 271) else 0.2f + 0.34f * Noise.hash(i, 4, 271), i, 9)
        }
    }
}
