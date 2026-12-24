package app.vaultchat.ui

import app.vaultchat.domain.game.Arena
import app.vaultchat.domain.game.Block
import app.vaultchat.domain.game.Bullet
import app.vaultchat.domain.game.HitPart
import app.vaultchat.domain.game.Impact
import app.vaultchat.domain.game.Side
import app.vaultchat.domain.game.Soldier
import app.vaultchat.domain.game.Vec
import app.vaultchat.domain.game.Weapon
import app.vaultchat.ui.game.arrow3d.Mat4
import app.vaultchat.ui.game.arrow3d.Shaders
import app.vaultchat.ui.game.jet3d.JetCamera
import app.vaultchat.ui.game.jet3d.JetScene
import app.vaultchat.ui.game.jet3d.JetScenery
import app.vaultchat.ui.game.jet3d.JetSnapshot
import app.vaultchat.ui.game.jet3d.TrooperLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI

/** The 3D Jet Duel (owner 2026-12-24): the camera, the scenery against the rules, and a frame, on a plain JVM. */
class Jet3dTest {
    /** Metres from the top of the screen to the bottom (ArenaView.VISIBLE_H). */
    private val visibleH = 12.5f

    @Test
    fun `the camera shows the play line where the 2D view does`() {
        for ((w, h) in listOf(2400f to 1080f, 1920f to 1080f, 1600f to 1200f)) for ((cx, cy) in listOf(14f to 4.05f, 36f to 20f)) {
            val cam = JetCamera(w, h, cx, cy, visibleH)
            for ((dx, dy) in listOf(0f to 0f, -9f to 5f, 8f to -6f, 3.3f to 1.7f)) {
                val p = cam.screen(cx + dx, cy + dy, 0f)
                // ArenaView: the middle of the screen is (camX, camY), h / 12.5 pixels a metre, y upwards.
                assertEquals(w / 2f + dx * h / visibleH, p[0], 0.1f)
                assertEquals(h / 2f - dy * h / visibleH, p[1], 0.1f)
            }
            val m = Mat4.mul(cam.invViewProj, cam.viewProj)
            for (i in 0 until 16) assertEquals(if (i % 5 == 0) 1f else 0f, m[i], 2e-2f)
        }
    }

    @Test
    fun `nothing stands where the troopers move except the blocks of the rules`() {
        for (seed in listOf(1, 7, 42, 1234)) {
            val arena = Arena.fromSeed(seed)
            var triangles = 0
            for (part in JetScenery.build(arena)) {
                val v = part.mesh.vertices
                triangles += part.mesh.indices.size / 3
                for (i in 0 until part.mesh.vertexCount) {
                    val x = v[i * Shaders.STRIDE].toDouble()
                    val y = v[i * Shaders.STRIDE + 1].toDouble()
                    val z = v[i * Shaders.STRIDE + 2]
                    assertTrue(!x.isNaN() && !y.isNaN() && !z.isNaN())
                    if (z < -0.35f || z > 2f || x < 0 || x > Arena.WIDTH) continue
                    // Inside a block, or grass no higher than an ankle on one.
                    val room = if (part.material == Shaders.GRASS) 0.25 else 0.13
                    assertTrue(
                        "seed $seed: ${part.material} at $x, $y, $z",
                        arena.blocks.any { x > it.left - room && x < it.right + room && y < it.top + room && (y > it.bottom - 0.8 || it.kind == Block.Kind.WALL) } || y < 0.25,
                    )
                }
            }
            assertTrue("$triangles triangles", triangles < 180_000)
        }
    }

    @Test
    fun `every block of the rules is seen in full at its front`() {
        val arena = Arena.fromSeed(7)
        val parts = JetScenery.build(arena)
        for (b in arena.blocks.filter { it.kind != Block.Kind.GROUND }) {
            val material = when (b.kind) {
                Block.Kind.LEDGE -> Shaders.ROCK
                Block.Kind.WALL -> Shaders.BRICK
                else -> Shaders.WOOD
            }
            val v = parts.first { it.material == material }.mesh.vertices
            fun corner(x: Double, y: Double) = (0 until v.size / Shaders.STRIDE).any {
                kotlin.math.abs(v[it * Shaders.STRIDE] - x) < 0.06 && kotlin.math.abs(v[it * Shaders.STRIDE + 1] - y) < 0.06 && v[it * Shaders.STRIDE + 2] > 0.4f
            }
            assertTrue("$b", corner(b.left, b.top) && corner(b.right, b.top))
            if (b.kind == Block.Kind.LEDGE) assertTrue("$b", corner(b.left, b.bottom) && corner(b.right, b.bottom))
        }
    }

    @Test
    fun `a frame builds without gaps whatever the troopers do`() {
        val scene = JetScene(Arena.fromSeed(7), visibleH)
        val now = 50_000L
        for (weapon in Weapon.entries) for (aim in listOf(0.0, PI / 2, PI, -PI / 2, 2.6)) for (down in listOf(null, 0L, 200L, 2_500L)) for (fly in listOf(false, true)) {
            val a = TrooperLook(Soldier(20.0, 6.0, 8.0, 9.0, !fly, 0.5, fly), aim, weapon, true, 2.0, 30, down, 200, 50)
            val b = TrooperLook(Soldier(24.0, 6.0, 0.0, 0.0, true), aim, weapon, false, 0.0, Long.MAX_VALUE, null, Long.MAX_VALUE, Long.MAX_VALUE)
            val frame = scene.draw(
                JetSnapshot(
                    now, 22f, 8f, listOf(b, a),
                    listOf(Bullet(1, true, weapon, Vec(20.0, 7.0), aim, now), Bullet(2, false, weapon, Vec(20.0, 7.0), aim, now - 100)),
                    listOf(Impact(Vec(24.0, 7.5), now - 50, Side.RIGHT, HitPart.HEAD, 30), Impact(Vec(22.0, 5.0), now - 300)),
                ),
                2400f, 1080f,
            )
            assertTrue(frame.lightCount <= Shaders.MAX_LIGHTS)
            for (d in frame.draws) {
                assertTrue("mesh ${d.mesh}", d.mesh in scene.meshes.indices)
                assertTrue("model", d.model.none { it.isNaN() || it.isInfinite() })
            }
            for (i in 0 until frame.particles.count * 8) assertTrue(!frame.particles.data[i].isNaN())
            assertTrue(frame.lightViewProj.none { it.isNaN() } && frame.lightPos.none { it.isNaN() })
        }
    }
}
