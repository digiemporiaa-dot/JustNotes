package app.vaultchat.ui.wellness

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.SurfaceHolder
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.vaultchat.ui.game.arrow3d.Mat4
import app.vaultchat.ui.game.arrow3d.Shaders
import app.vaultchat.ui.game.arrow3d.supports3d
import app.vaultchat.ui.wellness.body3d.BodyDraw
import app.vaultchat.ui.wellness.body3d.BodyFrame
import app.vaultchat.ui.wellness.body3d.BodyInput
import app.vaultchat.ui.wellness.body3d.BodyMode
import app.vaultchat.ui.wellness.body3d.BodyScene
import app.vaultchat.ui.wellness.body3d.BodyShaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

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
    @Volatile internal var onFailed: (() -> Unit)? = null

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
    val lifecycle = LocalLifecycleOwner.current.lifecycle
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
        val view = remember { arrayOfNulls<GLSurfaceView>(1) }
        DisposableEffect(state) {
            val main = Handler(Looper.getMainLooper())
            state.onFailed = { main.post { use3d = false } }
            onDispose { state.onFailed = null }
        }
        LaunchedEffect(state) { if (state.scene == null) state.scene = withContext(Dispatchers.Default) { SharedBody.get() } }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                GLSurfaceView(ctx).apply {
                    setEGLContextClientVersion(3)
                    setEGLConfigChooser(app.vaultchat.ui.game.arrow3d.MsaaChooser())
                    preserveEGLContextOnPause = true
                    setRenderer(BodyRenderer(state))
                    renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                    addOnLayoutChangeListener { v, l, t, r, b, oldL, oldT, oldR, oldB ->
                        val w = r - l
                        val h = b - t
                        if (w <= 0 || h <= 0 || (w == oldR - oldL && h == oldB - oldT)) return@addOnLayoutChangeListener
                        val k = minOf(1f, sqrt(MAX_PIXELS / (w.toFloat() * h)))
                        val holder: SurfaceHolder = (v as GLSurfaceView).holder
                        holder.setFixedSize((w * k).roundToInt(), (h * k).roundToInt())
                    }
                    view[0] = this
                }
            },
        )
        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> view[0]?.onPause()
                    Lifecycle.Event.ON_RESUME -> view[0]?.onResume()
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            onDispose {
                lifecycle.removeObserver(observer)
                view[0]?.onPause()
                view[0] = null
            }
        }
    }
}

private const val MAX_PIXELS = 1_700_000f

/** Draws [BodyScene]'s frames with OpenGL ES 3.0. */
private class BodyRenderer(private val state: BodyState) : GLSurfaceView.Renderer {
    private class Program(val id: Int) {
        private val places = HashMap<String, Int>()
        operator fun get(name: String): Int = places.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }
    }

    private var width = 1
    private var height = 1
    private var back: Program? = null
    private var body: Program? = null
    private var points: Program? = null
    private var vaos = IntArray(0)
    private var counts = IntArray(0)
    private var loaded: BodyScene? = null
    private var emptyVao = 0
    private var pointVao = 0
    private var pointVbo = 0
    private var pointBuf: FloatBuffer = floats(8 * 256)
    private var failed = false
    private val startNanos = System.nanoTime()
    private var lastNanos = startNanos
    private var shown = -1f
    private var idle = 0f

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        loaded = null
        try {
            back = program(BodyShaders.BACK_VERTEX, BodyShaders.BACK_FRAGMENT)
            body = program(BodyShaders.VERTEX, BodyShaders.FRAGMENT)
            points = program(BodyShaders.POINT_VERTEX, BodyShaders.POINT_FRAGMENT)
            val ids = IntArray(2)
            GLES30.glGenVertexArrays(2, ids, 0)
            emptyVao = ids[0]
            pointVao = ids[1]
            GLES30.glGenBuffers(1, ids, 0)
            pointVbo = ids[0]
            GLES30.glBindVertexArray(pointVao)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pointVbo)
            attributes(32, 3, 1, 4)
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
        if (failed || scene == null) {
            if (state.mode == BodyMode.WATER) GLES30.glClearColor(0.05f, 0.16f, 0.28f, 1f) else GLES30.glClearColor(0.05f, 0.2f, 0.16f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return
        }
        try {
            if (loaded !== scene) upload(scene)
            draw(scene.frame(input(), width.toFloat(), height.toFloat(), state.covered, state.header))
        } catch (e: RuntimeException) {
            fail(e)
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
            val n = f.pointCount * 8
            if (pointBuf.capacity() < n) pointBuf = floats(n * 2)
            pointBuf.clear()
            pointBuf.put(f.points, 0, n)
            pointBuf.flip()
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pointVbo)
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, n * 4, pointBuf, GLES30.GL_STREAM_DRAW)
            GLES30.glBindVertexArray(pointVao)
            GLES30.glDrawArrays(GLES30.GL_POINTS, 0, f.pointCount)
        }
        GLES30.glDepthMask(true)
        GLES30.glBindVertexArray(0)
    }

    private fun draw(p: Program, d: BodyDraw) {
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
        GLES30.glBindVertexArray(vaos[d.mesh])
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, counts[d.mesh], GLES30.GL_UNSIGNED_INT, 0)
    }

    private fun upload(scene: BodyScene) {
        val n = scene.meshes.size
        vaos = IntArray(n)
        counts = IntArray(n)
        GLES30.glGenVertexArrays(n, vaos, 0)
        val buffers = IntArray(n * 2)
        GLES30.glGenBuffers(n * 2, buffers, 0)
        scene.meshes.forEachIndexed { i, mesh ->
            GLES30.glBindVertexArray(vaos[i])
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[i * 2])
            GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.vertices.size * 4, floats(mesh.vertices.size).also { it.put(mesh.vertices).flip() }, GLES30.GL_STATIC_DRAW)
            attributes(Shaders.STRIDE * 4, 3, 3, 3, 1)
            val ix = ByteBuffer.allocateDirect(mesh.indices.size * 4).order(ByteOrder.nativeOrder()).asIntBuffer().also { it.put(mesh.indices).flip() }
            GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, buffers[i * 2 + 1])
            GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, mesh.indices.size * 4, ix, GLES30.GL_STATIC_DRAW)
            counts[i] = mesh.indices.size
        }
        GLES30.glBindVertexArray(0)
        loaded = scene
    }

    /** Float attributes 0, 1, … of [sizes] numbers each, one after the other in every [stride] bytes. */
    private fun attributes(stride: Int, vararg sizes: Int) {
        var at = 0
        sizes.forEachIndexed { i, size ->
            GLES30.glEnableVertexAttribArray(i)
            GLES30.glVertexAttribPointer(i, size, GLES30.GL_FLOAT, false, stride, at)
            at += size * 4
        }
    }

    private fun program(vertex: String, fragment: String): Program {
        val ok = IntArray(1)
        val id = GLES30.glCreateProgram()
        for ((type, source) in listOf(GLES30.GL_VERTEX_SHADER to vertex, GLES30.GL_FRAGMENT_SHADER to fragment)) {
            val s = GLES30.glCreateShader(type)
            GLES30.glShaderSource(s, source)
            GLES30.glCompileShader(s)
            GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "shader: " + GLES30.glGetShaderInfoLog(s) }
            GLES30.glAttachShader(id, s)
            GLES30.glDeleteShader(s)
        }
        GLES30.glLinkProgram(id)
        GLES30.glGetProgramiv(id, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "link: " + GLES30.glGetProgramInfoLog(id) }
        return Program(id)
    }

    private fun fail(e: RuntimeException) {
        Log.w("BodyRenderer", "3D body unavailable", e)
        if (!failed) {
            failed = true
            state.onFailed?.invoke()
        }
    }

    private fun floats(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
}
