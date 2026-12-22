package app.vaultchat.ui.wellness

import android.opengl.GLES30
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import app.vaultchat.ui.game.arrow3d.Mat4
import app.vaultchat.ui.game.arrow3d.supports3d
import app.vaultchat.ui.wellness.body3d.BodyDraw
import app.vaultchat.ui.wellness.body3d.BodyFrame
import app.vaultchat.ui.wellness.body3d.BodyInput
import app.vaultchat.ui.wellness.body3d.BodyMode
import app.vaultchat.ui.wellness.body3d.BodyScene
import app.vaultchat.ui.wellness.body3d.BodyShaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** What the 3D body shows; written by the screen, read by the drawing thread. */
class BodyState(val mode: BodyMode) {
    /** Today's share, 0..1. */
    @Volatile internal var target = 0f

    /** The share before the glass or dose now playing, and when it began. */
    @Volatile internal var playing: Playing? = null

    /** Parts of the view under the controls and under the title, 0..1. */
    @Volatile var covered = 0.4f
    @Volatile var header = 0.1f

    /** Turned by the finger, radians. */
    @Volatile internal var turned = 0f
    @Volatile internal var touchedNanos = 0L
    @Volatile internal var scene: BodyScene? = null

    internal class Playing(val from: Float, val startNanos: Long)

    /** The share changed without a glass or dose here (read from the server, or undone): it glides there. */
    fun show(share: Float) {
        target = share.coerceIn(0f, 1f)
    }

    /** A glass was drunk or a dose taken here: play it, ending at [share]. */
    fun play(share: Float) {
        playing = Playing(target, System.nanoTime())
        target = share.coerceIn(0f, 1f)
    }
}

/** The figure is the same everywhere, so it is built once per run of the app (about a third of a second, off the screen's thread). */
private object SharedBody {
    @Volatile private var scene: BodyScene? = null

    @Synchronized
    fun get(): BodyScene = scene ?: BodyScene().also { scene = it }
}

/**
 * The 3D body (D-37) filling [modifier]; a finger sideways turns it. On a phone without OpenGL ES 3.0 only its coloured
 * room is shown, filled up to today's share: the numbers on the screen say the same.
 */
@Composable
fun BodyView(state: BodyState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var use3d by remember { mutableStateOf(supports3d(context)) }
    val room = if (state.mode == BodyMode.WATER) listOf(Color(0xFF14406B), Color(0xFF041125)) else listOf(Color(0xFF1B5A45), Color(0xFF041413))
    Box(
        modifier.background(Brush.verticalGradient(room)).pointerInput(state) {
            detectHorizontalDragGestures { change, dx ->
                change.consume()
                state.turned += dx / size.width * 5f
                state.touchedNanos = System.nanoTime()
            }
        },
    ) {
        if (!use3d) {
            Box(Modifier.fillMaxWidth().fillMaxHeight(state.target).background(Color.White.copy(alpha = 0.08f)))
            return@Box
        }
        LaunchedEffect(state) { if (state.scene == null) state.scene = withContext(Dispatchers.Default) { SharedBody.get() } }
        GlSurface({ BodyRenderer(state) }, MAX_PIXELS, onFailed = { use3d = false }, Modifier.fillMaxSize())
    }
}

private const val MAX_PIXELS = 1_700_000f

/** Draws [BodyScene]'s frames with OpenGL ES 3.0. */
private class BodyRenderer(private val state: BodyState) : GlScene() {
    private var width = 1
    private var height = 1
    private var back: GlProgram? = null
    private var body: GlProgram? = null
    private var points: GlProgram? = null
    private var dots: GlPoints? = null
    private var meshes = emptyList<GlMesh>()
    private var loaded: BodyScene? = null
    private var emptyVao = 0
    private val startNanos = System.nanoTime()
    private var lastNanos = startNanos
    private var shown = -1f
    private var idle = 0f

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        loaded = null
        attempt {
            back = GlProgram(BodyShaders.BACK_VERTEX, BodyShaders.BACK_FRAGMENT)
            body = GlProgram(BodyShaders.VERTEX, BodyShaders.FRAGMENT)
            points = GlProgram(BodyShaders.POINT_VERTEX, BodyShaders.POINT_FRAGMENT)
            dots = GlPoints()
            emptyVao = IntArray(1).also { GLES30.glGenVertexArrays(1, it, 0) }[0]
        }
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w.coerceAtLeast(1)
        height = h.coerceAtLeast(1)
    }

    override fun onDrawFrame(gl: GL10?) {
        val scene = state.scene
        if (failed || scene == null) {
            if (state.mode == BodyMode.WATER) GLES30.glClearColor(0.05f, 0.16f, 0.28f, 1f) else GLES30.glClearColor(0.05f, 0.2f, 0.16f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return
        }
        attempt {
            if (loaded !== scene) {
                meshes = scene.meshes.map(::GlMesh)
                loaded = scene
            }
            draw(scene.frame(input(), width.toFloat(), height.toFloat(), state.covered, state.header))
        }
    }

    private fun input(): BodyInput {
        val now = System.nanoTime()
        val dt = ((now - lastNanos) / 1e9f).coerceIn(0f, 0.1f)
        lastNanos = now
        val target = state.target
        if (shown < 0f) shown = target
        val playing = state.playing
        val since = if (playing == null) null else ((now - playing.startNanos) / 1e9f).takeIf { it < BodyScene.ACTION_S }
        val from: Float
        if (playing != null && since != null) {
            from = playing.from
            shown = target
        } else {
            shown += (target - shown) * (1f - exp(-dt * 3f))
            from = shown
        }
        // Swaying gently by itself; half turned while something is swallowed, so the glass or capsule is seen from the side.
        val touched = (now - state.touchedNanos) / 1e9f < 4f
        val wanted = if (since != null && since < 2.6f) 0.72f else 0.42f * sin((now - startNanos) / 1e9f * 0.35f)
        if (!touched || since != null) idle += (wanted - idle) * (1f - exp(-dt * 2.6f))
        // What the finger turned winds back once it is let go for a while.
        if (!touched) {
            val full = 2f * PI.toFloat()
            var turned = state.turned % full
            if (turned > full / 2f) turned -= full
            if (turned < -full / 2f) turned += full
            state.turned = turned * exp(-dt * 1.6f)
        }
        return BodyInput(state.mode, (now - startNanos) / 1e9f, from, if (since != null) target else shown, since, idle - state.turned)
    }

    private fun draw(f: BodyFrame) {
        GLES30.glViewport(0, 0, width, height)
        GLES30.glColorMask(true, true, true, true)
        GLES30.glDepthMask(true)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        val time = (System.nanoTime() - startNanos) / 1e9f

        // 1. The room.
        val b = back ?: return
        GLES30.glUseProgram(b.id)
        GLES30.glUniform3fv(b["uTop"], 1, f.top, 0)
        GLES30.glUniform3fv(b["uBottom"], 1, f.bottom, 0)
        GLES30.glUniform3fv(b["uAccent"], 1, f.accent, 0)
        GLES30.glUniform2fv(b["uCentre"], 1, f.centre, 0)
        GLES30.glUniform1f(b["uAspect"], width.toFloat() / height)
        GLES30.glUniform1f(b["uTime"], time)
        GLES30.glUniform1f(b["uRipple"], f.ripple)
        GLES30.glUniform1f(b["uPulse"], f.pulse)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        // 2. The body and what is in it, in the order given (from the inside out).
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        val p = body ?: return
        GLES30.glUseProgram(p.id)
        GLES30.glUniformMatrix4fv(p["uViewProj"], 1, false, f.viewProj, 0)
        GLES30.glUniform3f(p["uCamPos"], f.eye.x, f.eye.y, f.eye.z)
        GLES30.glUniform3fv(p["uAccent"], 1, f.accent, 0)
        GLES30.glUniform1f(p["uTime"], time)
        GLES30.glUniform1f(p["uLevel"], f.level)
        GLES30.glUniform1f(p["uSlosh"], f.slosh)
        GLES30.glUniform1f(p["uWave"], f.wave)
        GLES30.glUniform1f(p["uWaveGlow"], f.waveGlow)
        GLES30.glUniform1f(p["uFlow"], f.flow)
        GLES30.glUniform4fv(p["uSpots"], BodyShaders.SPOTS, f.spots, 0)
        GLES30.glUniform3fv(p["uSpotColor"], BodyShaders.SPOTS, f.spotColors, 0)
        for (d in f.draws) draw(p, d)

        // 3. Bubbles and light.
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glColorMask(true, true, true, true)
        if (f.pointCount > 0) {
            val q = points ?: return
            GLES30.glUseProgram(q.id)
            GLES30.glUniformMatrix4fv(q["uViewProj"], 1, false, f.viewProj, 0)
            GLES30.glUniform1f(q["uPointScale"], f.pointScale)
            dots?.draw(f.points, f.pointCount)
        }
        GLES30.glDepthMask(true)
        GLES30.glBindVertexArray(0)
    }

    private fun draw(p: GlProgram, d: BodyDraw) {
        if (d.sides == 0) {
            GLES30.glDisable(GLES30.GL_CULL_FACE)
        } else {
            GLES30.glEnable(GLES30.GL_CULL_FACE)
            GLES30.glCullFace(if (d.sides == 1) GLES30.GL_BACK else GLES30.GL_FRONT)
        }
        GLES30.glDepthMask(d.depthWrite)
        GLES30.glColorMask(d.colorWrite, d.colorWrite, d.colorWrite, d.colorWrite)
        GLES30.glUniformMatrix4fv(p["uModel"], 1, false, d.model, 0)
        GLES30.glUniformMatrix3fv(p["uNormalMat"], 1, false, Mat4.normalMatrix(d.model), 0)
        GLES30.glUniform1i(p["uMaterial"], d.material)
        GLES30.glUniform3fv(p["uColor"], 1, d.color, 0)
        GLES30.glUniform1f(p["uAlpha"], d.alpha)
        GLES30.glUniform1f(p["uInset"], d.inset)
        GLES30.glUniform1f(p["uGlow"], d.glow)
        meshes[d.mesh].draw()
    }
}
