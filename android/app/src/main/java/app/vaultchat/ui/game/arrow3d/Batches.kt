package app.vaultchat.ui.game.arrow3d

import kotlin.math.sqrt

/** Part of a mesh: [count] indices from [first] on, inside the box [lo]..[hi]. */
class Chunk(val first: Int, val count: Int, val lo: FloatArray, val hi: FloatArray)

/**
 * A scenery mesh cut into upright blocks, so only what is on the screen is sent through the GPU (2026-12-25, "60 frame
 * smooth"). The triangles are the same, in another order.
 */
class SplitMesh(val indices: IntArray, val chunks: List<Chunk>) {
    /** Calls [draw] with each run of indices that can be seen through [viewProj]; neighbours go together. */
    inline fun visible(viewProj: FloatArray, draw: (first: Int, count: Int) -> Unit) {
        var first = 0
        var count = 0
        for (c in chunks) {
            if (!inView(c, viewProj)) continue
            if (count > 0 && first + count == c.first) {
                count += c.count
            } else {
                if (count > 0) draw(first, count)
                first = c.first
                count = c.count
            }
        }
        if (count > 0) draw(first, count)
    }

    companion object {
        /** How wide a block is, metres. */
        private const val BLOCK = 8f

        /** Behind this the blocks are the far ones. */
        private const val FAR_Z = -20f

        /** Meshes smaller than this stay whole. */
        private const val SMALL = 900

        /** Room round a box for what the shader moves (grass and leaves in the wind). */
        private const val SWAY = 0.25f

        fun of(mesh: Mesh): SplitMesh {
            val ix = mesh.indices
            val v = mesh.vertices
            val s = Shaders.STRIDE
            val blocks = java.util.TreeMap<Int, MutableList<Int>>()
            var t = 0
            while (t < ix.size) {
                val a = ix[t] * s
                val b = ix[t + 1] * s
                val c = ix[t + 2] * s
                val x = (v[a] + v[b] + v[c]) / 3f
                val z = (v[a + 2] + v[b + 2] + v[c + 2]) / 3f
                val key = if (ix.size < SMALL) 0 else kotlin.math.floor(x / BLOCK).toInt().coerceIn(-8, 20) + (if (z < FAR_Z) 100 else 0)
                blocks.getOrPut(key) { ArrayList() }.add(t)
                t += 3
            }
            val out = IntArray(ix.size)
            var n = 0
            val chunks = blocks.values.map { triangles ->
                val first = n
                val lo = FloatArray(3) { Float.MAX_VALUE }
                val hi = FloatArray(3) { -Float.MAX_VALUE }
                for (tri in triangles) for (k in 0 until 3) {
                    val i = ix[tri + k]
                    out[n++] = i
                    for (d in 0 until 3) {
                        lo[d] = minOf(lo[d], v[i * s + d] - SWAY)
                        hi[d] = maxOf(hi[d], v[i * s + d] + SWAY)
                    }
                }
                Chunk(first, n - first, lo, hi)
            }
            return SplitMesh(out, chunks)
        }

        /** False when the box of [c] lies wholly outside one side of the picture of [m]. */
        fun inView(c: Chunk, m: FloatArray): Boolean {
            var left = 0
            var right = 0
            var under = 0
            var over = 0
            var behind = 0
            for (k in 0 until 8) {
                val x = if (k and 1 == 0) c.lo[0] else c.hi[0]
                val y = if (k and 2 == 0) c.lo[1] else c.hi[1]
                val z = if (k and 4 == 0) c.lo[2] else c.hi[2]
                val cx = m[0] * x + m[4] * y + m[8] * z + m[12]
                val cy = m[1] * x + m[5] * y + m[9] * z + m[13]
                val cw = m[3] * x + m[7] * y + m[11] * z + m[15]
                if (cx < -cw) left++
                if (cx > cw) right++
                if (cy < -cw) under++
                if (cy > cw) over++
                if (cw <= 0f) behind++
            }
            return left < 8 && right < 8 && under < 8 && over < 8 && behind < 8
        }
    }
}

/** What the GPU needs of a [World3d], worked out away from the drawing thread so that the game does not begin with a jerk. */
class Ready(val scene: World3d<*>) {
    val batches = Batches(scene)

    /** The scenery's meshes, cut up, by id. */
    val splits: Map<Int, SplitMesh> = scene.scenery.associate { it.mesh to SplitMesh.of(scene.meshes[it.mesh]) }

    /** The sky as light, and the pictures both games share. */
    val sky = Sky3d(scene.look)
    val clouds: ByteArray = Clouds.picture
    val surfaces: ByteArray = Surfaces.maps

    companion object {
        /** Makes the pictures both games share; as soon as a game's screen opens, so that they do not hold up the game. */
        fun warm() {
            Clouds.picture
            Surfaces.maps
        }
    }
}

/** The longest side of the box round this mesh. */
internal fun Mesh.extent(): Float = (0 until 3).maxOf { d ->
    var lo = Float.MAX_VALUE
    var hi = -Float.MAX_VALUE
    for (i in d until vertices.size step Shaders.STRIDE) {
        lo = minOf(lo, vertices[i])
        hi = maxOf(hi, vertices[i])
    }
    hi - lo
}

/**
 * This mesh with all vertices in the same little cube of side [cell] made one, and the triangles that vanish left out.
 * Vertices that face different ways stay apart, so thin parts keep both their sides.
 */
internal fun Mesh.coarse(cell: Float): Mesh {
    val s = Shaders.STRIDE
    val ids = HashMap<List<Int>, Int>()
    val to = IntArray(vertexCount)
    val sums = ArrayList<FloatArray>()
    val places = HashMap<List<Int>, FloatArray>()
    val place = HashMap<Int, FloatArray>()
    for (i in 0 until vertexCount) {
        val o = i * s
        val key = List(6) { k -> if (k < 3) kotlin.math.floor(vertices[o + k] / cell).toInt() else if (vertices[o + k] < 0f) 0 else 1 }
        to[i] = ids.getOrPut(key) { sums.add(FloatArray(s + 1)); sums.size - 1 }
        val sum = sums[to[i]]
        for (k in 0 until s) sum[k] += vertices[o + k]
        sum[s] += 1f
        // The place is one for the whole cube, whichever way its vertices face: else the shape would crack open.
        val at = places.getOrPut(key.subList(0, 3)) { FloatArray(4) }
        for (k in 0 until 3) at[k] += vertices[o + k]
        at[3] += 1f
        place[to[i]] = at
    }
    val v = FloatArray(sums.size * s)
    sums.forEachIndexed { i, sum ->
        for (k in 0 until s) v[i * s + k] = sum[k] / sum[s]
        val at = place.getValue(i)
        for (k in 0 until 3) v[i * s + k] = at[k] / at[3]
    }
    val out = ArrayList<Int>()
    for (t in indices.indices step 3) {
        val a = to[indices[t]]
        val b = to[indices[t + 1]]
        val c = to[indices[t + 2]]
        if (a != b && b != c && a != c) { out += a; out += b; out += c }
    }
    return Mesh(v, out.toIntArray())
}

/** [count] copies of mesh [mesh], drawn in one go; their places and looks are in [Batches.data] from copy [first] on. */
class Batch(val mesh: Int, val first: Int, val count: Int, val cull: Boolean, val shadow: Boolean)

/**
 * Gathers what moves this frame (the figures, arrows, bullets) into few draws: the same shape many times is one draw. Small
 * round shapes use coarser copies of themselves, chosen by their size on the screen so that it does not show, and what is
 * smaller than a pixel is left out; so do big shapes (a head, hair) while they are small on the screen. [all] is what to give
 * the GPU: the world's meshes, then the coarser ones.
 */
class Batches(scene: World3d<*>) {
    private val meshes = scene.meshes.size

    /** For each of the world's meshes the id of its coarser copy, or -1, and how large it is, metres. */
    private val coarser = IntArray(meshes) { -1 }
    private val extent = FloatArray(meshes)

    val all: List<Mesh> = run {
        val out = ArrayList(scene.meshes)
        out += COARSE
        val still = scene.scenery.map { it.mesh }.toSet()
        scene.meshes.forEachIndexed { id, mesh ->
            if (id in still || mesh.indices.size < DETAILED) return@forEachIndexed
            extent[id] = mesh.extent()
            coarser[id] = out.size
            out += mesh.coarse(extent[id] / CELLS)
        }
        out
    }

    /** [FLOATS] for each copy: three rows of its matrix, colour and roughness, alpha and material. */
    var data = FloatArray(FLOATS * 512)
        private set
    var copies = 0
        private set

    /** The solid things, then the see-through ones, the farthest first. */
    val solid = ArrayList<Batch>()
    val clear = ArrayList<Batch>()

    private val counts = IntArray(all.size * 4)
    private val places = IntArray(all.size * 4)
    private var shapes = IntArray(512)

    fun build(frame: Frame3d) {
        solid.clear()
        clear.clear()
        counts.fill(0)
        val draws = frame.draws
        if (shapes.size < draws.size) shapes = IntArray(draws.size * 2)
        var seeThrough = 0
        for ((i, d) in draws.withIndex()) {
            shapes[i] = if (d.fixed) -1 else shape(d, frame.camera)
            if (shapes[i] < 0) continue
            if (d.alpha < 1f) seeThrough++ else counts[key(shapes[i], d)]++
        }
        var n = 0
        for (k in counts.indices) {
            places[k] = n
            if (counts[k] > 0) solid += Batch(k / 4, n, counts[k], k and 2 != 0, k and 1 != 0)
            n += counts[k]
        }
        copies = n + seeThrough
        if (data.size < copies * FLOATS) data = FloatArray(copies * FLOATS * 2)
        for ((i, d) in draws.withIndex()) {
            if (shapes[i] < 0 || d.alpha < 1f) continue
            write(places[key(shapes[i], d)]++, d)
        }
        if (seeThrough == 0) return
        val ez = frame.camera.eye.z
        for (i in draws.indices.filter { shapes[it] >= 0 && draws[it].alpha < 1f }.sortedByDescending { ez - draws[it].model[14] }) {
            clear += Batch(shapes[i], n, 1, draws[i].cull, false)
            write(n++, draws[i])
        }
    }

    private fun key(shape: Int, d: Draw) = shape * 4 + (if (d.cull) 2 else 0) + (if (d.shadow) 1 else 0)

    /** The mesh to draw [d] with, or -1 for nothing. */
    private fun shape(d: Draw, view: View3d): Int {
        val m = d.model
        if (d.mesh != Scene3d.SPHERE && d.mesh != Scene3d.CYLINDER) {
            if (coarser[d.mesh] < 0) return d.mesh
            val size = extent[d.mesh] * maxOf(length(m, 0), length(m, 4), length(m, 8))
            return if (size * view.pointScale / (view.eye.z - m[14]).coerceAtLeast(0.5f) < SMALL_PIXELS) coarser[d.mesh] else d.mesh
        }
        val across = maxOf(length(m, 0), length(m, 4), if (d.mesh == Scene3d.SPHERE) length(m, 8) else 0f)
        val pixels = across * view.pointScale / (view.eye.z - m[14]).coerceAtLeast(0.5f)
        return if (d.mesh == Scene3d.SPHERE) {
            when {
                pixels < 0.35f -> -1
                pixels < 6f -> meshes + SPHERE_SMALL
                pixels < 20f -> meshes + SPHERE_MIDDLE
                else -> d.mesh
            }
        } else {
            if (pixels < 3f) meshes + CYLINDER_SMALL else d.mesh
        }
    }

    private fun length(m: FloatArray, i: Int) = sqrt(m[i] * m[i] + m[i + 1] * m[i + 1] + m[i + 2] * m[i + 2])

    private fun write(place: Int, d: Draw) {
        val o = place * FLOATS
        val m = d.model
        for (r in 0 until 3) for (c in 0 until 4) data[o + r * 4 + c] = m[c * 4 + r]
        data[o + 12] = d.color[0]
        data[o + 13] = d.color[1]
        data[o + 14] = d.color[2]
        data[o + 15] = d.rough
        data[o + 16] = d.alpha
        data[o + 17] = d.material.toFloat()
    }

    companion object {
        const val FLOATS = 18
        private const val SPHERE_SMALL = 0
        private const val SPHERE_MIDDLE = 1
        private const val CYLINDER_SMALL = 2

        /** Shapes with more indices than this get a coarser copy, [CELLS] steps across, used below [SMALL_PIXELS] pixels. */
        private const val DETAILED = 6_000
        private const val CELLS = 26f
        private const val SMALL_PIXELS = 48f

        /** The coarser round shapes, in the order of their ids. */
        private val COARSE: List<Mesh> by lazy { listOf(Shapes.sphere(8, 5), Shapes.sphere(14, 9), Shapes.cylinder(6)) }
    }
}
