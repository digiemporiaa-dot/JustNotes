package app.vaultchat.ui.game.arrow3d

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/** A shape ready for the GPU: [Shaders.STRIDE] floats per vertex (position, normal, colour, aux) and triangles. */
class Mesh(val vertices: FloatArray, val indices: IntArray) {
    val vertexCount: Int get() = vertices.size / Shaders.STRIDE
}

/** Builds a [Mesh]. Triangles are turned so their front faces the way their vertices' normals point. */
class MeshBuilder {
    private var v = FloatArray(4096)
    private var vn = 0
    private var ix = IntArray(4096)
    private var inn = 0

    val count: Int get() = vn / Shaders.STRIDE

    fun vertex(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, r: Float = 1f, g: Float = 1f, b: Float = 1f, aux: Float = 0f): Int {
        if (vn + Shaders.STRIDE > v.size) v = v.copyOf(v.size * 2)
        v[vn] = x; v[vn + 1] = y; v[vn + 2] = z
        v[vn + 3] = nx; v[vn + 4] = ny; v[vn + 5] = nz
        v[vn + 6] = r; v[vn + 7] = g; v[vn + 8] = b
        v[vn + 9] = aux
        vn += Shaders.STRIDE
        return count - 1
    }

    fun tri(a: Int, b: Int, c: Int) {
        if (inn + 3 > ix.size) ix = ix.copyOf(ix.size * 2)
        ix[inn] = a; ix[inn + 1] = b; ix[inn + 2] = c
        inn += 3
    }

    fun quad(a: Int, b: Int, c: Int, d: Int) {
        tri(a, b, c)
        tri(a, c, d)
    }

    fun pos(i: Int) = V3(v[i * Shaders.STRIDE], v[i * Shaders.STRIDE + 1], v[i * Shaders.STRIDE + 2])

    fun setColor(i: Int, r: Float, g: Float, b: Float) {
        v[i * Shaders.STRIDE + 6] = r; v[i * Shaders.STRIDE + 7] = g; v[i * Shaders.STRIDE + 8] = b
    }

    fun setNormal(i: Int, n: V3) {
        v[i * Shaders.STRIDE + 3] = n.x; v[i * Shaders.STRIDE + 4] = n.y; v[i * Shaders.STRIDE + 5] = n.z
    }

    /** Smooth normals for the vertices from [fromVertex] on, from their triangles, each face counted the way [outward] says is out at its middle. */
    fun smoothNormals(fromVertex: Int = 0, outward: (V3) -> V3) {
        val acc = FloatArray(count * 3)
        var t = 0
        while (t < inn) {
            val a = ix[t]; val b = ix[t + 1]; val c = ix[t + 2]
            if (a < fromVertex || b < fromVertex || c < fromVertex) {
                t += 3
                continue
            }
            val pa = pos(a); val pb = pos(b); val pc = pos(c)
            var n = (pb - pa).cross(pc - pa)
            if (n.dot(outward((pa + pb + pc) / 3f)) < 0f) n = n * -1f
            for (i in intArrayOf(a, b, c)) {
                acc[i * 3] += n.x; acc[i * 3 + 1] += n.y; acc[i * 3 + 2] += n.z
            }
            t += 3
        }
        for (i in fromVertex until count) {
            val n = V3(acc[i * 3], acc[i * 3 + 1], acc[i * 3 + 2]).unit()
            v[i * Shaders.STRIDE + 3] = n.x; v[i * Shaders.STRIDE + 4] = n.y; v[i * Shaders.STRIDE + 5] = n.z
        }
    }

    /** With [turnFaces] false the triangles stay as they were given, for meshes whose normals mean something else. */
    fun build(turnFaces: Boolean = true): Mesh {
        val out = ix.copyOf(inn)
        if (!turnFaces) return Mesh(v.copyOf(vn), out)
        // Counter-clockwise from the side the normals point to (OpenGL's front).
        var t = 0
        while (t < out.size) {
            val a = out[t]; val b = out[t + 1]; val c = out[t + 2]
            val pa = pos(a)
            val face = (pos(b) - pa).cross(pos(c) - pa)
            val s = Shaders.STRIDE
            val nx = v[a * s + 3] + v[b * s + 3] + v[c * s + 3]
            val ny = v[a * s + 4] + v[b * s + 4] + v[c * s + 4]
            val nz = v[a * s + 5] + v[b * s + 5] + v[c * s + 5]
            if (face.x * nx + face.y * ny + face.z * nz < 0f) {
                out[t + 1] = c
                out[t + 2] = b
            }
            t += 3
        }
        return Mesh(v.copyOf(vn), out)
    }
}

/** The unit shapes the figures and arrows are made of; a model matrix places and stretches each. */
object Shapes {
    /** Radius 1 around the origin. */
    fun sphere(segments: Int = 20, rings: Int = 14): Mesh {
        val b = MeshBuilder()
        for (i in 0..rings) {
            val th = PI.toFloat() * i / rings
            for (j in 0..segments) {
                val ph = 2f * PI.toFloat() * j / segments
                val x = sin(th) * cos(ph)
                val y = cos(th)
                val z = sin(th) * sin(ph)
                b.vertex(x, y, z, x, y, z)
            }
        }
        val w = segments + 1
        for (i in 0 until rings) for (j in 0 until segments) {
            val a = i * w + j
            b.quad(a, a + w, a + w + 1, a + 1)
        }
        return b.build()
    }

    /** Radius 1 around the z axis, from z = 0 to 1, with flat ends. */
    fun cylinder(segments: Int = 14): Mesh {
        val b = MeshBuilder()
        for (j in 0..segments) {
            val a = 2f * PI.toFloat() * j / segments
            val c = cos(a)
            val s = sin(a)
            b.vertex(c, s, 0f, c, s, 0f)
            b.vertex(c, s, 1f, c, s, 0f)
        }
        for (j in 0 until segments) b.quad(j * 2, j * 2 + 2, j * 2 + 3, j * 2 + 1)
        for (end in 0..1) {
            val z = end.toFloat()
            val nz = if (end == 0) -1f else 1f
            val centre = b.vertex(0f, 0f, z, 0f, 0f, nz)
            val first = b.count
            for (j in 0..segments) {
                val a = 2f * PI.toFloat() * j / segments
                b.vertex(cos(a), sin(a), z, 0f, 0f, nz)
            }
            for (j in 0 until segments) b.tri(centre, first + j, first + j + 1)
        }
        return b.build()
    }

    /** Base radius 1 at z = 0, the point at z = 1. */
    fun cone(segments: Int = 14): Mesh {
        val b = MeshBuilder()
        val k = 1f / sqrt(2f)
        for (j in 0 until segments) {
            val a0 = 2f * PI.toFloat() * j / segments
            val a1 = 2f * PI.toFloat() * (j + 1) / segments
            val am = (a0 + a1) / 2f
            val p = b.vertex(cos(a0), sin(a0), 0f, cos(a0) * k, sin(a0) * k, k)
            val q = b.vertex(cos(a1), sin(a1), 0f, cos(a1) * k, sin(a1) * k, k)
            val tip = b.vertex(0f, 0f, 1f, cos(am) * k, sin(am) * k, k)
            b.tri(p, q, tip)
        }
        val centre = b.vertex(0f, 0f, 0f, 0f, 0f, -1f)
        val first = b.count
        for (j in 0..segments) {
            val a = 2f * PI.toFloat() * j / segments
            b.vertex(cos(a), sin(a), 0f, 0f, 0f, -1f)
        }
        for (j in 0 until segments) b.tri(centre, first + j, first + j + 1)
        return b.build()
    }

    /** −0.5..0.5 on each axis. */
    fun box(): Mesh {
        val b = MeshBuilder()
        val faces = listOf(
            V3(1f, 0f, 0f), V3(-1f, 0f, 0f), V3(0f, 1f, 0f), V3(0f, -1f, 0f), V3(0f, 0f, 1f), V3(0f, 0f, -1f),
        )
        for (n in faces) {
            val u = if (abs(n.y) > 0.5f) V3(1f, 0f, 0f) else V3(0f, 1f, 0f)
            val w = n.cross(u)
            val c = n * 0.5f
            val corners = listOf(c - u * 0.5f - w * 0.5f, c + u * 0.5f - w * 0.5f, c + u * 0.5f + w * 0.5f, c - u * 0.5f + w * 0.5f)
            val first = b.count
            for (p in corners) b.vertex(p.x, p.y, p.z, n.x, n.y, n.z)
            b.quad(first, first + 1, first + 2, first + 3)
        }
        return b.build()
    }
}

/** Repeatable value noise for the scenery (the same on every phone and every frame). */
object Noise {
    fun hash(i: Int, j: Int, seed: Int): Float {
        var h = i * 374761393 + j * 668265263 + seed * 1442695041
        h = (h xor (h ushr 13)) * 1274126177
        h = h xor (h ushr 16)
        return (h and 0xFFFFFF) / 16777215f
    }

    fun value(x: Float, y: Float, seed: Int): Float {
        val xi = floor(x).toInt()
        val yi = floor(y).toInt()
        val fx = x - xi
        val fy = y - yi
        val ux = fx * fx * (3f - 2f * fx)
        val uy = fy * fy * (3f - 2f * fy)
        val a = hash(xi, yi, seed)
        val b = hash(xi + 1, yi, seed)
        val c = hash(xi, yi + 1, seed)
        val d = hash(xi + 1, yi + 1, seed)
        return a + (b - a) * ux + (c - a) * uy + (a - b - c + d) * ux * uy
    }

    /** 0..1, [octaves] layers each twice as fine. */
    fun fbm(x: Float, y: Float, seed: Int, octaves: Int = 4): Float {
        var sum = 0f
        var amp = 0.5f
        var total = 0f
        var f = 1f
        for (o in 0 until octaves) {
            sum += value(x * f, y * f, seed + o * 31) * amp
            total += amp
            amp *= 0.5f
            f *= 2.03f
        }
        return sum / total
    }

    fun smooth(e0: Float, e1: Float, x: Float): Float {
        val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
