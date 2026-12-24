package app.vaultchat.ui.game.arrow3d

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.atomic.AtomicReference
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

/**
 * What a game screen hands the 3D view: the world of this game and, every frame, a fresh snapshot [S].
 * Written on the main thread, read on the drawing thread.
 */
class DuelGlState<S : Any> {
    @Volatile var scene: World3d<S>? = null
    val snapshot = AtomicReference<S?>(null)

    /** Set when this phone cannot draw the 3D view (no OpenGL ES 3, a program that will not build): the 2D one is used. */
    @Volatile var failed: Boolean = false

    /** Called on the drawing thread when [failed] becomes true. */
    @Volatile var onFailed: (() -> Unit)? = null

    /** The view's size in pixels (the camera's), which may be larger than what is drawn (see [DuelGlView]). */
    @Volatile var viewWidth: Int = 0
    @Volatile var viewHeight: Int = 0
}

/**
 * Draws a 3D game (Arrow Duel, owner 2026-12-10; Jet Duel, 2026-12-24) with OpenGL ES 3.0: a shadow map from its [Look3d]'s sun, the lit scene, the
 * sky, see-through things (ice) and soft points (flames, sparks, mist), in that order. The same passes as the desktop
 * preview the look was checked with.
 */
class DuelRenderer<S : Any>(private val state: DuelGlState<S>) : GLSurfaceView.Renderer {
    private class Program(val id: Int, private val names: Map<String, Int>) {
        operator fun get(name: String): Int = names[name] ?: -1
    }

    private class GpuMesh(val vao: Int, val count: Int, val buffers: IntArray)

    private var lit: Program? = null
    private var shadowProg: Program? = null
    private var sky: Program? = null
    private var points: Program? = null
    private var meshes: List<GpuMesh> = emptyList()
    private var meshesFor: World3d<S>? = null
    private var shadowFbo = 0
    private var shadowTex = 0
    private var emptyVao = 0
    private var pointVao = 0
    private var pointVbo = 0
    private var pointBuf: FloatBuffer = ByteBuffer.allocateDirect(8 * 4 * 1024).order(ByteOrder.nativeOrder()).asFloatBuffer()
    private var width = 1
    private var height = 1
    private val normal = FloatArray(9)

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // A new context: everything on the GPU is gone.
        meshes = emptyList()
        meshesFor = null
        try {
            lit = program(Shaders.LIT_VERTEX, Shaders.LIT_FRAGMENT)
            shadowProg = program(Shaders.SHADOW_VERTEX, Shaders.SHADOW_FRAGMENT)
            sky = program(Shaders.SKY_VERTEX, Shaders.SKY_FRAGMENT)
            points = program(Shaders.POINT_VERTEX, Shaders.POINT_FRAGMENT)
            makeShadowMap()
            val ids = IntArray(2)
            GLES30.glGenVertexArrays(2, ids, 0)
            emptyVao = ids[0]
            pointVao = ids[1]
            val b = IntArray(1)
            GLES30.glGenBuffers(1, b, 0)
            pointVbo = b[0]
            GLES30.glBindVertexArray(pointVao)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pointVbo)
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 32, 0)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 1, GLES30.GL_FLOAT, false, 32, 12)
            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, 32, 16)
            GLES30.glBindVertexArray(0)
        } catch (e: RuntimeException) {
            fail(e)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w.coerceAtLeast(1)
        height = h.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES30.glClearColor(0.02f, 0.025f, 0.04f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        if (state.failed) return
        val scene = state.scene ?: return
        val snap = state.snapshot.get() ?: return
        val lit = lit ?: return
        try {
            if (meshesFor !== scene) upload(scene)
            val vw = state.viewWidth.takeIf { it > 0 } ?: width
            val vh = state.viewHeight.takeIf { it > 0 } ?: height
            draw(scene.draw(snap, vw.toFloat(), vh.toFloat()), scene.look, lit, height.toFloat() / vh)
        } catch (e: RuntimeException) {
            fail(e)
        }
    }

    private fun draw(frame: Frame3d, look: Look3d, lit: Program, pixelScale: Float) {
        // 1. Shadows: depth as the sun sees it.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glViewport(0, 0, SHADOW_SIZE, SHADOW_SIZE)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LESS)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glPolygonOffset(2f, 4f)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glFrontFace(GLES30.GL_CCW)
        val sp = shadowProg!!
        GLES30.glUseProgram(sp.id)
        GLES30.glUniformMatrix4fv(sp["uLightVP"], 1, false, frame.lightViewProj, 0)
        for (d in frame.draws) {
            if (!d.shadow || d.alpha < 1f) continue
            GLES30.glUniformMatrix4fv(sp["uModel"], 1, false, d.model, 0)
            drawMesh(d.mesh)
        }
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)

        // 2. The scene.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val cam = frame.camera
        GLES30.glFrontFace(if (cam.mirror) GLES30.GL_CW else GLES30.GL_CCW)
        GLES30.glUseProgram(lit.id)
        GLES30.glUniformMatrix4fv(lit["uViewProj"], 1, false, cam.viewProj, 0)
        GLES30.glUniformMatrix4fv(lit["uLightVP"], 1, false, frame.lightViewProj, 0)
        air(lit, look)
        GLES30.glUniform3fv(lit["uSunColor"], 1, look.sunColor, 0)
        GLES30.glUniform3fv(lit["uSkyLight"], 1, look.skyLight, 0)
        GLES30.glUniform3fv(lit["uGroundLight"], 1, look.groundLight, 0)
        GLES30.glUniform3fv(lit["uRim"], 1, look.rim, 0)
        GLES30.glUniform3fv(lit["uMist"], 1, look.mist, 0)
        GLES30.glUniform3f(lit["uCamPos"], cam.eye.x, cam.eye.y, cam.eye.z)
        GLES30.glUniform1f(lit["uFog"], look.fog)
        GLES30.glUniform1f(lit["uTime"], frame.timeS)
        GLES30.glUniform1f(lit["uShadowTexel"], 1f / SHADOW_SIZE)
        GLES30.glUniform4fv(lit["uLightPos[0]"], Shaders.MAX_LIGHTS, frame.lightPos, 0)
        GLES30.glUniform3fv(lit["uLightColor[0]"], Shaders.MAX_LIGHTS, frame.lightColor, 0)
        GLES30.glUniform1i(lit["uLightCount"], frame.lightCount)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glUniform1i(lit["uShadow"], 0)
        for (d in frame.draws) if (d.alpha >= 1f) drawLit(lit, d)

        // 3. The sky, only where nothing else is.
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(false)
        val sk = sky!!
        GLES30.glUseProgram(sk.id)
        GLES30.glUniformMatrix4fv(sk["uInvViewProj"], 1, false, cam.invViewProj, 0)
        GLES30.glUniform3f(sk["uCamPos"], cam.eye.x, cam.eye.y, cam.eye.z)
        air(sk, look)
        GLES30.glUniform1f(sk["uStars"], look.stars)
        GLES30.glUniform3fv(sk["uCloud"], 1, look.cloud, 0)
        GLES30.glUniform1f(sk["uTime"], frame.timeS)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glDepthFunc(GLES30.GL_LESS)

        // 4. See-through things, the farthest first.
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        val clear = frame.draws.filter { it.alpha < 1f }
        if (clear.isNotEmpty()) {
            GLES30.glUseProgram(lit.id)
            val ez = cam.eye.z
            for (d in clear.sortedBy { ez - it.model[14] }.asReversed()) drawLit(lit, d)
        }

        // 5. Soft points.
        val count = frame.particles.count
        if (count > 0) {
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            val pp = points!!
            GLES30.glUseProgram(pp.id)
            GLES30.glUniformMatrix4fv(pp["uViewProj"], 1, false, cam.viewProj, 0)
            GLES30.glUniform1f(pp["uPointScale"], cam.pointScale * pixelScale)
            if (pointBuf.capacity() < count * 8) {
                pointBuf = ByteBuffer.allocateDirect(count * 8 * 4 * 2).order(ByteOrder.nativeOrder()).asFloatBuffer()
            }
            pointBuf.clear()
            pointBuf.put(frame.particles.data, 0, count * 8)
            pointBuf.flip()
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pointVbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, count * 8 * 4, pointBuf, GLES30.GL_STREAM_DRAW)
            GLES30.glBindVertexArray(pointVao)
            GLES30.glDrawArrays(GLES30.GL_POINTS, 0, count)
        }
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(0)
    }

    /** The sky's colours, which the sky and everything that fades into it share. */
    private fun air(p: Program, look: Look3d) {
        GLES30.glUniform3f(p["uSunDir"], look.sun.x, look.sun.y, look.sun.z)
        GLES30.glUniform3fv(p["uZenith"], 1, look.zenith, 0)
        GLES30.glUniform3fv(p["uMid"], 1, look.mid, 0)
        GLES30.glUniform3fv(p["uHorizon"], 1, look.horizon, 0)
        GLES30.glUniform3fv(p["uBelow"], 1, look.below, 0)
        GLES30.glUniform3fv(p["uGlow"], 1, look.glow, 0)
        GLES30.glUniform4f(p["uGlowDir"], look.glowDir.x, look.glowDir.y, look.glowDir.z, look.glowPower)
        GLES30.glUniform1f(p["uDisc"], look.disc)
    }

    private fun drawLit(p: Program, d: Draw) {
        if (d.cull) GLES30.glEnable(GLES30.GL_CULL_FACE) else GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glUniformMatrix4fv(p["uModel"], 1, false, d.model, 0)
        Mat4.normalMatrix(d.model).copyInto(normal)
        GLES30.glUniformMatrix3fv(p["uNormalMat"], 1, false, normal, 0)
        GLES30.glUniform3fv(p["uBase"], 1, d.color, 0)
        GLES30.glUniform1f(p["uRough"], d.rough)
        GLES30.glUniform1f(p["uAlpha"], d.alpha)
        GLES30.glUniform1i(p["uMaterial"], d.material)
        drawMesh(d.mesh)
    }

    private fun drawMesh(id: Int) {
        val m = meshes.getOrNull(id) ?: return
        GLES30.glBindVertexArray(m.vao)
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, m.count, GLES30.GL_UNSIGNED_INT, 0)
    }

    private fun upload(scene: World3d<S>) {
        for (m in meshes) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(m.vao), 0)
            GLES30.glDeleteBuffers(2, m.buffers, 0)
        }
        meshes = scene.meshes.map { mesh ->
            val vao = IntArray(1)
            GLES30.glGenVertexArrays(1, vao, 0)
            GLES30.glBindVertexArray(vao[0])
            val bufs = IntArray(2)
            GLES30.glGenBuffers(2, bufs, 0)
            val vb = ByteBuffer.allocateDirect(mesh.vertices.size * 4).order(ByteOrder.nativeOrder())
            vb.asFloatBuffer().put(mesh.vertices)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, bufs[0])
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.vertices.size * 4, vb, GLES30.GL_STATIC_DRAW)
            val stride = Shaders.STRIDE * 4
            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, stride, 0)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, stride, 12)
            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, stride, 24)
            GLES30.glEnableVertexAttribArray(3)
            GLES30.glVertexAttribPointer(3, 1, GLES30.GL_FLOAT, false, stride, 36)
            val ib = ByteBuffer.allocateDirect(mesh.indices.size * 4).order(ByteOrder.nativeOrder())
            ib.asIntBuffer().put(mesh.indices)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, bufs[1])
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.indices.size * 4, ib, GLES30.GL_STATIC_DRAW)
            GLES30.glBindVertexArray(0)
            GpuMesh(vao[0], mesh.indices.size, bufs)
        }
        meshesFor = scene
    }

    private fun makeShadowMap() {
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        shadowTex = t[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_DEPTH_COMPONENT24, SHADOW_SIZE, SHADOW_SIZE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_MODE, GLES30.GL_COMPARE_REF_TO_TEXTURE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_FUNC, GLES30.GL_LEQUAL)
        val f = IntArray(1)
        GLES30.glGenFramebuffers(1, f, 0)
        shadowFbo = f[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, shadowFbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_TEXTURE_2D, shadowTex, 0)
        GLES30.glDrawBuffers(1, intArrayOf(GLES30.GL_NONE), 0)
        GLES30.glReadBuffer(GLES30.GL_NONE)
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        if (status != GLES30.GL_FRAMEBUFFER_COMPLETE) throw IllegalStateException("shadow framebuffer: $status")
    }

    private fun program(vertex: String, fragment: String): Program {
        fun shader(type: Int, src: String): Int {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, src)
            GLES30.glCompileShader(s)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) {
                val log = GLES30.glGetShaderInfoLog(s)
                GLES30.glDeleteShader(s)
                throw IllegalStateException("shader: $log")
            }
            return s
        }
        val vs = shader(GLES30.GL_VERTEX_SHADER, vertex)
        val fs = shader(GLES30.GL_FRAGMENT_SHADER, fragment)
        val p = GLES30.glCreateProgram()
        GLES30.glAttachShader(p, vs)
        GLES30.glAttachShader(p, fs)
        GLES30.glLinkProgram(p)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, ok, 0)
        if (ok[0] == 0) throw IllegalStateException("link: " + GLES30.glGetProgramInfoLog(p))
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val n = IntArray(1)
        GLES30.glGetProgramiv(p, GLES30.GL_ACTIVE_UNIFORMS, n, 0)
        val names = HashMap<String, Int>()
        val len = IntArray(1)
        val size = IntArray(1)
        val type = IntArray(1)
        val buf = ByteArray(128)
        for (i in 0 until n[0]) {
            GLES30.glGetActiveUniform(p, i, buf.size, len, 0, size, 0, type, 0, buf, 0)
            val name = String(buf, 0, len[0])
            names[name] = GLES30.glGetUniformLocation(p, name)
            // Arrays are named "x[0]"; also answer to "x".
            if (name.endsWith("[0]")) names[name.removeSuffix("[0]")] = names.getValue(name)
        }
        return Program(p, names)
    }

    private fun fail(e: RuntimeException) {
        Log.w(TAG, "3D view unavailable; using the 2D one", e)
        if (!state.failed) {
            state.failed = true
            state.onFailed?.invoke()
        }
    }

    companion object {
        private const val TAG = "DuelRenderer"
        const val SHADOW_SIZE = 2048
    }
}
