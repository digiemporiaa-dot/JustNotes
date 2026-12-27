package app.vaultchat.ui.game.jet3d

import app.vaultchat.domain.game.Arena
import app.vaultchat.domain.game.Bullet
import app.vaultchat.domain.game.HitPart
import app.vaultchat.domain.game.Impact
import app.vaultchat.domain.game.Soldier
import app.vaultchat.domain.game.Weapon
import app.vaultchat.ui.game.arrow3d.Draw
import app.vaultchat.ui.game.arrow3d.Frame3d
import app.vaultchat.ui.game.arrow3d.Grade
import app.vaultchat.ui.game.arrow3d.Look3d
import app.vaultchat.ui.game.arrow3d.Mat4
import app.vaultchat.ui.game.arrow3d.Mesh
import app.vaultchat.ui.game.arrow3d.Noise
import app.vaultchat.ui.game.arrow3d.Particles
import app.vaultchat.ui.game.arrow3d.Scene3d
import app.vaultchat.ui.game.arrow3d.Shaders
import app.vaultchat.ui.game.arrow3d.UNIT_SHAPES
import app.vaultchat.ui.game.arrow3d.V3
import app.vaultchat.ui.game.arrow3d.View3d
import app.vaultchat.ui.game.arrow3d.World3d
import app.vaultchat.ui.game.arrow3d.ball
import app.vaultchat.ui.game.arrow3d.ellipsoid
import app.vaultchat.ui.game.arrow3d.lightBox
import app.vaultchat.ui.game.arrow3d.limb
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** How one trooper looks this frame (copied on the main thread, so the drawing thread never reads live state). */
class TrooperLook(
    val soldier: Soldier,
    /** Radians: 0 to the right, π/2 up. */
    val aim: Double,
    val weapon: Weapon,
    val mine: Boolean,
    /** The run cycle, radians. */
    val walk: Double,
    val sinceShotMs: Long,
    /** Since it went down after losing a life; null while it stands. */
    val downForMs: Long?,
    /** Since it came back at its start (large when it did not just do so). */
    val sinceBackMs: Long,
    /** Since a bullet struck it. */
    val sinceHitMs: Long,
)

/** Everything the 3D view needs for one frame. [camX], [camY]: the middle of the picture on the play line, metres. */
class JetSnapshot(
    val nowMs: Long,
    val camX: Float,
    val camY: Float,
    val troopers: List<TrooperLook>,
    val bullets: List<Bullet>,
    val impacts: List<Impact>,
)

/**
 * The camera: on the play line (z = 0) it shows exactly what the 2D [app.vaultchat.ui.game.ArenaView] shows, so the sticks,
 * the names, the damage numbers and the aim line drawn on top fit. It stands a little higher than the picture's middle
 * with its lens shifted down, so the tops of the ledges show.
 */
class JetCamera(val width: Float, val height: Float, camX: Float, camY: Float, visibleH: Float) : View3d {
    override val mirror = false
    private val scale = height / visibleH
    override val eye = V3(camX, camY + LIFT, DIST)
    override val pointScale = scale * DIST
    override val viewProj: FloatArray
    override val invViewProj: FloatArray

    init {
        val near = 0.5f
        val k = near / DIST
        val halfW = width / 2f / scale
        val halfH = visibleH / 2f
        val proj = Mat4.frustum(-halfW * k, halfW * k, (-halfH - LIFT) * k, (halfH - LIFT) * k, near, 1400f)
        viewProj = Mat4.mul(proj, Mat4.lookAt(eye, V3(eye.x, eye.y, 0f), V3(0f, 1f, 0f)))
        invViewProj = Mat4.invert(viewProj)
    }

    /** Where the world point lands on the screen, in pixels. */
    fun screen(x: Float, y: Float, z: Float): FloatArray {
        val c = Mat4.transform(viewProj, x, y, z)
        return floatArrayOf((c[0] / c[3] * 0.5f + 0.5f) * width, (0.5f - c[1] / c[3] * 0.5f) * height)
    }

    companion object {
        /** How far the camera stands from the play line, metres: near enough for real depth. */
        const val DIST = 17f
        const val LIFT = 2.4f
    }
}

/**
 * The 3D Jet Duel's world for one game's [arena] (owner 2026-12-24): [JetScenery], two troopers with jetpacks, their
 * bullets, sparks, smoke and lights. Only the look: the rules, the network and the hit areas are the game's own.
 */
class JetScene(val arena: Arena, private val visibleH: Float) : World3d<JetSnapshot> {
    private val statics = JetScenery.build(arena)
    private val lanterns = JetScenery.lanterns(arena)
    override val meshes: List<Mesh> = UNIT_SHAPES + statics.map { it.mesh }
    override val look: Look3d = DUSK

    override val scenery: List<Draw> = statics.mapIndexed { i, s ->
        Draw(Scene3d.FIRST_STATIC + i, Mat4.identity(), s.color, s.material, s.rough, shadow = s.shadow, cull = s.cull, fixed = true)
    }

    private class Light(val at: V3, val reach: Float, val color: FloatArray)

    override fun draw(snapshot: JetSnapshot, width: Float, height: Float): Frame3d {
        val camera = JetCamera(width, height, snapshot.camX, snapshot.camY, visibleH)
        val out = ArrayList<Draw>(scenery.size + 160)
        out += scenery
        val fx = Particles()
        val timeS = (snapshot.nowMs % 3_600_000L) / 1000f
        val lights = ArrayList<Light>()
        for (t in snapshot.troopers) trooper(out, fx, lights, t, timeS)
        for (b in snapshot.bullets) bullet(out, fx, b, snapshot.nowMs)
        for (i in snapshot.impacts) impact(fx, lights, i, snapshot.nowMs)
        air(fx, snapshot, timeS)
        // Flashes and flames first, then the lanterns nearest to the middle of the picture.
        val mid = V3(snapshot.camX, snapshot.camY, 0f)
        for (l in lanterns.sortedBy { (it - mid).length() }) {
            val flicker = 0.9f + 0.1f * sin(timeS * 7f + l.x * 3f)
            if ((l - mid).length() < 26f) fx.add(l, 1.3f, 1f, 0.62f, 0.25f, 0.28f * flicker)
            if (lights.size < Shaders.MAX_LIGHTS) lights += Light(l + V3(0f, 0f, 0.4f), 7f, floatArrayOf(2.2f * flicker, 1.15f * flicker, 0.42f * flicker))
        }
        val pos = FloatArray(Shaders.MAX_LIGHTS * 4)
        val color = FloatArray(Shaders.MAX_LIGHTS * 3)
        val count = min(lights.size, Shaders.MAX_LIGHTS)
        for (i in 0 until count) {
            val l = lights[i]
            pos[i * 4] = l.at.x; pos[i * 4 + 1] = l.at.y; pos[i * 4 + 2] = l.at.z; pos[i * 4 + 3] = l.reach
            l.color.copyInto(color, i * 3)
        }
        // The shadows cover what is on the screen and a little round it, moved in whole steps so they do not crawl.
        val halfW = width / height * visibleH / 2f + 5f
        val cx = (snapshot.camX / 2f).toInt() * 2f
        val cy = (snapshot.camY / 2f).toInt() * 2f
        val light = lightBox(DUSK.sun, V3(cx, cy, -3f), cx - halfW - 2f..cx + halfW + 2f, cy - visibleH * 0.75f - 2f..cy + visibleH * 0.75f + 2f, -13f..3f)
        val feet = FloatArray(Frame3d.FEET * 4)
        snapshot.troopers.take(Frame3d.FEET).forEachIndexed { i, t ->
            feet[i * 4] = t.soldier.x.toFloat()
            feet[i * 4 + 1] = t.soldier.y.toFloat()
            feet[i * 4 + 3] = 0.6f
        }
        return Frame3d(camera, light, out, fx, timeS, pos, color, count, feet)
    }

    // ---- The troopers ----------------------------------------------------------------------------------------------

    /**
     * One trooper: a dark suit with armour in the player's colour, a round helmet with a glowing visor, a twin-tank jetpack and
     * the gun along the aim. It runs with real knees, leans into its flight, kicks back with each shot and falls when down.
     * Its height is the rules' height, so a hit lands where it looks like it does.
     */
    private fun trooper(all: MutableList<Draw>, fx: Particles, lights: MutableList<Light>, t: TrooperLook, timeS: Float) {
        val s = t.soldier
        val out = ArrayList<Draw>(64)
        val feet = V3(s.x.toFloat(), s.y.toFloat(), 0f)
        val down = t.downForMs != null
        val face = if (cos(t.aim) >= 0) 1f else -1f
        val zz = V3(0f, 0f, 1f)
        val vx = s.vx.toFloat()
        val vy = s.vy.toFloat()
        val running = s.onGround && abs(vx) > 0.4f && !down
        val air = !s.onGround && !down
        val base = if (t.mine) MINE else THEIRS
        val dark = if (t.mine) MINE_DARK else THEIRS_DARK
        // Struck: white for a moment.
        val pop = (1f - t.sinceHitMs / 140f).coerceIn(0f, 1f)
        fun lit(c: FloatArray) = if (pop <= 0f) c else FloatArray(3) { c[it] + (1f - c[it]) * pop * 0.8f }
        val armour = lit(base)
        val suit = lit(SUIT)

        // The body turns a little to the viewer; it leans the way it moves.
        val turn = 0.58f
        val fwd = V3(face * cos(turn), 0f, sin(turn))
        val side = V3(-sin(turn) * face, 0f, cos(turn))
        val lean = when {
            down -> 0f
            running -> vx * 0.022f
            air -> (vx * 0.045f).coerceIn(-0.38f, 0.38f)
            else -> 0f
        }
        val up = V3(sin(lean), cos(lean), 0f)
        val p = t.walk.toFloat()
        val bob = if (running) abs(sin(p)) * 0.05f else 0.012f * sin(timeS * 2.4f + feet.x)
        val hip = feet + V3(-sin(lean) * 0.1f, 0.84f + bob, 0f)
        val chest = hip + up * 0.36f
        val neck = hip + up * 0.56f
        val head = hip + up * 0.76f + fwd * 0.02f

        // Legs: the foot's place in the stride (or trailing in the air), the knee bent between.
        val dir = if (vx >= 0) 1f else -1f
        for (k in 0..1) {
            val sign = if (k == 0) -1f else 1f
            val a = p + if (k == 0) PI.toFloat() else 0f
            val h = hip + side * (0.11f * sign)
            val foot = when {
                running -> V3(feet.x + dir * sin(a) * 0.4f, feet.y + 0.09f + max(0f, cos(a)) * 0.26f, h.z)
                air -> h + V3(-vx * 0.028f + face * (0.1f * sign - 0.1f), -0.68f + (if (s.flying) 0.06f else 0f) + 0.03f * sin(timeS * 5f + k * 2f) - vy.coerceIn(-6f, 6f) * 0.008f, 0f)
                else -> V3(feet.x + face * (0.13f * sign + 0.02f), feet.y + 0.09f, h.z)
            }
            val knee = bend(h, foot, 0.39f, 0.4f, V3(face, 0.15f, 0.25f))
            limb(out, h, knee, 0.105f, suit, Shaders.CLOTH, 0.8f)
            limb(out, knee, foot, 0.085f, suit, Shaders.CLOTH, 0.8f)
            ellipsoid(out, knee + fwd * 0.07f, fwd * 0.075f, up * 0.1f, side * 0.085f, armour, Shaders.PLAIN, 0.35f)
            val shin = (knee - foot).unit()
            out += Draw(Scene3d.CYLINDER, Mat4.along(foot + shin * 0.02f, foot + shin * 0.24f, 0.105f), dark, Shaders.PLAIN, 0.4f)
            ellipsoid(out, foot + V3(face * 0.07f, -0.02f, 0f), V3(face * 0.17f, 0f, 0f), V3(0f, 0.085f, 0f), side * 0.1f, BOOT, Shaders.PLAIN, 0.5f)
        }

        // The body: hips, belt, chest plate with a light on it, shoulder guards.
        ellipsoid(out, hip + up * 0.04f, fwd * 0.17f, up * 0.15f, side * 0.21f, suit, Shaders.CLOTH, 0.8f)
        ellipsoid(out, hip + up * 0.22f, fwd * 0.17f, up * 0.2f, side * 0.2f, suit, Shaders.CLOTH, 0.8f)
        out += Draw(Scene3d.CYLINDER, Scene3d.frame(hip + up * 0.06f, fwd * 0.185f, side * 0.225f, up * 0.075f), BELT, Shaders.PLAIN, 0.5f)
        out += Draw(Scene3d.BOX, Scene3d.frame(hip + up * 0.1f + fwd * 0.19f, fwd * 0.04f, up * 0.08f, side * 0.1f), GOLD, Shaders.METAL, 0.3f)
        ellipsoid(out, chest + up * 0.03f, fwd * 0.215f, up * 0.24f, side * 0.255f, armour, Shaders.PLAIN, 0.3f)
        ellipsoid(out, chest + up * 0.0f + fwd * 0.07f, fwd * 0.17f, up * 0.15f, side * 0.18f, lit(WHITE), Shaders.PLAIN, 0.35f)
        ball(out, chest + fwd * 0.235f + up * 0.02f, 0.045f, if (t.mine) GLOW_MINE else GLOW_THEIRS, Shaders.GLOW, 0f)

        // The jetpack.
        val pack = chest - fwd * 0.27f
        out += Draw(Scene3d.BOX, Scene3d.frame(pack + fwd * 0.03f, fwd * 0.12f, up * 0.4f, side * 0.26f), DARK_METAL, Shaders.METAL, 0.4f)
        for (k in floatArrayOf(-0.13f, 0.13f)) {
            val top = pack + up * 0.2f + side * k
            val bottom = pack - up * 0.2f + side * k
            out += Draw(Scene3d.CYLINDER, Mat4.along(bottom, top, 0.1f), METAL, Shaders.METAL, 0.28f)
            ellipsoid(out, top, fwd * 0.112f, up * 0.12f, side * 0.112f, armour, Shaders.PLAIN, 0.3f)
            out += Draw(Scene3d.CYLINDER, Mat4.along(top - up * 0.05f, top, 0.112f), armour, Shaders.PLAIN, 0.3f)
            ball(out, bottom, 0.1f, METAL, Shaders.METAL, 0.28f)
            out += Draw(Scene3d.CYLINDER, Mat4.along(pack - up * 0.02f + side * k, pack + up * 0.04f + side * k, 0.11f), armour, Shaders.PLAIN, 0.35f)
            val nozzle = bottom - up * 0.2f
            out += Draw(Scene3d.CONE, Mat4.along(nozzle, bottom + up * 0.04f, 0.095f), DARK_METAL, Shaders.METAL, 0.35f, cull = false)
            if (s.flying && !down) flame(fx, nozzle, up, vx, vy, timeS, k)
        }
        if (s.flying && !down) lights += Light(pack - up * 0.7f + zz * 0.6f, 4.5f, floatArrayOf(2.6f, 1.3f, 0.4f))

        // The helmet: a ball in the player's colour, a wide visor with light in it, ear pieces and an aerial.
        out += Draw(Scene3d.CYLINDER, Mat4.along(neck - up * 0.04f, neck + up * 0.08f, 0.1f), suit, Shaders.CLOTH, 0.8f)
        ellipsoid(out, head, fwd * 0.265f, up * 0.255f, side * 0.25f, armour, Shaders.PLAIN, 0.22f)
        ellipsoid(out, head + fwd * 0.115f, fwd * 0.195f, up * 0.165f, side * 0.222f, dark, Shaders.PLAIN, 0.3f)
        ellipsoid(out, head + fwd * 0.14f + up * 0.005f, fwd * 0.19f, up * 0.135f, side * 0.205f, VISOR, Shaders.METAL, 0.06f)
        ellipsoid(out, head + fwd * 0.143f + up * 0.035f, fwd * 0.192f, up * 0.018f, side * 0.19f, if (t.mine) GLOW_MINE else GLOW_THEIRS, Shaders.GLOW, 0f)
        out += Draw(Scene3d.CYLINDER, Scene3d.frame(head - up * 0.05f - fwd * 0.03f - side * 0.27f, fwd * 0.08f, up * 0.08f, side * 0.54f), dark, Shaders.PLAIN, 0.35f)
        out += Draw(Scene3d.BOX, Scene3d.frame(head + up * 0.2f - fwd * 0.05f, fwd * 0.26f, up * 0.13f, side * 0.055f), lit(WHITE), Shaders.PLAIN, 0.35f)
        val aerial = head + up * 0.18f - fwd * 0.12f - side * 0.18f
        out += Draw(Scene3d.CYLINDER, Mat4.along(aerial, aerial + up * 0.27f - fwd * 0.05f, 0.012f), DARK_METAL, Shaders.METAL, 0.4f)
        ball(out, aerial + up * 0.28f - fwd * 0.052f, 0.028f, GLOW_RED, Shaders.GLOW, 0f)

        // The gun along the aim, kicked back by a shot; both hands on it.
        val u = V3(cos(t.aim).toFloat(), sin(t.aim).toFloat(), 0f)
        val n = V3(-u.y * face, u.x * face, 0f)
        val kick = (1f - t.sinceShotMs / 110f).coerceIn(0f, 1f)
        val rifle = t.weapon == Weapon.RIFLE
        val shoulder = feet + V3(0.05f * face, 1.28f + bob, 0.22f)
        val grip = shoulder + u * (0.4f - 0.09f * kick) - n * 0.03f
        val fore = grip + u * (if (rifle) 0.34f else 0.03f) - n * (if (rifle) 0.01f else 0.03f)
        gun(out, grip, u, n, zz, rifle, t.mine)
        for ((k, hand) in listOf(-1f to fore, 1f to grip)) {
            val sh = neck - up * 0.1f + side * (0.24f * k)
            val elbow = bend(sh, hand, 0.27f, 0.27f, V3(-0.3f * face, -1f, 0.35f * k))
            ellipsoid(out, sh + up * 0.03f, fwd * 0.13f, up * 0.12f, side * 0.13f, armour, Shaders.PLAIN, 0.3f)
            limb(out, sh, elbow, 0.075f, suit, Shaders.CLOTH, 0.8f)
            limb(out, elbow, hand, 0.062f, suit, Shaders.CLOTH, 0.8f)
            out += Draw(Scene3d.CYLINDER, Mat4.along(elbow + (hand - elbow) * 0.3f, elbow + (hand - elbow) * 0.85f, 0.08f), dark, Shaders.PLAIN, 0.4f)
            ball(out, hand, 0.075f, BOOT, Shaders.PLAIN, 0.5f)
        }
        if (!down && t.sinceShotMs in 0..80) {
            val k = 1f - t.sinceShotMs / 80f
            val tip = Soldier.muzzle(s.feet, t.aim).let { V3(it.x.toFloat(), it.y.toFloat(), 0.2f) } + u * 0.25f
            fx.add(tip, 1.5f * (0.6f + 0.4f * k), 1f, 0.75f, 0.35f, 0.55f * k)
            fx.add(tip, 0.5f, 1f, 0.97f, 0.8f, 0.95f)
            for (j in 0 until 7) fx.add(tip + u * (0.09f * j), 0.34f * (1f - j / 8f), 1f, 0.85f - 0.06f * j, 0.45f, 0.9f * k)
            for (j in 0 until 6) {
                val a = Noise.hash(j, t.sinceShotMs.toInt() / 16, 301) * 6.28f
                fx.add(tip + (n * sin(a) + zz * cos(a)) * 0.2f + u * 0.08f, 0.16f, 1f, 0.8f, 0.4f, 0.7f * k)
            }
            lights.add(0, Light(tip + zz * 0.6f, 7f, floatArrayOf(5f * k, 3.6f * k, 1.6f * k)))
        }
        // A spent case spinning away, and a wisp of smoke at the barrel.
        if (!down && t.sinceShotMs in 0..450) {
            val q = t.sinceShotMs / 1000f
            fx.add(grip + n * 0.1f + V3(-face * 1.5f * q, 2.6f * q - 7f * q * q, 0.2f), 0.07f, 1f, 0.8f, 0.35f, 0.9f)
            fx.add(grip + u * 0.55f + V3(0f, 0.8f * q, 0.05f), 0.15f + 0.6f * q, 0.8f, 0.78f, 0.8f, 0.25f * (1f - q / 0.45f))
        }
        if (running) for (k in 0 until 5) {
            val q = ((timeS * 2.6f + k / 5f) % 1f)
            fx.add(feet + V3(-dir * (0.15f + 0.9f * q), 0.06f + 0.28f * q, 0.15f * (k - 2)), 0.14f + 0.4f * q, 0.78f, 0.66f, 0.52f, 0.26f * (1f - q))
        }
        if (t.sinceBackMs < 900) {
            // Back at the start: rings of light rising round it.
            val q = t.sinceBackMs / 900f
            val g = if (t.mine) GLOW_MINE else GLOW_THEIRS
            for (k in 0 until 40) {
                val a = 2f * PI.toFloat() * k / 20f + q * 5f
                val y = ((k / 20) * 0.5f + q * 1.4f) * 1.3f
                fx.add(feet + V3(cos(a) * 0.65f, y, sin(a) * 0.65f), 0.22f, g[0], g[1], g[2], 1f - q)
            }
            fx.add(feet + V3(0f, 1f, 0f), 3f, g[0], g[1], g[2], 0.35f * (1f - q))
        }

        val downMs = t.downForMs
        if (downMs == null) {
            all += out
            return
        }
        // Down: it falls over backwards, bounces once and lies there.
        val f = (downMs / 420f).coerceIn(0f, 1f)
        val fall = f * f * (1f + 0.12f * sin((downMs / 420f - 1f).coerceIn(0f, 0.5f) * 2f * PI.toFloat()))
        val m = Mat4.mul(Mat4.translation(feet.x, feet.y + 0.24f * f, 0f), Mat4.mul(Mat4.rotationZ(face * fall * PI.toFloat() / 2f), Mat4.translation(-feet.x, -feet.y, 0f)))
        for (d in out) all += Draw(d.mesh, Mat4.mul(m, d.model), d.color, d.material, d.rough, d.alpha, d.shadow, d.cull)
        for (k in 0 until 3) {
            val a = timeS * 4f + k * 2.1f
            fx.add(feet + V3(-face * 1.6f + 0.42f * cos(a), 0.95f + 0.08f * sin(a * 2f), 0.35f * sin(a)), 0.3f, 1f, 0.85f, 0.35f, 0.9f)
        }
        for (k in 0 until 10) {
            val q = (downMs / 700f).coerceIn(0f, 1f)
            val a = PI.toFloat() * k / 9f
            fx.add(feet + V3(cos(a) * 1.3f * q, 0.1f + sin(a) * 0.5f * q, 0.3f), 0.3f + 0.7f * q, 0.75f, 0.65f, 0.55f, 0.45f * (1f - q))
        }
    }

    /** The knee or elbow of a limb from [a] to [b] with bones [l1] and [l2], bent towards [pole]. */
    private fun bend(a: V3, b: V3, l1: Float, l2: Float, pole: V3): V3 {
        val d = b - a
        val len = d.length().coerceIn(1e-3f, (l1 + l2) * 0.999f)
        val x = d.unit()
        val along = ((l1 * l1 - l2 * l2 + len * len) / (2f * len)).coerceIn(-l1, l1)
        val out = (pole - x * pole.dot(x)).unit()
        return a + x * along + out * sqrt(max(0f, l1 * l1 - along * along))
    }

    /** A pistol or a rifle, its grip at [at], pointing along [u] with [n] its upper side. */
    private fun gun(out: MutableList<Draw>, at: V3, u: V3, n: V3, w: V3, rifle: Boolean, mine: Boolean) {
        fun part(a: Float, h: Float, len: Float, tall: Float, wide: Float, color: FloatArray, material: Int = Shaders.METAL, rough: Float = 0.35f) {
            out += Draw(Scene3d.BOX, Scene3d.frame(at + u * a + n * h, u * len, n * tall, w * wide), color, material, rough)
        }
        fun pipe(a0: Float, a1: Float, h: Float, r: Float, color: FloatArray) {
            out += Draw(Scene3d.CYLINDER, Mat4.along(at + u * a0 + n * h, at + u * a1 + n * h, r), color, Shaders.METAL, 0.3f)
        }
        val glow = if (mine) GLOW_MINE else GLOW_THEIRS
        if (rifle) {
            part(-0.3f, 0.02f, 0.26f, 0.13f, 0.06f, GUN_GRIP, Shaders.PLAIN)
            part(-0.42f, 0f, 0.04f, 0.18f, 0.065f, GUN, Shaders.PLAIN)
            part(0.1f, 0.05f, 0.56f, 0.13f, 0.085f, GUN)
            part(0.42f, 0.04f, 0.26f, 0.09f, 0.095f, GUN_GRIP, Shaders.PLAIN)
            part(0.12f, -0.1f, 0.1f, 0.2f, 0.06f, DARK_METAL)
            part(0f, -0.07f, 0.07f, 0.15f, 0.055f, GUN_GRIP, Shaders.PLAIN)
            part(0.08f, 0.155f, 0.2f, 0.06f, 0.05f, GUN)
            pipe(0.5f, 0.74f, 0.06f, 0.028f, METAL)
            pipe(0.7f, 0.8f, 0.06f, 0.042f, GUN)
            part(0.12f, 0.06f, 0.3f, 0.025f, 0.092f, glow, Shaders.GLOW, 0f)
        } else {
            part(0.12f, 0.075f, 0.36f, 0.095f, 0.075f, GUN)
            part(0.14f, 0.02f, 0.28f, 0.05f, 0.065f, METAL)
            part(-0.02f, -0.05f, 0.085f, 0.18f, 0.06f, GUN_GRIP, Shaders.PLAIN)
            pipe(0.28f, 0.34f, 0.08f, 0.026f, METAL)
            part(0.12f, 0.08f, 0.18f, 0.02f, 0.082f, glow, Shaders.GLOW, 0f)
        }
    }

    private fun flame(fx: Particles, nozzle: V3, up: V3, vx: Float, vy: Float, timeS: Float, seed: Float) {
        val flick = 0.8f + 0.2f * sin(timeS * 47f + seed * 40f)
        fx.add(nozzle - up * 0.2f, 0.8f, 1f, 0.55f, 0.2f, 0.3f)
        for (k in 0 until 16) {
            val t = k / 16f
            val p = nozzle - up * (t * 0.95f * flick) + V3(0.03f * sin(timeS * 33f + k + seed * 9f), 0f, 0f)
            val c = when {
                t < 0.2f -> floatArrayOf(0.75f, 0.9f, 1f)
                t < 0.5f -> floatArrayOf(1f, 0.82f, 0.35f)
                else -> floatArrayOf(1f, 0.42f, 0.12f)
            }
            fx.add(p, 0.24f * (1f - t * 0.6f), c[0], c[1], c[2], (1f - t) * 0.9f)
        }
        // Smoke left behind along the way it came.
        for (k in 0 until 9) {
            val q = ((timeS * 1.7f + k / 9f + seed) % 1f)
            val age = q * 0.6f
            val p = nozzle - up * 0.8f + V3(-vx * age + 0.12f * sin(k * 2.4f), -vy * age * 0.8f - 1.4f * age, 0.1f * cos(k * 1.7f))
            fx.add(p, 0.2f + 0.75f * q, 0.72f, 0.64f, 0.66f, 0.3f * (1f - q))
        }
    }

    // ---- Bullets, hits and the air -----------------------------------------------------------------------------------

    private fun bullet(out: MutableList<Draw>, fx: Particles, b: Bullet, nowMs: Long) {
        val t = (nowMs - b.startMs) / 1000.0
        if (t < 0 || t > b.weapon.lifeS) return
        val head = b.at(t).let { V3(it.x.toFloat(), it.y.toFloat(), 0f) }
        val tail = b.at((t - 0.03).coerceAtLeast(0.0)).let { V3(it.x.toFloat(), it.y.toFloat(), 0f) }
        val c = if (b.mine) GLOW_MINE else GLOW_THEIRS
        if ((head - tail).length() > 0.05f) {
            out += Draw(Scene3d.CYLINDER, Mat4.along(tail, head, 0.024f), if (b.mine) TRACER_MINE else TRACER_THEIRS, Shaders.GLOW, 0f, shadow = false)
            for (k in 0 until 10) fx.add(tail + (head - tail) * (k / 9f), 0.16f + 0.028f * k, c[0], c[1], c[2], 0.06f * (k + 1))
        }
        fx.add(head, 0.3f, 1f, 0.95f, 0.75f, 0.9f)
    }

    private fun impact(fx: Particles, lights: MutableList<Light>, hit: Impact, nowMs: Long) {
        val t = (nowMs - hit.atMs) / 1000f
        if (t < 0f || t > 0.75f) return
        val c = V3(hit.at.x.toFloat(), hit.at.y.toFloat(), 0.35f)
        val seed = hit.atMs.toInt()
        val body = hit.side != null
        val big = hit.part == HitPart.HEAD
        if (t < 0.12f) {
            val k = 1f - t / 0.12f
            fx.add(c, if (big) 1.9f else if (body) 1.2f else 0.8f, 1f, 0.93f, 0.7f, 0.9f * k)
            if (lights.size < 2) lights += Light(c + V3(0f, 0f, 0.5f), 4f, floatArrayOf(3f * k, 2.2f * k, 1.1f * k))
        }
        val n = if (big) 34 else if (body) 22 else 14
        val life = if (body) 0.55f else 0.4f
        val q = (t / life).coerceAtMost(1f)
        for (k in 0 until n) {
            val a = 2f * PI.toFloat() * Noise.hash(k, 1, seed)
            val v = (if (body) 3f else 2f) + 4f * Noise.hash(k, 2, seed)
            val p = c + V3(cos(a) * v * t, sin(a) * v * t - 6f * t * t, (Noise.hash(k, 3, seed) - 0.5f) * 2.5f * t)
            fx.add(p, 0.1f * (1.2f - q), 1f, if (k % 3 == 0) 1f else 0.7f, if (k % 3 == 0) 0.8f else 0.25f, 1f - q)
        }
        if (big) for (k in 0 until 26) {
            val a = 2f * PI.toFloat() * k / 26f
            fx.add(c + V3(cos(a), sin(a), 0f) * (0.25f + 2.4f * t), 0.18f, 1f, 0.84f, 0.35f, 0.9f * (1f - q))
        }
        // Dust from stone and wood.
        if (!body) for (k in 0 until 6) {
            val a = 2f * PI.toFloat() * k / 6f
            val e = t / 0.75f
            fx.add(c + V3(cos(a) * 0.5f * e, 0.15f + 0.6f * e + sin(a) * 0.3f * e, 0f), 0.2f + 0.7f * e, 0.74f, 0.66f, 0.6f, 0.4f * (1f - e))
        }
    }

    /** Fireflies and drifting seeds round the camera, and haze over the lake. */
    private fun air(fx: Particles, s: JetSnapshot, timeS: Float) {
        for (k in 0 until 34) {
            val span = 34f
            val x0 = span * Noise.hash(k, 1, 311) + timeS * (0.12f + 0.2f * Noise.hash(k, 2, 311))
            val y0 = 16f * Noise.hash(k, 3, 311) + 0.7f * sin(timeS * 0.6f + k)
            // Wrapped round the picture, so there are always some about.
            val x = s.camX - span / 2 + wrap(x0 - s.camX, span)
            val y = s.camY - 8f + wrap(y0 - s.camY, 16f)
            if (y < 0.2f) continue
            val blink = 0.55f + 0.45f * sin(timeS * (1.5f + 2f * Noise.hash(k, 4, 311)) + k)
            val z = -5f + 7f * Noise.hash(k, 5, 311)
            fx.add(V3(x, y, z), 0.09f, 1f, 0.88f, 0.45f, 0.75f * blink)
            fx.add(V3(x, y, z), 0.32f, 1f, 0.7f, 0.3f, 0.12f * blink)
        }
        for (k in 0 until 12) {
            val x = s.camX * 0.6f - 50f + 130f * Noise.hash(k, 6, 311) + 4f * sin(timeS * 0.05f + k)
            val z = -28f - 60f * Noise.hash(k, 7, 311)
            fx.add(V3(x, JetScenery.WATER_Y + 1.5f, z), 20f + 14f * Noise.hash(k, 8, 311), 0.85f, 0.5f, 0.42f, 0.09f)
        }
    }

    private fun wrap(v: Float, span: Float): Float = ((v % span) + span) % span

    companion object {
        private val MINE = floatArrayOf(0.12f, 0.74f, 0.7f)
        private val MINE_DARK = floatArrayOf(0.08f, 0.36f, 0.38f)
        private val THEIRS = floatArrayOf(0.95f, 0.27f, 0.52f)
        private val THEIRS_DARK = floatArrayOf(0.5f, 0.12f, 0.28f)
        private val SUIT = floatArrayOf(0.2f, 0.2f, 0.27f)
        private val WHITE = floatArrayOf(0.92f, 0.92f, 0.95f)
        private val BOOT = floatArrayOf(0.17f, 0.15f, 0.2f)
        private val BELT = floatArrayOf(0.34f, 0.22f, 0.14f)
        private val GOLD = floatArrayOf(0.95f, 0.74f, 0.32f)
        private val METAL = floatArrayOf(0.72f, 0.75f, 0.82f)
        private val DARK_METAL = floatArrayOf(0.32f, 0.33f, 0.4f)
        private val GUN = floatArrayOf(0.3f, 0.31f, 0.37f)
        private val GUN_GRIP = floatArrayOf(0.3f, 0.2f, 0.15f)
        private val VISOR = floatArrayOf(0.16f, 0.22f, 0.42f)
        private val GLOW_MINE = floatArrayOf(0.35f, 1f, 0.95f)
        private val GLOW_THEIRS = floatArrayOf(1f, 0.42f, 0.7f)
        private val GLOW_RED = floatArrayOf(1f, 0.35f, 0.25f)
        private val TRACER_MINE = floatArrayOf(0.62f, 1f, 0.86f)
        private val TRACER_THEIRS = floatArrayOf(1f, 0.72f, 0.66f)

        /**
         * The colourful dusk: a low sun behind the lake. The light that shades the troopers comes from the viewer's side,
         * warm, so their colours stay clear.
         */
        val DUSK = Look3d(
            sun = V3(0.5f, 0.62f, 0.6f).unit(), sunColor = floatArrayOf(2.15f, 1.36f, 0.82f), fog = 0.0042f,
            zenith = floatArrayOf(0.02f, 0.022f, 0.12f), mid = floatArrayOf(0.17f, 0.065f, 0.2f),
            horizon = floatArrayOf(0.62f, 0.22f, 0.15f), below = floatArrayOf(0.26f, 0.12f, 0.14f),
            glow = floatArrayOf(0.8f, 0.36f, 0.1f), glowDir = V3(0.3f, 0.085f, -0.95f).unit(), glowPower = 14f, disc = 0.05f, stars = 0.8f,
            cloud = floatArrayOf(1.05f, 0.42f, 0.3f), cloudShade = floatArrayOf(0.24f, 0.09f, 0.2f),
            skyLight = floatArrayOf(0.36f, 0.32f, 0.6f), groundLight = floatArrayOf(0.24f, 0.17f, 0.2f),
            rim = floatArrayOf(1f, 0.52f, 0.36f), mist = floatArrayOf(0.4f, 0.17f, 0.17f),
            grade = Grade(contrast = 0.3f, saturation = 1.06f, shadows = floatArrayOf(0.95f, 0.97f, 1.08f), lights = floatArrayOf(1.05f, 1f, 0.94f)),
        )
    }
}
