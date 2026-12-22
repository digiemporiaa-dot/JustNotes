package app.vaultchat.ui.wellness

import android.opengl.GLES30
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import app.vaultchat.ui.game.arrow3d.Mat4
import app.vaultchat.ui.game.arrow3d.supports3d
import app.vaultchat.ui.wellness.nature3d.ValleyFrame
import app.vaultchat.ui.wellness.nature3d.ValleyScene
import app.vaultchat.ui.wellness.nature3d.ValleyShaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.exp

/** What the sunrise valley shows; written by the screen, read by the drawing thread. */
class NatureState(day: Float) {
    /** The light to glide to: 0 night, about 0.6 the sun coming over the saddle, 1 full day. */
    @Volatile var day = day

    /** How fast it gets there: the share of the way left that is gone after a second. */
    @Volatile var pace = 0.8f

    /** Parts of the view under the controls and under the title, 0..1. */
    @Volatile var covered = 0f
    @Volatile var header = 0.1f

    @Volatile internal var shown = day
    @Volatile internal var scene: ValleyScene? = null
}

/** The valley is the same everywhere, so it is built once per run of the app, off the screen's thread. */
private object SharedValley {
    @Volatile private var scene: ValleyScene? = null

    @Synchronized
    fun get(): ValleyScene = scene ?: ValleyScene().also { scene = it }
}

/** The sunrise valley (D-38) filling [modifier]; on a phone without OpenGL ES 3.0 only its sky's colours. */
@Composable
fun NatureView(state: NatureState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var use3d by remember { mutableStateOf(supports3d(context)) }
    val light = state.day
    val sky = listOf(lerp(Color(0xFF060B1E), Color(0xFF5B9BD5), light), lerp(Color(0xFF1B2348), Color(0xFFFFC98A), light), lerp(Color(0xFF070B14), Color(0xFF6E9B57), light))
    Box(modifier.background(Brush.verticalGradient(sky))) {
        if (!use3d) return@Box
        LaunchedEffect(state) { if (state.scene == null) state.scene = withContext(Dispatchers.Default) { SharedValley.get() } }
        GlSurface({ ValleyRenderer(state) }, MAX_PIXELS, onFailed = { use3d = false }, Modifier.fillMaxSize())
    }
}

/** Fewer than for the body: every pixel of the valley costs more. */
private const val MAX_PIXELS = 1_000_000f

/** Draws [ValleyScene]'s frames: first the world mirrored in the lake, then the world, the water, mist and rays. */
private class ValleyRenderer(private val state: NatureState) : GlScene() {
    private var width = 1
    private var height = 1
    private var sky: GlProgram? = null
    private var world: GlProgram? = null
    private var water: GlProgram? = null
    private var rays: GlProgram? = null
    private var points: GlProgram? = null
    private var dots: GlPoints? = null
    private var emptyVao = 0
    private var loaded: ValleyScene? = null

    /** By material: land, trees, grass, flowers, bird; then the water. */
    private var meshes = emptyList<GlMesh>()
    private val mirror = IntArray(1)
    private val mirrorTexture = IntArray(1)
    private val mirrorDepth = IntArray(1)
    private var mirrorW = 0
    private var mirrorH = 0
    private val startNanos = System.nanoTime()
    private var lastNanos = startNanos
    private var covered = -1f

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        loaded = null
        mirrorW = 0
        attempt {
            sky = GlProgram(ValleyShaders.SKY_VERTEX, ValleyShaders.SKY_FRAGMENT)
            world = GlProgram(ValleyShaders.VERTEX, ValleyShaders.FRAGMENT)
            water = GlProgram(ValleyShaders.WATER_VERTEX, ValleyShaders.WATER_FRAGMENT)
            rays = GlProgram(ValleyShaders.SKY_VERTEX, ValleyShaders.RAYS_FRAGMENT)
            points = GlProgram(ValleyShaders.POINT_VERTEX, ValleyShaders.POINT_FRAGMENT)
            dots = GlPoints()
            emptyVao = IntArray(1).also { GLES30.glGenVertexArrays(1, it, 0) }[0]
            GLES30.glGenFramebuffers(1, mirror, 0)
        }
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w.coerceAtLeast(1)
        height = h.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = System.nanoTime()
        val dt = ((now - lastNanos) / 1e9f).coerceIn(0f, 0.1f)
        lastNanos = now
        state.shown += (state.day - state.shown) * (1f - exp(-dt * state.pace))
        // The view glides when the controls come or go.
        covered = if (covered < 0f) state.covered else covered + (state.covered - covered) * (1f - exp(-dt * 1.6f))
        val scene = state.scene
        if (failed || scene == null) {
            val k = state.shown
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glClearColor(0.05f + 0.4f * k, 0.07f + 0.45f * k, 0.16f + 0.5f * k, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return
        }
        attempt {
            if (loaded !== scene) {
                meshes = listOf(scene.land, scene.trees, scene.meadow, scene.flowers, scene.bird, scene.water).map(::GlMesh)
                loaded = scene
            }
            if (mirrorW != width / 2 || mirrorH != height / 2) makeMirror(width / 2, height / 2)
            val time = (now - startNanos) / 1e9f
            draw(scene.frame(state.shown, time, width.toFloat(), height.toFloat(), covered, state.header), time)
        }
    }

    private fun draw(f: ValleyFrame, time: Float) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, mirror[0])
        GLES30.glViewport(0, 0, mirrorW, mirrorH)
        drawWorld(f, time, mirrored = true)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        drawWorld(f, time, mirrored = false)

        val w = use(water, f, time) ?: return
        GLES30.glUniformMatrix4fv(w["uViewProj"], 1, false, f.viewProj, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, mirrorTexture[0])
        GLES30.glUniform1i(w["uReflection"], 0)
        meshes[WATER].draw()

        // Mist, fireflies and golden dust, then the sun's rays over everything.
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        val p = points ?: return
        GLES30.glUseProgram(p.id)
        GLES30.glUniformMatrix4fv(p["uViewProj"], 1, false, f.viewProj, 0)
        GLES30.glUniform1f(p["uPointScale"], f.pointScale)
        dots?.draw(f.points, f.pointCount)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        val r = use(rays, f, time) ?: return
        GLES30.glUniform2f(r["uSunAt"], f.sunAt[0], f.sunAt[1])
        GLES30.glUniform1f(r["uAspect"], width.toFloat() / height)
        GLES30.glUniform2f(r["uSize"], width.toFloat(), height.toFloat())
        GLES30.glUniformMatrix4fv(r["uInvViewProj"], 1, false, f.inverse, 0)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glDepthMask(true)
        GLES30.glBindVertexArray(0)
    }

    private fun use(p: GlProgram?, f: ValleyFrame, time: Float): GlProgram? {
        if (p == null) return null
        GLES30.glUseProgram(p.id)
        GLES30.glUniform1f(p["uDay"], f.day)
        GLES30.glUniform1f(p["uTime"], time)
        GLES30.glUniform3f(p["uSun"], f.sun.x, f.sun.y, f.sun.z)
        GLES30.glUniform3f(p["uCamPos"], f.eye.x, f.eye.y, f.eye.z)
        return p
    }

    /** Land, trees, birds and sky; the meadow is left out of the mirror, where it cannot be seen. */
    private fun drawWorld(f: ValleyFrame, time: Float, mirrored: Boolean) {
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val w = use(world, f, time) ?: return
        GLES30.glUniformMatrix4fv(w["uViewProj"], 1, false, if (mirrored) f.mirrored else f.viewProj, 0)
        GLES30.glUniform1f(w["uClip"], if (mirrored) -0.05f else -9f)
        GLES30.glUniformMatrix4fv(w["uModel"], 1, false, IDENTITY, 0)
        for (m in ValleyShaders.LAND..(if (mirrored) ValleyShaders.TREE else ValleyShaders.FLOWER)) {
            GLES30.glUniform1i(w["uMaterial"], m)
            meshes[m].draw()
        }
        GLES30.glUniform1i(w["uMaterial"], ValleyShaders.BIRD)
        for (b in f.birds) {
            GLES30.glUniformMatrix4fv(w["uModel"], 1, false, b.model, 0)
            GLES30.glUniform1f(w["uFlap"], b.flap)
            meshes[ValleyShaders.BIRD].draw()
        }
        val s = use(sky, f, time) ?: return
        GLES30.glUniformMatrix4fv(s["uInvViewProj"], 1, false, f.inverse, 0)
        GLES30.glUniform1f(s["uMirror"], if (mirrored) -1f else 1f)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    private fun makeMirror(w: Int, h: Int) {
        mirrorW = w.coerceAtLeast(1)
        mirrorH = h.coerceAtLeast(1)
        GLES30.glDeleteTextures(1, mirrorTexture, 0)
        GLES30.glDeleteRenderbuffers(1, mirrorDepth, 0)
        GLES30.glGenTextures(1, mirrorTexture, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, mirrorTexture[0])
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, mirrorW, mirrorH)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glGenRenderbuffers(1, mirrorDepth, 0)
        GLES30.glBindRenderbuffer(GLES30.GL_RENDERBUFFER, mirrorDepth[0])
        GLES30.glRenderbufferStorage(GLES30.GL_RENDERBUFFER, GLES30.GL_DEPTH_COMPONENT24, mirrorW, mirrorH)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, mirror[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, mirrorTexture[0], 0)
        GLES30.glFramebufferRenderbuffer(GLES30.GL_FRAMEBUFFER, GLES30.GL_DEPTH_ATTACHMENT, GLES30.GL_RENDERBUFFER, mirrorDepth[0])
        val status = GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)
        check(status == GLES30.GL_FRAMEBUFFER_COMPLETE) { "mirror framebuffer: $status" }
    }

    private companion object {
        const val WATER = 5
        val IDENTITY = Mat4.identity()
    }
}
