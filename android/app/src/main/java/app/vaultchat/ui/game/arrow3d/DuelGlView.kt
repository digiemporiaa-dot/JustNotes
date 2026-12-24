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
import kotlin.math.sqrt

/** True when this phone can draw the 3D games (OpenGL ES 3.0 or later). */
fun supports3d(context: Context): Boolean {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
    return am.deviceConfigurationInfo.reqGlEsVersion >= 0x30000
}

/** The highest frame rate the game asks the screen for (owner 2026-12-10: 60 to 90). */
const val TARGET_FPS = 90f

/** About this many pixels are drawn; a larger screen is drawn smaller and scaled up, so it stays smooth. */
private const val MAX_PIXELS = 1_700_000f

/**
 * A 3D game's view (Arrow Duel, owner 2026-12-10; Jet Duel, 2026-12-24): an OpenGL surface that draws continuously, with 4× anti-aliasing where the
 * phone offers it, asking the screen for up to [TARGET_FPS] frames a second while it is shown.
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
                setEGLContextClientVersion(3)
                setEGLConfigChooser(MsaaChooser())
                preserveEGLContextOnPause = true
                setRenderer(DuelRenderer(state))
                renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                addOnLayoutChangeListener { v, l, t, r, b, _, _, _, _ ->
                    val w = r - l
                    val h = b - t
                    if (w <= 0 || h <= 0 || (w == state.viewWidth && h == state.viewHeight)) return@addOnLayoutChangeListener
                    state.viewWidth = w
                    state.viewHeight = h
                    val k = minOf(1f, sqrt(MAX_PIXELS / (w.toFloat() * h)))
                    (v as GLSurfaceView).holder.setFixedSize((w * k).roundToInt(), (h * k).roundToInt())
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
    // Pause drawing with the app; ask the screen for its fastest mode up to 90 Hz while the game is shown.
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
            viewRef.view?.onPause()
            viewRef.view = null
        }
    }
}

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
