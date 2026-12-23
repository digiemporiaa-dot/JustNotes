package app.vaultchat.ui.wellness

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.SurfaceHolder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.vaultchat.ui.game.arrow3d.Mesh
import app.vaultchat.ui.game.arrow3d.MsaaChooser
import app.vaultchat.ui.game.arrow3d.Shaders
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A program on the GPU and where its uniforms are. */
internal class GlProgram(vertex: String, fragment: String) {
    val id: Int
    private val places = HashMap<String, Int>()

    init {
        val ok = IntArray(1)
        id = GLES30.glCreateProgram()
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
    }

    operator fun get(name: String): Int = places.getOrPut(name) { GLES30.glGetUniformLocation(id, name) }
}

/** A mesh on the GPU. */
internal class GlMesh(mesh: Mesh) {
    private val vao = IntArray(1)
    private val count = mesh.indices.size

    init {
        val buffers = IntArray(2)
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(2, buffers, 0)
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, buffers[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, mesh.vertices.size * 4, glFloats(mesh.vertices.size).also { it.put(mesh.vertices).flip() }, GLES30.GL_STATIC_DRAW)
        glAttributes(Shaders.STRIDE * 4, 3, 3, 3, 1)
        val ix = ByteBuffer.allocateDirect(count * 4).order(ByteOrder.nativeOrder()).asIntBuffer().also { it.put(mesh.indices).flip() }
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, buffers[1])
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, count * 4, ix, GLES30.GL_STATIC_DRAW)
        GLES30.glBindVertexArray(0)
    }

    fun draw() {
        GLES30.glBindVertexArray(vao[0])
        GLES30.glDrawElements(GLES30.GL_TRIANGLES, count, GLES30.GL_UNSIGNED_INT, 0)
    }
}

/** Soft points, sent anew every frame: 8 floats each (x, y, z, size, r, g, b, a). */
internal class GlPoints {
    private val vao = IntArray(1)
    private val vbo = IntArray(1)
    private var buffer = glFloats(8 * 256)

    init {
        GLES30.glGenVertexArrays(1, vao, 0)
        GLES30.glGenBuffers(1, vbo, 0)
        GLES30.glBindVertexArray(vao[0])
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        glAttributes(32, 3, 1, 4)
        GLES30.glBindVertexArray(0)
    }

    fun draw(points: FloatArray, count: Int) {
        if (count <= 0) return
        val n = count * 8
        if (buffer.capacity() < n) buffer = glFloats(n * 2)
        buffer.clear()
        buffer.put(points, 0, n)
        buffer.flip()
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo[0])
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, n * 4, buffer, GLES30.GL_STREAM_DRAW)
        GLES30.glBindVertexArray(vao[0])
        GLES30.glDrawArrays(GLES30.GL_POINTS, 0, count)
    }
}

/** Float attributes 0, 1, … of [sizes] numbers each, one after the other in every [stride] bytes. */
internal fun glAttributes(stride: Int, vararg sizes: Int) {
    var at = 0
    sizes.forEachIndexed { i, size ->
        GLES30.glEnableVertexAttribArray(i)
        GLES30.glVertexAttribPointer(i, size, GLES30.GL_FLOAT, false, stride, at)
        at += size * 4
    }
}

internal fun glFloats(n: Int): FloatBuffer = ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

/** A renderer that says once when this phone's GPU cannot do it, so the screen can show something plain instead. */
internal abstract class GlScene : GLSurfaceView.Renderer {
    @Volatile var onFailed: (() -> Unit)? = null
    protected var failed = false
        private set

    protected inline fun attempt(what: () -> Unit) {
        try {
            what()
        } catch (e: RuntimeException) {
            fail(e)
        }
    }

    protected fun fail(e: RuntimeException) {
        Log.w("GlScene", "3D view unavailable", e)
        if (!failed) {
            failed = true
            onFailed?.invoke()
        }
    }
}

/**
 * An OpenGL ES 3.0 surface drawing [make]'s scene all the time it is on the screen, with about [maxPixels] pixels at most. While
 * it is not [moving] (hidden under something) the last picture stays and the GPU rests.
 */
@Composable
internal fun GlSurface(make: () -> GlScene, maxPixels: Float, onFailed: () -> Unit, modifier: Modifier = Modifier, moving: Boolean = true) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scene = remember { make() }
    val view = remember { arrayOfNulls<GLSurfaceView>(1) }
    DisposableEffect(scene) {
        val main = Handler(Looper.getMainLooper())
        scene.onFailed = { main.post(onFailed) }
        onDispose { scene.onFailed = null }
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            GLSurfaceView(ctx).apply {
                setEGLContextClientVersion(3)
                setEGLConfigChooser(MsaaChooser())
                preserveEGLContextOnPause = true
                setRenderer(scene)
                renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                addOnLayoutChangeListener { v, l, t, r, b, oldL, oldT, oldR, oldB ->
                    val w = r - l
                    val h = b - t
                    if (w <= 0 || h <= 0 || (w == oldR - oldL && h == oldB - oldT)) return@addOnLayoutChangeListener
                    val k = minOf(1f, sqrt(maxPixels / (w.toFloat() * h)))
                    val holder: SurfaceHolder = (v as GLSurfaceView).holder
                    holder.setFixedSize((w * k).roundToInt(), (h * k).roundToInt())
                }
                view[0] = this
            }
        },
        update = { it.renderMode = if (moving) GLSurfaceView.RENDERMODE_CONTINUOUSLY else GLSurfaceView.RENDERMODE_WHEN_DIRTY },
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
