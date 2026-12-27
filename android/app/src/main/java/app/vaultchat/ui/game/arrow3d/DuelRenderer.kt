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
        private set
    @Volatile internal var ready: Ready? = null
        private set

    /** Hands over the world of this game; not on the main thread, it takes a moment. */
    fun load(world: World3d<S>) {
        ready = Ready(world)
        scene = world
    }

    val snapshot = AtomicReference<S?>(null)

    /** Set when this phone cannot draw the 3D view (no OpenGL ES 3, a program that will not build): the 2D one is used. */
    @Volatile var failed: Boolean = false

    /** Called on the drawing thread when [failed] becomes true. */
    @Volatile var onFailed: (() -> Unit)? = null

    /** The view's size in pixels (the camera's), which may be larger than what is drawn (see [DuelGlView]). */
    @Volatile var viewWidth: Int = 0
    @Volatile var viewHeight: Int = 0

    /** Set by the view: draws one frame. */
    @Volatile internal var draw: (() -> Unit)? = null

    /**
     * Shows [snapshot]: one picture for each one handed over (2026-12-25). Drawing on its own clock, as before, showed some
     * twice and skipped others, which looks like stutter even at a high frame rate.
     */
    fun show(snapshot: S) {
        this.snapshot.set(snapshot)
        draw?.invoke()
    }
}

/**
 * Draws a 3D game (Arrow Duel, owner 2026-12-10; Jet Duel, 2026-12-24) with OpenGL ES 3.0: a shadow map from its [Look3d]'s sun, the lit scene, the
 * sky, see-through things (ice) and soft points (flames, sparks, mist), in that order. The same passes as the desktop
 * preview the look was checked with.
 *
 * Light on the GPU since 2026-12-25 (owner: "60 frame krna hai smooth"): only the scenery on the screen is drawn ([SplitMesh]),
 * its shadows are kept while the sun's picture stays the same, everything that moves goes in a few draws ([Batches]), and
 * the picture gets fewer pixels when the phone still cannot keep up ([quality]; [onQuality] is told, on the drawing thread).
 */
class DuelRenderer<S : Any>(
    private val state: DuelGlState<S>,
    private val quality: Quality = Quality(),
    private val onQuality: (Int) -> Unit = {},
) : GLSurfaceView.Renderer {
    private class Program(val id: Int, private val names: Map<String, Int>) {
        operator fun get(name: String): Int = names[name] ?: -1
    }

    private class GpuMesh(val vao: Int, val count: Int, val buffers: IntArray, val split: SplitMesh?)

    /** One part of the scenery with the program of its material. */
    private class Still(val draw: Draw, val program: Program)

    private var figures: Program? = null
    private val stills = HashMap<Int, Program>()
    private var shadowStill: Program? = null
    private var shadowMoving: Program? = null
    private var sky: Program? = null
    private var points: Program? = null
    private var meshes: List<GpuMesh> = emptyList()
    private var meshesFor: World3d<S>? = null
    private var scenery: List<Still> = emptyList()
    private var batches: Batches? = null
    private var copiesVbo = 0
    private var copiesBuf: FloatBuffer = floats(1024 * Batches.FLOATS)
    private val stillShadow = IntArray(2)
    private val movingShadow = IntArray(2)

    /** The sun's picture [stillShadow] was drawn with; null: not drawn yet. */
    private var stillShadowFor: FloatArray? = null
    private var noiseTex = 0
    private var surfacesTex = 0
    private var cloudsTex = 0
    private var skyTex = 0
    private var skyLight = FloatArray(27)
    private var fence = 0L
    private var seconds = 0
    private var emptyVao = 0
    private var pointVao = 0
    private var pointVbo = 0
    private var pointBuf: FloatBuffer = floats(8 * 1024)
    private var width = 1
    private var height = 1

    private fun floats(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        // A new context: everything on the GPU is gone.
        meshes = emptyList()
        meshesFor = null
        try {
            stills.clear()
            scenery = emptyList()
            stillShadowFor = null
            fence = 0L
            surfacesTex = 0
            cloudsTex = 0
            skyTex = 0
            figures = program(Shaders.FIGURE_VERTEX, Shaders.FIGURE_FRAGMENT)
            shadowStill = program(Shaders.SHADOW_VERTEX, Shaders.SHADOW_FRAGMENT)
            shadowMoving = program(Shaders.SHADOW_MOVING_VERTEX, Shaders.SHADOW_FRAGMENT)
            sky = program(Shaders.SKY_VERTEX, Shaders.SKY_FRAGMENT)
            points = program(Shaders.POINT_VERTEX, Shaders.POINT_FRAGMENT)
            shadowMap(stillShadow, SHADOW_SIZE, GLES30.GL_DEPTH_COMPONENT24)
            shadowMap(movingShadow, MOVING_SHADOW_SIZE, GLES30.GL_DEPTH_COMPONENT24)
            makeNoise()
            val ids = IntArray(2)
            GLES30.glGenVertexArrays(2, ids, 0)
            emptyVao = ids[0]
            pointVao = ids[1]
            val b = IntArray(2)
            GLES30.glGenBuffers(2, b, 0)
            pointVbo = b[0]
            copiesVbo = b[1]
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
        val scene = state.scene
        val snap = state.snapshot.get()
        if (state.failed || scene == null || snap == null) {
            GLES30.glClearColor(0.02f, 0.025f, 0.04f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
            return
        }
        try {
            if (meshesFor !== scene) upload(scene)
            count()
            val vw = state.viewWidth.takeIf { it > 0 } ?: width
            val vh = state.viewHeight.takeIf { it > 0 } ?: height
            draw(scene.draw(snap, vw.toFloat(), vh.toFloat()), scene.look, height.toFloat() / vh)
            if (fence == 0L) fence = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
        } catch (e: RuntimeException) {
            fail(e)
        }
    }

    /** Counts this frame for [quality]: was the GPU still busy with the last one? */
    private fun count() {
        var late = false
        if (fence != 0L) {
            late = GLES30.glClientWaitSync(fence, 0, 0L) == GLES30.GL_TIMEOUT_EXPIRED
            GLES30.glDeleteSync(fence)
            fence = 0L
        }
        val before = quality.level
        if (!quality.frame(System.nanoTime(), late)) return
        if (quality.level != before) onQuality(quality.level)
        if (++seconds % 5 == 0 || quality.level != before) Log.i(TAG, "${quality.fps} fps at ${width}x$height, level ${quality.level}")
    }

    private fun draw(frame: Frame3d, look: Look3d, pixelScale: Float) {
        val moving = batches ?: return
        moving.build(frame)
        if (copiesBuf.capacity() < moving.copies * Batches.FLOATS) copiesBuf = floats(moving.copies * Batches.FLOATS * 2)
        copiesBuf.clear()
        copiesBuf.put(moving.data, 0, moving.copies * Batches.FLOATS)
        copiesBuf.flip()
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, copiesVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, moving.copies * Batches.FLOATS * 4, copiesBuf, GLES30.GL_STREAM_DRAW)

        // 1. Shadows: depth as the sun sees it. What stands still is drawn again only when the sun's picture moved.
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LESS)
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glEnable(GLES30.GL_POLYGON_OFFSET_FILL)
        GLES30.glPolygonOffset(2f, 4f)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glFrontFace(GLES30.GL_CCW)
        if (stillShadowFor?.contentEquals(frame.lightViewProj) != true) {
            shadowPass(stillShadow, SHADOW_SIZE, shadowStill!!, frame)
            for (s in scenery) if (s.draw.shadow) drawVisible(s.draw.mesh, frame.lightViewProj)
            stillShadowFor = frame.lightViewProj.copyOf()
        }
        shadowPass(movingShadow, MOVING_SHADOW_SIZE, shadowMoving!!, frame)
        for (b in moving.solid) if (b.shadow) drawCopies(b)
        GLES30.glDisable(GLES30.GL_POLYGON_OFFSET_FILL)

        // 2. The scene: what moves is nearest, then the scenery from the towers to the mountains, so little is painted twice.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glClearColor(0.02f, 0.025f, 0.04f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val cam = frame.camera
        GLES30.glFrontFace(if (cam.mirror) GLES30.GL_CW else GLES30.GL_CCW)
        texture(0, stillShadow[0])
        texture(1, movingShadow[0])
        texture(2, noiseTex)
        texture(3, surfacesTex, GLES30.GL_TEXTURE_2D_ARRAY)
        texture(4, skyTex, GLES30.GL_TEXTURE_CUBE_MAP)
        texture(5, cloudsTex)
        val fig = figures!!
        light(fig, frame, look)
        for (b in moving.solid) {
            cull(b.cull)
            drawCopies(b)
        }
        var lit: Program? = null
        for (s in scenery) {
            val p = s.program
            if (p !== lit) light(p, frame, look)
            lit = p
            cull(s.draw.cull)
            GLES30.glUniform3fv(p["uBase"], 1, s.draw.color, 0)
            GLES30.glUniform1f(p["uRough"], s.draw.rough)
            drawVisible(s.draw.mesh, cam.viewProj)
        }

        // 3. The sky, only where nothing else is.
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glDepthMask(false)
        val sk = sky!!
        GLES30.glUseProgram(sk.id)
        GLES30.glUniformMatrix4fv(sk["uInvViewProj"], 1, false, cam.invViewProj, 0)
        GLES30.glUniform3f(sk["uCamPos"], cam.eye.x, cam.eye.y, cam.eye.z)
        air(sk, look)
        GLES30.glUniform1i(sk["uNoise"], 2)
        GLES30.glUniform1i(sk["uClouds"], 5)
        GLES30.glUniform1f(sk["uStars"], look.stars)
        GLES30.glUniform3fv(sk["uCloudShade"], 1, look.cloudShade, 0)
        GLES30.glUniform3fv(sk["uCloud"], 1, look.cloud, 0)
        GLES30.glUniform1f(sk["uTime"], frame.timeS)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glDepthFunc(GLES30.GL_LESS)

        // 4. See-through things, the farthest first.
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        if (moving.clear.isNotEmpty()) {
            GLES30.glUseProgram(fig.id)
            for (b in moving.clear) {
                cull(b.cull)
                drawCopies(b)
            }
        }

        // 5. Soft points.
        val count = frame.particles.count
        if (count > 0) {
            GLES30.glDisable(GLES30.GL_CULL_FACE)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
            val pp = points!!
            GLES30.glUseProgram(pp.id)
            GLES30.glUniformMatrix4fv(pp["uViewProj"], 1, false, cam.viewProj, 0)
            GLES30.glUniform1f(pp["uPointScale"], cam.pointScale * pixelScale)
            if (pointBuf.capacity() < count * 8) pointBuf = floats(count * 8 * 2)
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
        // The depths are not needed any more: phone GPUs then need not write them to memory.
        GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 1, DEPTH, 0)
    }

    private fun texture(unit: Int, id: Int, kind: Int = GLES30.GL_TEXTURE_2D) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(kind, id)
    }

    private fun cull(on: Boolean) = if (on) GLES30.glEnable(GLES30.GL_CULL_FACE) else GLES30.glDisable(GLES30.GL_CULL_FACE)

    private fun shadowPass(map: IntArray, size: Int, p: Program, frame: Frame3d) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, map[1])
        GLES30.glViewport(0, 0, size, size)
        GLES30.glClear(GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glUseProgram(p.id)
        GLES30.glUniformMatrix4fv(p["uLightVP"], 1, false, frame.lightViewProj, 0)
    }

    /** Everything about this frame that a program for things (not the sky) needs. */
    private fun light(p: Program, frame: Frame3d, look: Look3d) {
        val cam = frame.camera
        GLES30.glUseProgram(p.id)
        GLES30.glUniformMatrix4fv(p["uViewProj"], 1, false, cam.viewProj, 0)
        GLES30.glUniformMatrix4fv(p["uLightVP"], 1, false, frame.lightViewProj, 0)
        air(p, look)
        GLES30.glUniform3fv(p["uSunColor"], 1, look.sunColor, 0)
        GLES30.glUniform3fv(p["uSkyLight"], 1, look.skyLight, 0)
        GLES30.glUniform3fv(p["uSh[0]"], 9, skyLight, 0)
        GLES30.glUniform4fv(p["uFeet[0]"], Frame3d.FEET, frame.feet, 0)
        GLES30.glUniform3fv(p["uRim"], 1, look.rim, 0)
        GLES30.glUniform3fv(p["uMist"], 1, look.mist, 0)
        GLES30.glUniform3f(p["uCamPos"], cam.eye.x, cam.eye.y, cam.eye.z)
        GLES30.glUniform1f(p["uFog"], look.fog)
        GLES30.glUniform1f(p["uTime"], frame.timeS)
        GLES30.glUniform1f(p["uShadowTexel"], 1f / SHADOW_SIZE)
        GLES30.glUniform1f(p["uMovingTexel"], 1f / MOVING_SHADOW_SIZE)
        GLES30.glUniform4fv(p["uLightPos[0]"], Shaders.MAX_LIGHTS, frame.lightPos, 0)
        GLES30.glUniform3fv(p["uLightColor[0]"], Shaders.MAX_LIGHTS, frame.lightColor, 0)
        GLES30.glUniform1i(p["uLightCount"], frame.lightCount)
        GLES30.glUniform1i(p["uShadow"], 0)
        GLES30.glUniform1i(p["uShadowMoving"], 1)
        GLES30.glUniform1i(p["uNoise"], 2)
        GLES30.glUniform1i(p["uMaps"], 3)
        GLES30.glUniform1i(p["uEnv"], 4)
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
        GLES30.glUniform2f(p["uGrade"], look.grade.contrast, look.grade.saturation)
        GLES30.glUniform3fv(p["uGradeDark"], 1, look.grade.shadows, 0)
        GLES30.glUniform3fv(p["uGradeLight"], 1, look.grade.lights, 0)
    }

    private fun drawVisible(id: Int, viewProj: FloatArray) {
        val m = meshes.getOrNull(id) ?: return
        val split = m.split ?: return
        GLES30.glBindVertexArray(m.vao)
        split.visible(viewProj) { first, count ->
            GLES30.glDrawElements(GLES30.GL_TRIANGLES, count, GLES30.GL_UNSIGNED_INT, first * 4)
        }
    }

    private fun drawCopies(b: Batch) {
        val m = meshes.getOrNull(b.mesh) ?: return
        GLES30.glBindVertexArray(m.vao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, copiesVbo)
        val stride = Batches.FLOATS * 4
        for (k in 0 until 4) GLES30.glVertexAttribPointer(4 + k, 4, GLES30.GL_FLOAT, false, stride, b.first * stride + k * 16)
        GLES30.glVertexAttribPointer(8, 2, GLES30.GL_FLOAT, false, stride, b.first * stride + 64)
        GLES30.glDrawElementsInstanced(GLES30.GL_TRIANGLES, m.count, GLES30.GL_UNSIGNED_INT, 0, b.count)
    }

    private fun upload(scene: World3d<S>) {
        for (m in meshes) {
            GLES30.glDeleteVertexArrays(1, intArrayOf(m.vao), 0)
            GLES30.glDeleteBuffers(2, m.buffers, 0)
        }
        // The scenery from near to far, each part with its material's program.
        val fixed = scene.scenery.sortedBy { ORDER.indexOf(it.material).let { k -> if (k < 0) ORDER.size else k } }
        scenery = fixed.map { d -> Still(d, stills.getOrPut(d.material) { program(Shaders.fixedVertex(d.material), Shaders.fixedFragment(d.material)) }) }
        val ready = state.ready?.takeIf { it.scene === scene } ?: Ready(scene)
        val moving = ready.batches
        batches = moving
        makePictures(ready)
        stillShadowFor = null
        meshes = moving.all.mapIndexed { id, mesh ->
            val split = ready.splits[id]
            val indices = split?.indices ?: mesh.indices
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
            if (split == null) for (k in 4..8) {
                GLES30.glEnableVertexAttribArray(k)
                GLES30.glVertexAttribDivisor(k, 1)
            }
            val ib = ByteBuffer.allocateDirect(indices.size * 4).order(ByteOrder.nativeOrder())
            ib.asIntBuffer().put(indices)
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, bufs[1])
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 4, ib, GLES30.GL_STATIC_DRAW)
            GLES30.glBindVertexArray(0)
            GpuMesh(vao[0], indices.size, bufs, split)
        }
        meshesFor = scene
    }

    /** The surfaces and the clouds, the same for every game, and the sky of this one (see [Ready]). */
    private fun makePictures(ready: Ready) {
        skyLight = ready.sky.light
        val ids = IntArray(1)
        fun make(kind: Int, wrapT: Int, small: Int): Int {
            GLES30.glGenTextures(1, ids, 0)
            GLES30.glBindTexture(kind, ids[0])
            GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_MIN_FILTER, small)
            GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_WRAP_S, if (kind == GLES30.GL_TEXTURE_CUBE_MAP) GLES30.GL_CLAMP_TO_EDGE else GLES30.GL_REPEAT)
            GLES30.glTexParameteri(kind, GLES30.GL_TEXTURE_WRAP_T, wrapT)
            return ids[0]
        }
        fun bytes(b: ByteArray) = ByteBuffer.allocateDirect(b.size).order(ByteOrder.nativeOrder()).apply { put(b).flip() }
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        if (surfacesTex == 0) {
            val kind = GLES30.GL_TEXTURE_2D_ARRAY
            surfacesTex = make(kind, GLES30.GL_REPEAT, GLES30.GL_LINEAR_MIPMAP_LINEAR)
            val n = Surfaces.SIZE
            GLES30.glTexImage3D(kind, 0, GLES30.GL_RGBA8, n, n, Surfaces.LAYERS, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, bytes(ready.surfaces))
            GLES30.glGenerateMipmap(kind)
            // The ground is seen at a flat angle: sharper there, where the GPU can.
            if (GLES30.glGetString(GLES30.GL_EXTENSIONS)?.contains("texture_filter_anisotropic") == true) GLES30.glTexParameterf(kind, ANISOTROPY, 2f)
        }
        if (cloudsTex == 0) {
            cloudsTex = make(GLES30.GL_TEXTURE_2D, GLES30.GL_CLAMP_TO_EDGE, GLES30.GL_LINEAR)
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RG8, Clouds.WIDTH, Clouds.HEIGHT, 0, GLES30.GL_RG, GLES30.GL_UNSIGNED_BYTE, bytes(ready.clouds))
        }
        if (skyTex != 0) GLES30.glDeleteTextures(1, intArrayOf(skyTex), 0)
        skyTex = make(GLES30.GL_TEXTURE_CUBE_MAP, GLES30.GL_CLAMP_TO_EDGE, GLES30.GL_LINEAR_MIPMAP_LINEAR)
        ready.sky.cube.forEachIndexed { level, light ->
            val n = Sky3d.CUBE shr level
            for (face in 0 until Sky3d.FACES) {
                val b = floats(n * n * 4)
                b.put(light, face * n * n * 4, n * n * 4).flip()
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_CUBE_MAP_POSITIVE_X + face, level, GLES30.GL_RGBA16F, n, n, 0, GLES30.GL_RGBA, GLES30.GL_FLOAT, b)
            }
        }
    }

    private fun makeNoise() {
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        noiseTex = t[0]
        val n = Shaders.NOISE_SIZE
        val bytes = Shaders.noiseTexture()
        val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buf.put(bytes).flip()
        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, noiseTex)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RG8, n, n, 0, GLES30.GL_RG, GLES30.GL_UNSIGNED_BYTE, buf)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
    }

    /** Makes a depth picture of [size] pixels a side: [out] gets its texture and its framebuffer. */
    private fun shadowMap(out: IntArray, size: Int, format: Int) {
        val t = IntArray(1)
        GLES30.glGenTextures(1, t, 0)
        val shadowTex = t[0]
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, shadowTex)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format, size, size)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_MODE, GLES30.GL_COMPARE_REF_TO_TEXTURE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_COMPARE_FUNC, GLES30.GL_LEQUAL)
        val f = IntArray(1)
        GLES30.glGenFramebuffers(1, f, 0)
        val shadowFbo = f[0]
        out[0] = shadowTex
        out[1] = shadowFbo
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
        private const val SHADOW_SIZE = 2048

        /** The shadows of what moves are drawn every frame, so they are coarser. */
        private const val MOVING_SHADOW_SIZE = 1024
        /** GL_TEXTURE_MAX_ANISOTROPY_EXT, which Android's GLES30 does not name. */
        private const val ANISOTROPY = 0x84FE
        private val DEPTH = intArrayOf(GLES30.GL_DEPTH)

        /** The scenery's materials from what is mostly near to what is mostly far. */
        private val ORDER = intArrayOf(
            Shaders.BRICK, Shaders.WOOD, Shaders.METAL, Shaders.GLOW, Shaders.ROCK, Shaders.FOLIAGE, Shaders.GRASS,
            Shaders.TERRAIN, Shaders.PLAIN, Shaders.WATER, Shaders.FAR,
        )
    }
}
