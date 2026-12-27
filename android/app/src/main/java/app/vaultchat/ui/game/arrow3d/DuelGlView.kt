package app.vaultchat.ui.game.arrow3d

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.opengl.GLSurfaceView
import android.os.Build
import android.view.Surface
import android.view.SurfaceHolder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import kotlin.math.roundToInt

/** True when this phone can draw the 3D games (OpenGL ES 3.0 or later). */
fun supports3d(context: Context): Boolean {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
    return am.deviceConfigurationInfo.reqGlEsVersion >= 0x30000
}

/** The frame rate the games ask the screen for: 60 (owner 2026-12-25; 60 to 90 before), which more phones can keep up steadily. */
const val TARGET_FPS = 60f

/** A frame sooner than this after the last one is left out, on a screen that stays faster than [TARGET_FPS]. */
const val MIN_FRAME_NS = 10_000_000L

/**
 * A 3D game's view (Arrow Duel, owner 2026-12-10; Jet Duel, 2026-12-24): an OpenGL surface that draws each snapshot it is shown
 * ([DuelGlState.show]), with 4× anti-aliasing where the phone offers it, asking the screen for [TARGET_FPS] frames a second. On a
 * phone that cannot keep that up it draws fewer pixels ([Quality]), and starts the next game that way.
 */
@Composable
fun <S : Any> DuelGlView(state: DuelGlState<S>, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val viewRef = remember3d()
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            GLSurfaceView(ctx).apply {
                val saved = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                var level = saved.getInt(LEVEL, 0)
                fun resize() {
                    val w = state.viewWidth
                    val h = state.viewHeight
                    if (w <= 0 || h <= 0) return
                    val k = Quality.scale(level, w, h)
                    holder.setFixedSize((w * k).roundToInt(), (h * k).roundToInt())
                }
                setEGLContextClientVersion(3)
                setEGLConfigChooser(MsaaChooser())
                preserveEGLContextOnPause = true
                setRenderer(
                    DuelRenderer(state, Quality(level)) { to ->
                        post {
                            level = to
                            saved.edit().putInt(LEVEL, to).apply()
                            resize()
                        }
                    },
                )
                renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                state.draw = ::requestRender
                addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
                    val w = r - l
                    val h = b - t
                    if (w <= 0 || h <= 0 || (w == state.viewWidth && h == state.viewHeight)) return@addOnLayoutChangeListener
                    state.viewWidth = w
                    state.viewHeight = h
                    resize()
                }
                this.holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            h.surface.setFrameRate(TARGET_FPS, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
                        }
                    }
                    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                    override fun surfaceDestroyed(h: SurfaceHolder) = Unit
                })
                viewRef.view = this
            }
        },
    )
    // Pause drawing with the app; ask the screen for its fastest mode up to 60 Hz while the game is shown.
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> viewRef.view?.onPause()
                Lifecycle.Event.ON_RESUME -> viewRef.view?.onResume()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        val activity = context.findActivity()
        val window = activity?.window
        val before = window?.attributes?.preferredDisplayModeId ?: 0
        if (window != null) {
            @Suppress("DEPRECATION")
            val display = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) activity.display else window.windowManager.defaultDisplay
            val current = display?.mode
            val best = display?.supportedModes
                ?.filter { current == null || (it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight) }
                ?.filter { it.refreshRate <= TARGET_FPS + 0.5f }
                ?.maxByOrNull { it.refreshRate }
            if (best != null) window.attributes = window.attributes.also { it.preferredDisplayModeId = best.modeId }
        }
        onDispose {
            lifecycle.removeObserver(observer)
            if (window != null) window.attributes = window.attributes.also { it.preferredDisplayModeId = before }
            state.draw = null
            viewRef.view?.onPause()
            viewRef.view = null
        }
    }
}

private const val PREFS = "games_3d"

/** The [Quality] level this phone keeps up. */
private const val LEVEL = "level"

/** Keeps the surface view for the lifecycle callbacks. */
private class ViewHolder3d {
    var view: GLSurfaceView? = null
}

@Composable
private fun remember3d(): ViewHolder3d = androidx.compose.runtime.remember { ViewHolder3d() }

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** Picks an OpenGL ES 3 config with depth and 4× multisampling, or without multisampling if there is none. */
internal class MsaaChooser : GLSurfaceView.EGLConfigChooser {
    override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
        return pick(egl, display, 4) ?: pick(egl, display, 0) ?: throw IllegalStateException("no OpenGL ES 3 config")
    }

    private fun pick(egl: EGL10, display: EGLDisplay, samples: Int): EGLConfig? {
        val attrs = mutableListOf(
            EGL10.EGL_RED_SIZE, 8,
            EGL10.EGL_GREEN_SIZE, 8,
            EGL10.EGL_BLUE_SIZE, 8,
            EGL10.EGL_DEPTH_SIZE, 24,
            EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        )
        if (samples > 0) attrs += listOf(EGL10.EGL_SAMPLE_BUFFERS, 1, EGL10.EGL_SAMPLES, samples)
        attrs += EGL10.EGL_NONE
        val list = attrs.toIntArray()
        val count = IntArray(1)
        if (!egl.eglChooseConfig(display, list, null, 0, count) || count[0] <= 0) return null
        val configs = arrayOfNulls<EGLConfig>(count[0])
        if (!egl.eglChooseConfig(display, list, configs, count[0], count)) return null
        return configs.firstOrNull()
    }

    companion object {
        /** EGL_OPENGL_ES3_BIT_KHR. */
        const val EGL_OPENGL_ES3_BIT = 0x40
    }
}
