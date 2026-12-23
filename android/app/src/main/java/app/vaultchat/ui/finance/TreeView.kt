package app.vaultchat.ui.finance

import android.opengl.GLES30
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.sp
import app.vaultchat.ui.finance.tree3d.CoinFlight
import app.vaultchat.ui.finance.tree3d.Flying
import app.vaultchat.ui.finance.tree3d.TreeFrame
import app.vaultchat.ui.finance.tree3d.TreeLook
import app.vaultchat.ui.finance.tree3d.TreeScene
import app.vaultchat.ui.finance.tree3d.TreeShaders
import app.vaultchat.ui.game.arrow3d.supports3d
import app.vaultchat.ui.wellness.GlMesh
import app.vaultchat.ui.wellness.GlPoints
import app.vaultchat.ui.wellness.GlProgram
import app.vaultchat.ui.wellness.GlScene
import app.vaultchat.ui.wellness.GlSurface
import app.vaultchat.ui.wellness.nature3d.ValleyShaders
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.exp

/** What the money tree shows; written by the screen, read by the drawing thread. */
class TreeState {
    /** The tree to grow to. */
    @Volatile var look = SEED

    /** Turned by a finger, in radians. */
    @Volatile var turn = 0f

    /** Shares of the picture under the sheet and under the title, 0..1. */
    @Volatile var covered = 0f
    @Volatile var header = 0.3f

    @Volatile internal var shown = SEED
    @Volatile internal var flights = emptyList<Pair<CoinFlight, Long>>()
    @Volatile internal var scene: TreeScene? = null

    /** Lets coins fly, on top of those still in the air. */
    fun fly(vararg flight: CoinFlight) {
        val now = System.nanoTime()
        flights = (flights.filter { now - it.second < FLIGHT_NANOS } + flight.map { it to now }).takeLast(4)
    }

    internal companion object {
        /** Every tree starts small and grows when the screen opens. */
        val SEED = TreeLook(0.4f, 0.12f, 0f, 0f, 0f, 0f)
        const val FLIGHT_NANOS = 4_000_000_000L
    }
}

/** The tree is the same for everyone, so it is built once per run of the app, off the screen's thread. */
private object SharedTree {
    @Volatile private var scene: TreeScene? = null

    @Synchronized
    fun get(): TreeScene = scene ?: TreeScene().also { scene = it }
}

/** The money tree (D-39) filling [modifier]; on a phone without OpenGL ES 3.0 a plain picture of a tree. */
@Composable
fun TreeView(state: TreeState, moving: Boolean, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var use3d by remember { mutableStateOf(supports3d(context)) }
    Box(modifier.background(Brush.verticalGradient(listOf(Color(0xFF0B2529), Color(0xFF1F4442), Color(0xFFB9853F)))), contentAlignment = Alignment.BottomCenter) {
        if (!use3d) {
            Text("🌳", fontSize = 110.sp, modifier = Modifier.clearAndSetSemantics { })
            return@Box
        }
        LaunchedEffect(state) { if (state.scene == null) state.scene = withContext(Dispatchers.Default) { SharedTree.get() } }
        GlSurface({ TreeRenderer(state) }, MAX_PIXELS, onFailed = { use3d = false }, Modifier.fillMaxSize(), moving)
    }
}

private const val MAX_PIXELS = 1_100_000f

/** Draws [TreeScene]'s frames: island, tree and coins, then the evening sky behind them and the glints over them. */
private class TreeRenderer(private val state: TreeState) : GlScene() {
    private var width = 1
    private var height = 1
    private var sky: GlProgram? = null
    private var world: GlProgram? = null
    private var points: GlProgram? = null
    private var dots: GlPoints? = null
    private var emptyVao = 0
    private var loaded: TreeScene? = null

    /** By material, see [TreeShaders]. */
    private var meshes = emptyList<GlMesh>()
    private val startNanos = System.nanoTime()
    private var lastNanos = startNanos
    private var covered = -1f
    private var header = 0f

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        loaded = null
        attempt {
            sky = GlProgram(TreeShaders.SKY_VERTEX, TreeShaders.SKY_FRAGMENT)
            world = GlProgram(TreeShaders.VERTEX, TreeShaders.FRAGMENT)
            points = GlProgram(ValleyShaders.POINT_VERTEX, ValleyShaders.POINT_FRAGMENT)
            dots = GlPoints()
            emptyVao = IntArray(1).also { GLES30.glGenVertexArrays(1, it, 0) }[0]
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
        val scene = state.scene
        GLES30.glViewport(0, 0, width, height)
        if (failed || scene == null) {
            GLES30.glClearColor(0.05f, 0.16f, 0.17f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return
        }
        state.shown = TreeLook.mix(state.shown, state.look, 1f - exp(-dt * 1.3f))
        // The view glides when the title or the sheet changes its height.
        val near = if (covered < 0f) 1f else 1f - exp(-dt * 3f)
        covered += (state.covered - covered) * near
        header += (state.header - header) * near
        attempt {
            if (loaded !== scene) {
                meshes = listOf(scene.island, scene.wood, scene.leaves, scene.hangingCoins, scene.coin, scene.heap, scene.grass, scene.leaf).map(::GlMesh)
                loaded = scene
            }
            val time = (now - startNanos) / 1e9f
            val flying = state.flights.map { (f, at) -> Flying(f, (now - at) / 1e9f) }
            draw(scene.frame(state.shown, flying, state.turn, time, width.toFloat(), height.toFloat(), covered, header), time)
        }
    }

    private fun use(p: GlProgram?, f: TreeFrame, time: Float): GlProgram? {
        if (p == null) return null
        GLES30.glUseProgram(p.id)
        GLES30.glUniform1f(p["uTime"], time)
        GLES30.glUniform1f(p["uDry"], f.look.dry)
        GLES30.glUniform1f(p["uGlow"], f.look.glow)
        GLES30.glUniform3f(p["uCamPos"], f.eye.x, f.eye.y, f.eye.z)
        return p
    }

    private fun draw(f: TreeFrame, time: Float) {
        GLES30.glDepthMask(true)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        val w = use(world, f, time) ?: return
        GLES30.glUniformMatrix4fv(w["uViewProj"], 1, false, f.viewProj, 0)
        fun part(material: Int, out: Float, models: List<FloatArray>) {
            if (out <= 0f || models.isEmpty()) return
            GLES30.glUniform1i(w["uMaterial"], material)
            GLES30.glUniform1f(w["uOut"], out)
            GLES30.glUniform1f(w["uCoin"], if (material == TreeShaders.FLYING_COIN) 1f else TreeScene.COIN)
            for (m in models) {
                GLES30.glUniformMatrix4fv(w["uModel"], 1, false, m, 0)
                meshes[material].draw()
            }
        }
        part(TreeShaders.ISLAND, 1f, listOf(f.island))
        part(TreeShaders.WOOD, 1f, listOf(f.tree))
        part(TreeShaders.LEAVES, f.look.leaves, listOf(f.tree))
        part(TreeShaders.HANGING, f.look.coins, listOf(f.tree))
        part(TreeShaders.HEAP, f.look.heap, listOf(f.island))
        part(TreeShaders.GRASS, 1f, listOf(f.island))
        part(TreeShaders.FLYING_COIN, 1f, f.coins)
        part(TreeShaders.FLYING_LEAF, 1f, f.leaves)

        val s = use(sky, f, time) ?: return
        GLES30.glUniformMatrix4fv(s["uInvViewProj"], 1, false, f.inverse, 0)
        GLES30.glBindVertexArray(emptyVao)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)

        val p = points ?: return
        GLES30.glDepthMask(false)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glUseProgram(p.id)
        GLES30.glUniformMatrix4fv(p["uViewProj"], 1, false, f.viewProj, 0)
        GLES30.glUniform1f(p["uPointScale"], f.pointScale)
        dots?.draw(f.points, f.pointCount)
        GLES30.glDepthMask(true)
        GLES30.glBindVertexArray(0)
    }
}
