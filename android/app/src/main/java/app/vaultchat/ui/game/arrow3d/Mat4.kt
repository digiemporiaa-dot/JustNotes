package app.vaultchat.ui.game.arrow3d

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * 4 × 4 matrices for the 3D Arrow Duel (owner 2026-12-10), column-major like OpenGL: element (row r, column c) is at
 * index c * 4 + r. Plain Kotlin (no Android), so the scene can be built and checked on a plain JVM.
 */
object Mat4 {
    fun identity(): FloatArray = FloatArray(16).also { it[0] = 1f; it[5] = 1f; it[10] = 1f; it[15] = 1f }

    /** [a] × [b]. */
    fun mul(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (c in 0 until 4) for (r in 0 until 4) {
            var s = 0f
            for (k in 0 until 4) s += a[k * 4 + r] * b[c * 4 + k]
            out[c * 4 + r] = s
        }
        return out
    }

    fun translation(x: Float, y: Float, z: Float): FloatArray = identity().also { it[12] = x; it[13] = y; it[14] = z }

    fun scale(x: Float, y: Float, z: Float): FloatArray = FloatArray(16).also { it[0] = x; it[5] = y; it[10] = z; it[15] = 1f }

    fun rotationY(a: Float): FloatArray = identity().also {
        val c = cos(a)
        val s = sin(a)
        it[0] = c; it[2] = -s; it[8] = s; it[10] = c
    }

    fun rotationZ(a: Float): FloatArray = identity().also {
        val c = cos(a)
        val s = sin(a)
        it[0] = c; it[1] = s; it[4] = -s; it[5] = c
    }

    fun rotationX(a: Float): FloatArray = identity().also {
        val c = cos(a)
        val s = sin(a)
        it[5] = c; it[6] = s; it[9] = -s; it[10] = c
    }

    /** A right-handed perspective projection, [fovY] in radians. */
    fun perspective(fovY: Float, aspect: Float, near: Float, far: Float): FloatArray {
        val f = 1f / tan(fovY / 2f)
        return FloatArray(16).also {
            it[0] = f / aspect
            it[5] = f
            it[10] = (far + near) / (near - far)
            it[11] = -1f
            it[14] = 2f * far * near / (near - far)
        }
    }

    /** A perspective projection of the window [l]..[r], [b]..[t] on the near plane [n] (an off-centre frustum). */
    fun frustum(l: Float, r: Float, b: Float, t: Float, n: Float, f: Float): FloatArray = FloatArray(16).also {
        it[0] = 2f * n / (r - l)
        it[5] = 2f * n / (t - b)
        it[8] = (r + l) / (r - l)
        it[9] = (t + b) / (t - b)
        it[10] = -(f + n) / (f - n)
        it[11] = -1f
        it[14] = -2f * f * n / (f - n)
    }

    /** An orthographic projection of the box [l]..[r], [b]..[t], [n]..[f] (distances along −z). */
    fun ortho(l: Float, r: Float, b: Float, t: Float, n: Float, f: Float): FloatArray = FloatArray(16).also {
        it[0] = 2f / (r - l)
        it[5] = 2f / (t - b)
        it[10] = -2f / (f - n)
        it[12] = -(r + l) / (r - l)
        it[13] = -(t + b) / (t - b)
        it[14] = -(f + n) / (f - n)
        it[15] = 1f
    }

    /** A camera at [eye] looking at [at] with [up] roughly up. */
    fun lookAt(eye: V3, at: V3, up: V3): FloatArray {
        val f = (at - eye).unit()
        val s = f.cross(up).unit()
        val u = s.cross(f)
        return FloatArray(16).also {
            it[0] = s.x; it[4] = s.y; it[8] = s.z
            it[1] = u.x; it[5] = u.y; it[9] = u.z
            it[2] = -f.x; it[6] = -f.y; it[10] = -f.z
            it[12] = -s.dot(eye); it[13] = -u.dot(eye); it[14] = f.dot(eye)
            it[15] = 1f
        }
    }

    /**
     * A model matrix that maps the unit shape along +z (0..1) onto the segment [a]..[b], [rx] and [ry] wide across it.
     * [roll] turns it about its own axis.
     */
    fun along(a: V3, b: V3, rx: Float, ry: Float = rx, roll: Float = 0f): FloatArray {
        val d = b - a
        val len = d.length()
        val z = if (len < 1e-6f) V3(0f, 0f, 1f) else d / len
        // Any axis not along z for the cross products.
        val helper = if (kotlin.math.abs(z.y) < 0.95f) V3(0f, 1f, 0f) else V3(1f, 0f, 0f)
        var x = helper.cross(z).unit()
        var y = z.cross(x)
        if (roll != 0f) {
            val c = cos(roll)
            val s = sin(roll)
            val nx = x * c + y * s
            y = y * c - x * s
            x = nx
        }
        return FloatArray(16).also {
            it[0] = x.x * rx; it[1] = x.y * rx; it[2] = x.z * rx
            it[4] = y.x * ry; it[5] = y.y * ry; it[6] = y.z * ry
            it[8] = d.x; it[9] = d.y; it[10] = d.z
            it[12] = a.x; it[13] = a.y; it[14] = a.z
            it[15] = 1f
        }
    }

    /** The inverse of [m] (general 4 × 4), or the identity when it has none. */
    fun invert(m: FloatArray): FloatArray {
        val inv = FloatArray(16)
        inv[0] = m[5] * m[10] * m[15] - m[5] * m[11] * m[14] - m[9] * m[6] * m[15] + m[9] * m[7] * m[14] + m[13] * m[6] * m[11] - m[13] * m[7] * m[10]
        inv[4] = -m[4] * m[10] * m[15] + m[4] * m[11] * m[14] + m[8] * m[6] * m[15] - m[8] * m[7] * m[14] - m[12] * m[6] * m[11] + m[12] * m[7] * m[10]
        inv[8] = m[4] * m[9] * m[15] - m[4] * m[11] * m[13] - m[8] * m[5] * m[15] + m[8] * m[7] * m[13] + m[12] * m[5] * m[11] - m[12] * m[7] * m[9]
        inv[12] = -m[4] * m[9] * m[14] + m[4] * m[10] * m[13] + m[8] * m[5] * m[14] - m[8] * m[6] * m[13] - m[12] * m[5] * m[10] + m[12] * m[6] * m[9]
        inv[1] = -m[1] * m[10] * m[15] + m[1] * m[11] * m[14] + m[9] * m[2] * m[15] - m[9] * m[3] * m[14] - m[13] * m[2] * m[11] + m[13] * m[3] * m[10]
        inv[5] = m[0] * m[10] * m[15] - m[0] * m[11] * m[14] - m[8] * m[2] * m[15] + m[8] * m[3] * m[14] + m[12] * m[2] * m[11] - m[12] * m[3] * m[10]
        inv[9] = -m[0] * m[9] * m[15] + m[0] * m[11] * m[13] + m[8] * m[1] * m[15] - m[8] * m[3] * m[13] - m[12] * m[1] * m[11] + m[12] * m[3] * m[9]
        inv[13] = m[0] * m[9] * m[14] - m[0] * m[10] * m[13] - m[8] * m[1] * m[14] + m[8] * m[2] * m[13] + m[12] * m[1] * m[10] - m[12] * m[2] * m[9]
        inv[2] = m[1] * m[6] * m[15] - m[1] * m[7] * m[14] - m[5] * m[2] * m[15] + m[5] * m[3] * m[14] + m[13] * m[2] * m[7] - m[13] * m[3] * m[6]
        inv[6] = -m[0] * m[6] * m[15] + m[0] * m[7] * m[14] + m[4] * m[2] * m[15] - m[4] * m[3] * m[14] - m[12] * m[2] * m[7] + m[12] * m[3] * m[6]
        inv[10] = m[0] * m[5] * m[15] - m[0] * m[7] * m[13] - m[4] * m[1] * m[15] + m[4] * m[3] * m[13] + m[12] * m[1] * m[7] - m[12] * m[3] * m[5]
        inv[14] = -m[0] * m[5] * m[14] + m[0] * m[6] * m[13] + m[4] * m[1] * m[14] - m[4] * m[2] * m[13] - m[12] * m[1] * m[6] + m[12] * m[2] * m[5]
        inv[3] = -m[1] * m[6] * m[11] + m[1] * m[7] * m[10] + m[5] * m[2] * m[11] - m[5] * m[3] * m[10] - m[9] * m[2] * m[7] + m[9] * m[3] * m[6]
        inv[7] = m[0] * m[6] * m[11] - m[0] * m[7] * m[10] - m[4] * m[2] * m[11] + m[4] * m[3] * m[10] + m[8] * m[2] * m[7] - m[8] * m[3] * m[6]
        inv[11] = -m[0] * m[5] * m[11] + m[0] * m[7] * m[9] + m[4] * m[1] * m[11] - m[4] * m[3] * m[9] - m[8] * m[1] * m[7] + m[8] * m[3] * m[5]
        inv[15] = m[0] * m[5] * m[10] - m[0] * m[6] * m[9] - m[4] * m[1] * m[10] + m[4] * m[2] * m[9] + m[8] * m[1] * m[6] - m[8] * m[2] * m[5]
        val det = m[0] * inv[0] + m[1] * inv[4] + m[2] * inv[8] + m[3] * inv[12]
        if (kotlin.math.abs(det) < 1e-20f) return identity()
        val k = 1f / det
        for (i in 0 until 16) inv[i] *= k
        return inv
    }

    /** The 3 × 3 matrix for normals under [m]: the inverse transpose of its upper-left part (column-major). */
    fun normalMatrix(m: FloatArray): FloatArray {
        val a = m[0]; val b = m[4]; val c = m[8]
        val d = m[1]; val e = m[5]; val f = m[9]
        val g = m[2]; val h = m[6]; val i = m[10]
        val A = e * i - f * h
        val B = -(d * i - f * g)
        val C = d * h - e * g
        val det = a * A + b * B + c * C
        val k = if (kotlin.math.abs(det) < 1e-20f) 0f else 1f / det
        // The inverse transpose is the cofactor matrix over the determinant; written column by column.
        val c10 = -(b * i - c * h)
        val c11 = a * i - c * g
        val c12 = -(a * h - b * g)
        val c20 = b * f - c * e
        val c21 = -(a * f - c * d)
        val c22 = a * e - b * d
        return floatArrayOf(
            A * k, c10 * k, c20 * k,
            B * k, c11 * k, c21 * k,
            C * k, c12 * k, c22 * k,
        )
    }

    /** [m] applied to the point ([x], [y], [z], 1): the clip-space result. */
    fun transform(m: FloatArray, x: Float, y: Float, z: Float): FloatArray = floatArrayOf(
        m[0] * x + m[4] * y + m[8] * z + m[12],
        m[1] * x + m[5] * y + m[9] * z + m[13],
        m[2] * x + m[6] * y + m[10] * z + m[14],
        m[3] * x + m[7] * y + m[11] * z + m[15],
    )
}

/** A small 3D vector of floats. */
data class V3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(o: V3) = V3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: V3) = V3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Float) = V3(x * k, y * k, z * k)
    operator fun div(k: Float) = V3(x / k, y / k, z / k)
    fun dot(o: V3) = x * o.x + y * o.y + z * o.z
    fun cross(o: V3) = V3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length() = sqrt(dot(this))
    fun unit(): V3 {
        val l = length()
        return if (l < 1e-9f) V3(0f, 1f, 0f) else this / l
    }
}
