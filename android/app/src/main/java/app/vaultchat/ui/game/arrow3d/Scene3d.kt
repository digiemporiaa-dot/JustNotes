package app.vaultchat.ui.game.arrow3d

import app.vaultchat.domain.game.arrow.Arrow
import app.vaultchat.domain.game.arrow.ArrowKind
import app.vaultchat.domain.game.arrow.Field
import app.vaultchat.domain.game.arrow.Flight
import app.vaultchat.domain.game.arrow.FlightEnd
import app.vaultchat.domain.game.arrow.HitMark
import app.vaultchat.domain.game.arrow.HitPart
import app.vaultchat.domain.game.arrow.LiveArrow
import app.vaultchat.domain.game.arrow.Side
import app.vaultchat.domain.game.arrow.Vec
import app.vaultchat.ui.game.arrow.ArcherBody
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** One thing to draw this frame: mesh [mesh] (see [Scene3d.meshes]) placed by [model]. */
class Draw(
    val mesh: Int,
    val model: FloatArray,
    val color: FloatArray,
    val material: Int,
    val rough: Float,
    val alpha: Float = 1f,
    val shadow: Boolean = true,
    val cull: Boolean = true,
)

/** How one archer looks this frame (copied from the game screen, so the drawing thread never reads live state). */
class ArcherLook(
    val side: Side,
    val pose: Array<Vec>,
    val aim: Vec,
    val mine: Boolean,
    val fallen: Boolean,
    val frozen: Boolean,
    /** How far the bow is drawn, 0..1 (0 when not aiming). */
    val draw: Double,
    /** The arrow on the string while aiming. */
    val nocked: ArrowKind?,
    val jet: Boolean,
)

/** Everything the 3D view needs for one frame. */
class Snapshot3d(
    val nowMs: Long,
    val mirror: Boolean,
    val archers: List<ArcherLook>,
    val arrows: List<LiveArrow>,
    val hits: List<HitMark>,
    /** The pinch zoom, in the game screen's pixels. */
    val zoom: Zoom = Zoom.NONE,
)

/**
 * The camera: on the game's plane (z = 0) it shows exactly what the 2D [app.vaultchat.ui.game.arrow.DuelView] shows,
 * the same metres at the same pixels, so aiming, touches and the drawn overlays line up. Beyond it, perspective.
 * [mirror] shows the archer on the right on the left, as the 2D view does. [zoom] stretches and moves the finished
 * picture exactly as it does the 2D view's.
 */
class Camera3d(val width: Float, val height: Float, val mirror: Boolean, val zoom: Zoom = Zoom.NONE) {
    val scale: Float = min(width / VISIBLE_W, height * 0.84f / 15f)
    val groundY: Float = height * 0.84f
    /** The horizon's height on the screen: low, so the night sky fills most of it (the lens is shifted, not tilted). */
    val horizonY: Float = height * HORIZON
    val eye = V3(Field.WIDTH.toFloat() / 2f, (groundY - horizonY) / scale, DIST)
    val viewProj: FloatArray
    val invViewProj: FloatArray

    /** Pixels across a 1 m point at 1 m (the point size shader divides by the distance). */
    val pointScale: Float = scale * DIST * zoom.z

    init {
        val view = Mat4.lookAt(eye, V3(eye.x, eye.y, 0f), V3(0f, 1f, 0f))
        // The window on the near plane that shows, at the game's plane, exactly [scale] pixels per metre.
        val near = 0.3f
        val k = near / (DIST * scale)
        var proj = Mat4.frustum(-width / 2f * k, width / 2f * k, -(height - horizonY) * k, horizonY * k, near, 2600f)
        if (mirror) proj = Mat4.mul(Mat4.scale(-1f, 1f, 1f), proj)
        if (zoom.zoomed || zoom.tx != 0f || zoom.ty != 0f) {
            // Screen x' = z·x + tx (y downwards likewise), written for the clip space.
            val z = zoom.z
            val shift = Mat4.translation(z - 1f + 2f * zoom.tx / width, 1f - z - 2f * zoom.ty / height, 0f)
            proj = Mat4.mul(Mat4.mul(shift, Mat4.scale(z, z, 1f)), proj)
        }
        viewProj = Mat4.mul(proj, view)
        invViewProj = Mat4.invert(viewProj)
    }

    /** Where the world point lands on the screen, in pixels. */
    fun screen(x: Float, y: Float, z: Float): FloatArray {
        val c = Mat4.transform(viewProj, x, y, z)
        return floatArrayOf((c[0] / c[3] * 0.5f + 0.5f) * width, (0.5f - c[1] / c[3] * 0.5f) * height)
    }

    companion object {
        /** How far the camera stands in front of the game's plane, metres. */
        const val DIST = 40f

        /** Where the horizon is, as a share of the screen's height from the top. */
        const val HORIZON = 0.69f
        val VISIBLE_W = (Field.WIDTH + 2 * 1.5).toFloat()
    }
}

/** Soft round points: [count] of them, 8 floats each (x, y, z, size in metres, r, g, b, a). */
class Particles {
    var data = FloatArray(8 * 512)
        private set
    var count = 0
        private set

    fun add(p: V3, size: Float, r: Float, g: Float, b: Float, a: Float) {
        if (a <= 0.003f || size <= 0f) return
        if ((count + 1) * 8 > data.size) data = data.copyOf(data.size * 2)
        val i = count * 8
        data[i] = p.x; data[i + 1] = p.y; data[i + 2] = p.z; data[i + 3] = size
        data[i + 4] = r; data[i + 5] = g; data[i + 6] = b; data[i + 7] = a.coerceAtMost(1f)
        count++
    }
}

/** One frame for the renderer. */
class Frame3d(
    val camera: Camera3d,
    val lightViewProj: FloatArray,
    val draws: List<Draw>,
    val particles: Particles,
    val timeS: Float,
    /** Torch lights: [lightCount] of them, xyz and reach (4 floats each) and colour (3 floats each). */
    val lightPos: FloatArray,
    val lightColor: FloatArray,
    val lightCount: Int,
)

/** The 3D Arrow Duel's world for one game's [field] (owner 2026-12-10): fixed scenery plus what moves each frame. */
class Scene3d(val field: Field) {
    private val statics = Scenery.build(field)

    /** Every mesh, by id: the unit shapes ([SPHERE] … [BOX]), then the scenery. */
    val meshes: List<Mesh> = listOf(Shapes.sphere(), Shapes.cylinder(), Shapes.cone(), Shapes.box()) + statics.map { it.mesh }

    private val staticDraws = statics.mapIndexed { i, s ->
        Draw(FIRST_STATIC + i, Mat4.identity(), s.color, s.material, s.rough, shadow = s.shadow, cull = s.cull)
    }

    val lightViewProj: FloatArray = lightViewProj()

    private val torches = Scenery.torches(field).take(Shaders.MAX_LIGHTS)

    fun frame(s: Snapshot3d, camera: Camera3d): Frame3d {
        val out = ArrayList<Draw>(staticDraws.size + 160)
        out += staticDraws
        val particles = Particles()
        val timeS = (s.nowMs % 3_600_000L) / 1000f
        for (a in s.archers) archer(out, particles, a, timeS)
        arrows(out, particles, s.arrows, s.nowMs)
        for (hit in s.hits) hit(particles, hit, s.nowMs)
        val lightPos = FloatArray(Shaders.MAX_LIGHTS * 4)
        val lightColor = FloatArray(Shaders.MAX_LIGHTS * 3)
        torches.forEachIndexed { i, t ->
            val f = flicker(timeS, t.seed)
            lightPos[i * 4] = t.flame.x; lightPos[i * 4 + 1] = t.flame.y + 0.1f; lightPos[i * 4 + 2] = t.flame.z; lightPos[i * 4 + 3] = 10f
            lightColor[i * 3] = TORCH_LIGHT[0] * f; lightColor[i * 3 + 1] = TORCH_LIGHT[1] * f; lightColor[i * 3 + 2] = TORCH_LIGHT[2] * f
            flame(particles, t, timeS)
        }
        ambient(particles, timeS)
        return Frame3d(camera, lightViewProj, out, particles, timeS, lightPos, lightColor, torches.size)
    }

    // ---- Torches, embers, mist -------------------------------------------------------------------------------------

    private fun flicker(timeS: Float, seed: Int): Float =
        0.82f + 0.1f * sin(timeS * 9.3f + seed * 2.1f) + 0.08f * sin(timeS * 23.7f + seed * 5.3f)

    /** A torch's flame: a hot core, licking tongues, smoke and embers rising. */
    private fun flame(fx: Particles, t: Torch, timeS: Float) {
        val c = t.flame
        val f = flicker(timeS, t.seed)
        fx.add(c + V3(0f, 0.25f, 0f), 2.2f, 1f, 0.45f, 0.12f, 0.16f * f)
        for (k in 0 until 14) {
            val phase = (timeS * (2.2f + 0.6f * Noise.hash(k, t.seed, 141)) + Noise.hash(k, 1, 141)) % 1f
            val sway = sin(timeS * 7f + k * 1.7f) * 0.05f * phase
            val p = c + V3(sway + (Noise.hash(k, 2, 141) - 0.5f) * 0.12f * (1f - phase), phase * 0.55f, (Noise.hash(k, 3, 141) - 0.5f) * 0.1f)
            val size = 0.26f * (1f - phase * 0.7f)
            val (r, g, b) = when {
                phase < 0.25f -> Triple(1f, 0.92f, 0.6f)
                phase < 0.6f -> Triple(1f, 0.62f, 0.18f)
                else -> Triple(0.95f, 0.32f, 0.06f)
            }
            fx.add(p, size, r, g, b, (1f - phase) * 0.9f)
        }
        fx.add(c + V3(0f, 0.06f, 0f), 0.14f, 1f, 1f, 0.85f, 0.95f)
        // Smoke.
        for (k in 0 until 4) {
            val phase = (timeS * 0.45f + k / 4f) % 1f
            fx.add(c + V3(sin(timeS + k) * 0.15f * phase, 0.6f + phase * 1.6f, 0f), 0.3f + phase * 0.6f, 0.12f, 0.11f, 0.11f, (1f - phase) * 0.25f)
        }
        // Embers drifting up and away.
        for (k in 0 until 8) {
            val speed = 0.25f + 0.2f * Noise.hash(k, t.seed, 143)
            val phase = (timeS * speed + Noise.hash(k, 4, 143)) % 1f
            val drift = V3(sin(timeS * 1.3f + k * 2.3f) * 0.4f * phase + (Noise.hash(k, 5, 143) - 0.3f) * phase, phase * 3f, (Noise.hash(k, 6, 143) - 0.5f) * phase)
            val blink = 0.6f + 0.4f * sin(timeS * 13f + k * 3.1f)
            fx.add(c + V3(0f, 0.3f, 0f) + drift, 0.045f, 1f, 0.6f, 0.2f, (1f - phase) * blink)
        }
    }

    /** Embers drifting across the whole scene, and banks of mist in the distance. */
    private fun ambient(fx: Particles, timeS: Float) {
        for (k in 0 until 24) {
            val speed = 0.03f + 0.03f * Noise.hash(k, 1, 151)
            val phase = (timeS * speed + Noise.hash(k, 2, 151)) % 1f
            val x = -6f + 52f * Noise.hash(k, 3, 151) + sin(timeS * 0.4f + k) * 1.5f
            val y = -0.5f + 14f * phase
            val z = -6f + 9f * Noise.hash(k, 4, 151)
            val blink = 0.5f + 0.5f * sin(timeS * (3f + 4f * Noise.hash(k, 5, 151)) + k)
            fx.add(V3(x, y, z), 0.05f, 1f, 0.55f, 0.18f, 0.8f * blink * sin(phase * PI.toFloat()))
        }
        for (k in 0 until 14) {
            val x = -40f + 120f * Noise.hash(k, 6, 151) + timeS * 0.4f % 20f
            val z = -25f - 70f * Noise.hash(k, 7, 151)
            fx.add(V3(x, Scenery.groundAt(x, z) + 1.5f, z), 30f + 20f * Noise.hash(k, 8, 151), 0.075f, 0.09f, 0.12f, 0.1f)
        }
    }

    // ---- The archers -----------------------------------------------------------------------------------------------

    /**
     * One archer after the owner's archer models (2026-12-10): mine in a white hood and tunic with a steel breastplate,
     * steel pauldrons, knee guards and greaves, a golden-trimmed recurve bow; the other in dark cloth and dark leather
     * with dark iron and a dark bow. Both have a leather quiver on the back, leather bracers and gloves, and the jetpack.
     */
    private fun archer(out: MutableList<Draw>, fx: Particles, a: ArcherLook, timeS: Float) {
        val pose = a.pose
        fun at(i: Int, z: Float) = V3(pose[i].x.toFloat(), pose[i].y.toFloat(), z)
        val hip = at(ArcherBody.HIP, 0f)
        val neck = at(ArcherBody.NECK, 0f)
        val head = at(ArcherBody.HEAD, 0f)
        val up = (neck - hip).unit()
        val perp = V3(-up.y, up.x, 0f)
        val fwd = if ((at(ArcherBody.BOW_HAND, 0f) - head).dot(perp) >= 0f) perp else perp * -1f
        val zz = V3(0f, 0f, 1f)
        val mine = a.mine
        val cloth = if (mine) WHITE_CLOTH else DARK_CLOTH
        val thigh = if (mine) DARK_LEATHER else DARK_CLOTH
        val armour = if (mine) STEEL_ARMOUR else DARK_IRON
        val leather = if (mine) LEATHER else DARK_LEATHER
        val shinColor = if (mine) STEEL_ARMOUR else DARK_LEATHER
        val shinMaterial = if (mine) Shaders.METAL else Shaders.PLAIN
        // Fuller than before (owner 2026-12-10: "character thore size mein bde ho"), still inside the rules' hit areas.
        val g = BULK

        // Legs, the far one first: leather thighs, knee guards, greaves, boots.
        for ((knee, foot, z) in listOf(Triple(ArcherBody.BACK_KNEE, ArcherBody.BACK_FOOT, -0.11f), Triple(ArcherBody.FRONT_KNEE, ArcherBody.FRONT_FOOT, 0.11f))) {
            val h = hip + zz * z
            val k = at(knee, z)
            val f = at(foot, z)
            limb(out, h, k, 0.115f * g, thigh, Shaders.CLOTH, 0.8f)
            val shin = (k - f).unit()
            out += Draw(CYLINDER, Mat4.along(k, f + shin * 0.12f, 0.095f * g), shinColor, shinMaterial, 0.4f)
            ball(out, k + fwd * 0.03f, 0.1f * g, armour, Shaders.METAL, 0.35f)
            val toe = V3(fwd.x, 0f, 0f).let { if (it.length() < 0.1f) V3(1f, 0f, 0f) else it.unit() }
            ellipsoid(out, f + toe * 0.06f + V3(0f, 0.06f, 0f), toe * 0.19f, shin * 0.11f, zz * (0.085f * g), leather, Shaders.PLAIN, 0.6f)
        }
        // A tunic flaring over the hips, the breastplate (or dark leather) over the chest.
        ellipsoid(out, hip + up * 0.05f, fwd * (0.17f * g), up * 0.15f, zz * (0.2f * g), cloth, Shaders.CLOTH, 0.85f)
        out += Draw(CONE, frame(hip - up * 0.34f, fwd * (0.25f * g), zz * (0.27f * g), up * 0.78f), cloth, Shaders.CLOTH, 0.85f)
        if (mine) {
            ellipsoid(out, hip + up * 0.46f, fwd * (0.18f * g), up * 0.36f, zz * (0.225f * g), STEEL_ARMOUR, Shaders.METAL, 0.32f)
        } else {
            ellipsoid(out, hip + up * 0.46f, fwd * (0.18f * g), up * 0.36f, zz * (0.225f * g), DARK_LEATHER, Shaders.PLAIN, 0.55f)
        }
        // Belt with a buckle; a strap across the chest.
        out += Draw(CYLINDER, frame(hip + up * 0.1f, fwd * (0.19f * g), zz * (0.22f * g), up * 0.09f), if (mine) LEATHER else DARK_IRON, if (mine) Shaders.PLAIN else Shaders.METAL, 0.5f)
        out += Draw(BOX, frame(hip + up * 0.145f + fwd * (0.19f * g), fwd * 0.04f, up * 0.08f, zz * 0.08f), if (mine) TRIM_GOLD else DARK_IRON, Shaders.METAL, 0.3f)
        limb(out, neck - up * 0.08f + fwd * (0.13f * g) + zz * (0.18f * g), hip + up * 0.18f - fwd * (0.14f * g) + zz * (0.18f * g), 0.028f, leather, Shaders.PLAIN, 0.5f)

        // The quiver on the back, its arrows over the shoulder.
        val qBase = hip + up * 0.12f - fwd * (0.22f * g) - zz * (0.27f * g)
        val qTop = neck - up * 0.02f - fwd * (0.44f * g) - zz * (0.27f * g)
        val qAxis = (qTop - qBase).unit()
        out += Draw(CYLINDER, Mat4.along(qBase, qTop, 0.09f), leather, Shaders.PLAIN, 0.6f)
        ball(out, qBase, 0.09f, leather, Shaders.PLAIN, 0.6f)
        out += Draw(CYLINDER, Mat4.along(qTop - qAxis * 0.05f, qTop + qAxis * 0.01f, 0.1f), LEATHER, Shaders.PLAIN, 0.5f)
        val qSide = qAxis.cross(zz).unit()
        for (k in 0 until 4) {
            val o = qSide * ((k - 1.5f) * 0.035f) + zz * (if (k % 2 == 0) 0.02f else -0.02f)
            val tip = qTop + qAxis * 0.26f + o + qSide * ((k - 1.5f) * 0.012f)
            out += Draw(CYLINDER, Mat4.along(qTop - qAxis * 0.05f + o, tip, 0.011f), WOOD, Shaders.PLAIN, 0.6f)
            out += Draw(BOX, frame(tip - qAxis * 0.06f, qSide * 0.006f + zz * 0.05f, qAxis * 0.12f, qSide * 0.05f - zz * 0.006f), FEATHER, Shaders.CLOTH, 0.8f)
        }

        // The jetpack on the back: two tanks and nozzles; a flame while it fires.
        val pack = neck - up * 0.36f - fwd * (0.25f * g)
        for (side in floatArrayOf(-0.09f, 0.09f)) {
            val top = pack + up * 0.22f + zz * side
            val bottom = pack - up * 0.2f + zz * side
            out += Draw(CYLINDER, Mat4.along(bottom, top, 0.085f), if (mine) METAL else DARK_IRON, Shaders.METAL, 0.3f)
            ball(out, top, 0.085f, if (mine) METAL else DARK_IRON, Shaders.METAL, 0.3f)
            ball(out, bottom, 0.085f, if (mine) METAL else DARK_IRON, Shaders.METAL, 0.3f)
            val nozzle = bottom - up * 0.17f
            out += Draw(CONE, Mat4.along(nozzle, bottom - up * 0.02f, 0.06f), DARK_METAL, Shaders.PLAIN, 0.35f)
            if (a.jet && !a.fallen) {
                val flicker = 0.75f + 0.25f * sin(timeS * 47f + side * 30f)
                for (k in 0 until 16) {
                    val t = k / 16f
                    val p = nozzle - up * (t * 0.95f * flicker) + fwd * (0.03f * sin(timeS * 31f + k))
                    val (r, g, b) = when {
                        t < 0.15f -> Triple(1f, 0.97f, 0.85f)
                        t < 0.45f -> Triple(1f, 0.78f, 0.28f)
                        else -> Triple(1f, 0.42f, 0.1f)
                    }
                    fx.add(p, 0.2f * (1f - t * 0.55f), r, g, b, (1f - t) * 0.85f)
                }
                fx.add(nozzle - up * 0.15f, 0.55f, 1f, 0.6f, 0.2f, 0.25f)
            }
        }

        // Neck and head: the face in the shadow of a hood, with a scarf round the neck.
        limb(out, neck - up * 0.06f, neck + up * 0.14f, 0.075f * g, SKIN, Shaders.SKIN, 0.6f)
        ellipsoid(out, neck + up * 0.02f, fwd * (0.14f * g), up * 0.09f, zz * (0.18f * g), cloth, Shaders.CLOTH, 0.85f)
        ellipsoid(out, head, fwd * 0.25f, up * 0.27f, zz * 0.235f, SKIN, Shaders.SKIN, 0.6f)
        for (ez in floatArrayOf(-0.09f, 0.09f)) ball(out, head + fwd * 0.205f + up * 0.02f + zz * (ez * 1.12f), 0.034f, EYE, Shaders.PLAIN, 0.15f)
        ball(out, head + fwd * 0.25f - up * 0.035f, 0.045f, SKIN, Shaders.SKIN, 0.6f)
        // The hood: over the top and back of the head, open at the face, with a peak behind.
        ellipsoid(out, head - fwd * 0.08f + up * 0.04f, fwd * 0.3f, up * 0.32f, zz * 0.28f, cloth, Shaders.CLOTH, 0.85f)
        out += Draw(CONE, Mat4.along(head - fwd * 0.12f + up * 0.12f, head - fwd * 0.44f + up * 0.0f, 0.14f), cloth, Shaders.CLOTH, 0.85f)

        // Arms: pauldrons, cloth sleeves, leather bracers and gloves; the bow arm reaches out, the other draws.
        val zb = 0.25f
        val shoulder = neck - up * 0.09f
        val bowShoulder = shoulder + zz * (0.17f * g) + fwd * 0.03f
        val drawShoulder = shoulder - zz * (0.1f * g) - fwd * 0.04f
        val bowElbow = at(ArcherBody.BOW_ELBOW, 0.22f)
        val bowHand = at(ArcherBody.BOW_HAND, zb)
        val backElbow = at(ArcherBody.BACK_ELBOW, 0.08f)
        val backHand = at(ArcherBody.BACK_HAND, zb)
        for ((s, e, h) in listOf(Triple(drawShoulder, backElbow, backHand), Triple(bowShoulder, bowElbow, bowHand))) {
            ellipsoid(out, s + up * 0.04f, fwd * (0.135f * g), up * 0.1f * g, zz * (0.125f * g), armour, Shaders.METAL, 0.32f)
            limb(out, s, e, 0.075f * g, cloth, Shaders.CLOTH, 0.8f)
            limb(out, e, h, 0.058f * g, cloth, Shaders.CLOTH, 0.8f)
            out += Draw(CYLINDER, Mat4.along(e + (h - e) * 0.2f, e + (h - e) * 0.92f, 0.07f * g), leather, Shaders.PLAIN, 0.5f)
            ball(out, h, 0.07f * g, leather, Shaders.PLAIN, 0.55f)
        }

        // The recurve bow in the plane z = zb, across the aim: limbs bending out and their tips curling back, a leather
        // grip, trim at the grip and the tips; the string to the drawing hand while aiming.
        val len = kotlin.math.sqrt(a.aim.x * a.aim.x + a.aim.y * a.aim.y)
        val u = if (len < 1e-6) V3(fwd.x, fwd.y, 0f) else V3((a.aim.x / len).toFloat(), (a.aim.y / len).toFloat(), 0f)
        var n = V3(-u.y, u.x, 0f)
        if (n.y < 0f) n = n * -1f
        val pull = 0.1f * a.draw.toFloat()
        fun bowAt(s: Float): V3 {
            val t = kotlin.math.abs(s)
            return bowHand + n * (s * 0.74f) + u * (recurve(t) * 1.09f - pull * t * t + 0.02f)
        }
        val wood = if (mine) WOOD else DARK_WOOD
        val trim = if (mine) TRIM_GOLD else DARK_IRON
        val steps = 16
        for (i in 0 until steps) {
            val s0 = -1f + 2f * i / steps
            val s1 = -1f + 2f * (i + 1) / steps
            val mid = kotlin.math.abs((s0 + s1) / 2f)
            out += Draw(CYLINDER, Mat4.along(bowAt(s0), bowAt(s1), 0.03f - 0.012f * mid), wood, Shaders.PLAIN, 0.45f)
        }
        out += Draw(CYLINDER, Mat4.along(bowAt(-0.12f), bowAt(0.12f), 0.04f), LEATHER, Shaders.PLAIN, 0.6f)
        for (t in floatArrayOf(-0.96f, -0.21f, 0.21f, 0.96f)) {
            val d = (bowAt(t + 0.03f) - bowAt(t - 0.03f)).unit()
            out += Draw(CYLINDER, Mat4.along(bowAt(t) - d * 0.035f, bowAt(t) + d * 0.035f, if (kotlin.math.abs(t) > 0.5f) 0.028f else 0.038f), trim, Shaders.METAL, 0.28f)
        }
        val tipTop = bowAt(1f)
        val tipBottom = bowAt(-1f)
        val nock = if (a.draw > 0.0 && !a.fallen) backHand else (tipTop + tipBottom) / 2f
        out += Draw(CYLINDER, Mat4.along(tipTop, nock, 0.006f), STRING, Shaders.PLAIN, 0.5f)
        out += Draw(CYLINDER, Mat4.along(nock, tipBottom, 0.006f), STRING, Shaders.PLAIN, 0.5f)
        val nocked = a.nocked
        if (nocked != null && a.draw > 0.0 && !a.fallen) {
            val tail = backHand - u * 0.04f
            arrow(out, fx, tail + u * (0.85f * ARROW_SIZE), u, nocked, 0f, timeS)
        }

        // Frozen: a block of ice around it.
        if (a.frozen && !a.fallen) {
            val c = V3(hip.x, hip.y + 0.55f, 0f)
            out += Draw(BOX, frame(c, V3(1.15f, 0f, 0f), V3(0f, 2.55f, 0f), V3(0f, 0f, 0.95f)), ICE_TINT, Shaders.ICE, 0.1f, alpha = 0.32f, shadow = false)
            fx.add(c + V3(0.45f, 1.05f, 0.5f), 0.25f, 1f, 1f, 1f, 0.6f + 0.3f * sin(timeS * 5f))
        }
    }

    /** The bow's profile (the owner's recurve, 2026-12-10): how far a limb stands out towards the target at [t] (0 the grip, 1 a tip), in metres. */
    private fun recurve(t: Float): Float {
        val ts = floatArrayOf(0f, 0.18f, 0.37f, 0.55f, 0.76f, 0.9f, 1f)
        val vs = floatArrayOf(0f, 0.035f, 0.06f, 0.045f, -0.02f, -0.085f, -0.16f)
        for (i in 1 until ts.size) if (t <= ts[i]) {
            val f = (t - ts[i - 1]) / (ts[i] - ts[i - 1])
            return vs[i - 1] + (vs[i] - vs[i - 1]) * f
        }
        return vs.last()
    }

    // ---- Arrows, trails, bursts ------------------------------------------------------------------------------------

    private fun arrows(out: MutableList<Draw>, fx: Particles, arrows: List<LiveArrow>, nowMs: Long) {
        for (arrow in arrows) {
            val t = (nowMs - arrow.startMs) / 1000.0
            val flight = arrow.flight
            val landed = t >= flight.duration
            if (arrow.kind == ArrowKind.BOMB && landed) {
                val since = t - flight.duration
                if (since < 1.2) burst(out, fx, flight.points.last(), (since / 1.2).toFloat())
                continue
            }
            val (p, heading) = if (landed) restingPoint(flight) else flight.at(t) to flight.headingAt(t)
            if (!landed) trail(out, fx, arrow, t)
            val l = kotlin.math.sqrt(heading.x * heading.x + heading.y * heading.y)
            val u = if (l < 1e-9) V3(1f, 0f, 0f) else V3((heading.x / l).toFloat(), (heading.y / l).toFloat(), 0f)
            arrow(out, fx, V3(p.x.toFloat(), p.y.toFloat(), 0f), u, arrow.kind, t.toFloat(), (nowMs % 3_600_000L) / 1000f)
        }
    }

    /**
     * One arrow with its tip at [tip] flying along [u]; the axe spins with [spin]. Drawn [ARROW_SIZE] times its old size
     * (owner 2026-12-10, "arrow bhi 30% bde ho"), grown back from the tip, which is where the rules have it.
     */
    private fun arrow(out: MutableList<Draw>, fx: Particles, tip: V3, u: V3, kind: ArrowKind, spin: Float, timeS: Float) {
        val parts = ArrayList<Draw>(16)
        val sparks = Particles()
        arrowParts(parts, sparks, tip, u, kind, spin, timeS)
        val k = ARROW_SIZE
        val grow = Mat4.mul(Mat4.translation(tip.x, tip.y, tip.z), Mat4.mul(Mat4.scale(k, k, k), Mat4.translation(-tip.x, -tip.y, -tip.z)))
        for (d in parts) out += Draw(d.mesh, Mat4.mul(grow, d.model), d.color, d.material, d.rough, d.alpha, d.shadow, d.cull)
        val p = sparks.data
        for (i in 0 until sparks.count) {
            val j = i * 8
            fx.add(tip + (V3(p[j], p[j + 1], p[j + 2]) - tip) * k, p[j + 3] * k, p[j + 4], p[j + 5], p[j + 6], p[j + 7])
        }
        // A glint on the head so the arrow reads against the night (owner: "arrow clear dikha").
        if (kind != ArrowKind.AXE && kind != ArrowKind.BOMB) fx.add(tip - u * 0.08f, 0.32f, 0.85f, 0.92f, 1f, 0.22f)
    }

    private fun arrowParts(out: MutableList<Draw>, fx: Particles, tip: V3, u: V3, kind: ArrowKind, spin: Float, timeS: Float) {
        val zz = V3(0f, 0f, 1f)
        val side = V3(-u.y, u.x, 0f)
        when (kind) {
            ArrowKind.AXE -> {
                val a = spin * 14f
                val d = V3(cos(a), sin(a), 0f)
                val e = V3(-d.y, d.x, 0f)
                val end = tip + d * 0.4f
                out += Draw(CYLINDER, Mat4.along(tip - d * 0.4f, end + d * 0.04f, 0.035f), LEATHER, Shaders.PLAIN, 0.5f)
                out += Draw(BOX, frame(end + e * 0.15f - d * 0.12f, e * 0.32f, d * 0.3f, zz * 0.035f), STEEL, Shaders.PLAIN, 0.18f)
                out += Draw(BOX, frame(end + e * 0.31f - d * 0.12f, e * 0.04f, d * 0.4f, zz * 0.02f), EDGE, Shaders.PLAIN, 0.1f)
            }
            ArrowKind.BOMB -> {
                ball(out, tip, 0.24f, BOMB_SHELL, Shaders.PLAIN, 0.25f)
                val neck = tip - u * 0.2f
                out += Draw(CYLINDER, Mat4.along(tip - u * 0.16f, neck - u * 0.06f, 0.07f), DARK_METAL, Shaders.PLAIN, 0.3f)
                val fuse = neck - u * 0.2f + side * 0.06f
                out += Draw(CYLINDER, Mat4.along(neck - u * 0.05f, fuse, 0.018f), LEATHER, Shaders.PLAIN, 0.8f)
                val flicker = 0.6f + 0.4f * sin(spin * 50f + timeS * 9f)
                fx.add(fuse, 0.22f * flicker + 0.1f, 1f, 0.86f, 0.4f, 0.9f)
                fx.add(fuse, 0.06f, 1f, 1f, 1f, 1f)
            }
            else -> {
                // The owner's steel arrow (2026-12-10): a wooden shaft with leather bindings, a steel socket and a flat
                // broadhead, a dark nock and three grey feathers. The special kinds glow at the head and the feathers.
                val tail = tip - u * 0.85f
                val glowing = kind != ArrowKind.NORMAL
                out += Draw(CYLINDER, Mat4.along(tail, tip - u * 0.15f, 0.014f), WOOD_SHAFT, Shaders.PLAIN, 0.6f)
                out += Draw(CYLINDER, Mat4.along(tip - u * 0.22f, tip - u * 0.175f, 0.018f), LEATHER, Shaders.PLAIN, 0.6f)
                out += Draw(CYLINDER, Mat4.along(tail + u * 0.15f, tail + u * 0.195f, 0.018f), LEATHER, Shaders.PLAIN, 0.6f)
                out += Draw(CONE, Mat4.along(tip - u * 0.17f, tip - u * 0.1f, 0.02f), BLADE, Shaders.METAL, 0.25f)
                out += Draw(CYLINDER, Mat4.along(tip - u * 0.17f, tip - u * 0.12f, 0.019f), BLADE, Shaders.METAL, 0.25f)
                val headColor = if (glowing) kindColor(kind) else BLADE
                out += Draw(CONE, frame(tip - u * 0.14f, side * 0.048f, zz * 0.017f, u * 0.14f), headColor, if (glowing) Shaders.GLOW else Shaders.METAL, 0.2f, cull = false)
                out += Draw(CYLINDER, Mat4.along(tail - u * 0.01f, tail + u * 0.03f, 0.017f), DARK_WOOD, Shaders.PLAIN, 0.6f)
                val fletch = if (glowing) kindColor(kind) else FEATHER
                for (k in 0 until 3) {
                    val ang = k * 2f * PI.toFloat() / 3f + 0.5f
                    val d = side * cos(ang) + zz * sin(ang)
                    out += Draw(BOX, frame(tail + u * 0.11f + d * 0.035f, u * 0.17f, d * 0.05f, d.cross(u) * 0.006f), fletch, Shaders.CLOTH, 0.8f)
                    out += Draw(BOX, frame(tail + u * 0.07f + d * 0.055f, u * 0.08f, d * 0.03f, d.cross(u) * 0.006f), fletch, Shaders.CLOTH, 0.8f)
                }
                if (glowing) {
                    val c = kindColor(kind)
                    fx.add(tip, 0.7f, c[0], c[1], c[2], 0.5f)
                }
            }
        }
    }

    private fun trail(out: MutableList<Draw>, fx: Particles, arrow: LiveArrow, t: Double) {
        val pts = arrow.flight.points
        val i = (t / Arrow.DT).toInt().coerceIn(0, pts.size - 1)
        fun pt(k: Int, dy: Double = 0.0): V3 = pts[(i - k).coerceAtLeast(0)].let { V3(it.x.toFloat(), (it.y + dy).toFloat(), 0f) }
        when (arrow.kind) {
            ArrowKind.LIGHTNING -> {
                var prev = pt(0)
                for (k in 3..27 step 3) {
                    val jitter = 0.2 * sin(k * 2.7 + t * 40)
                    val p = pt(k, jitter) + V3(0f, 0f, (0.15 * sin(k * 1.9 + t * 33)).toFloat())
                    out += Draw(CYLINDER, Mat4.along(prev, p, 0.034f), BOLT, Shaders.GLOW, 0f, shadow = false)
                    fx.add(p, 0.55f, 1f, 0.93f, 0.45f, 0.42f * (1f - k / 30f))
                    prev = p
                }
            }
            ArrowKind.AXE -> Unit
            ArrowKind.NORMAL -> for (k in 1..12) fx.add(pt(k * 2), 0.1f * (1f - k / 16f), 0.9f, 0.95f, 1f, 0.42f * (1f - k / 13f))
            ArrowKind.BOMB -> for (k in 1..10) {
                val fade = 1f - k / 11f
                fx.add(pt(k * 3, 0.03 * k), 0.17f + 0.35f * (1f - fade), 0.7f, 0.68f, 0.7f, 0.5f * fade)
            }
            else -> for (k in 1..16) {
                val fade = 1f - k / 17f
                val c = when {
                    arrow.kind == ArrowKind.FIRE && k % 2 == 0 -> floatArrayOf(1f, 0.84f, 0.32f)
                    arrow.kind == ArrowKind.FIRE -> floatArrayOf(1f, 0.45f, 0.1f)
                    k % 3 == 0 -> floatArrayOf(1f, 1f, 1f)
                    else -> floatArrayOf(0.55f, 0.9f, 1f)
                }
                val rise = if (arrow.kind == ArrowKind.FIRE) 0.02 * k else -0.005 * k
                fx.add(pt(k * 2, rise), 0.12f + 0.32f * fade, c[0], c[1], c[2], 0.95f * fade)
            }
        }
    }

    /** A bomb's blast, [p] 0..1: a flash, a fireball and sparks, then smoke rising. */
    private fun burst(out: MutableList<Draw>, fx: Particles, at: Vec, p: Float) {
        val c = V3(at.x.toFloat(), at.y.toFloat().coerceAtLeast(0.1f), 0f)
        val r = Arrow.BLAST_RADIUS.toFloat()
        if (p < 0.12f) fx.add(c, r * 2.6f, 1f, 0.95f, 0.75f, 1f - p / 0.12f)
        if (p < 0.3f) out += Draw(SPHERE, frame(c, V3(1f, 0f, 0f) * (r * (0.35f + p)), V3(0f, 1f, 0f) * (r * (0.35f + p)), V3(0f, 0f, 1f) * (r * (0.35f + p))), FIREBALL, Shaders.GLOW, 0f, alpha = 1f - p / 0.3f, shadow = false)
        for (k in 0 until 30) {
            val h1 = Noise.hash(k, 1, 91)
            val h2 = Noise.hash(k, 2, 91)
            val a = 2f * PI.toFloat() * h1
            val dir = V3(cos(a), sin(a) * 0.7f + 0.35f, (h2 - 0.5f) * 1.4f).unit()
            val dist = r * (0.15f + 0.75f * p) * (0.55f + 0.45f * h2)
            val pos = c + dir * dist + V3(0f, r * 0.55f * p * p, 0f)
            val size = r * (0.45f + 0.7f * p) * (0.7f + 0.5f * Noise.hash(k, 3, 91))
            if (p < 0.35f) {
                val q = p / 0.35f
                fx.add(pos, size, 1f, 0.9f - 0.45f * q, 0.55f - 0.45f * q, 0.95f)
            } else {
                val q = (p - 0.35f) / 0.65f
                val g = 0.32f + 0.12f * h1
                fx.add(pos, size * (1f + 0.4f * q), g, g * 0.95f, g, (1f - q) * 0.75f)
            }
        }
        if (p < 0.5f) for (k in 0 until 18) {
            val a = 2f * PI.toFloat() * Noise.hash(k, 4, 91)
            val speed = 4f + 5f * Noise.hash(k, 5, 91)
            val tt = p * 1.2f
            val pos = c + V3(cos(a) * speed * tt, sin(a) * speed * tt - 5f * tt * tt, (Noise.hash(k, 6, 91) - 0.5f) * 2f * tt)
            fx.add(pos, 0.08f, 1f, 0.85f, 0.4f, 1f - p * 2f)
        }
    }

    /** Sparks where an arrow struck, and a puff of fire or frost. */
    private fun hit(fx: Particles, hit: HitMark, nowMs: Long) {
        val t = (nowMs - hit.atMs) / 1000f
        if (hit.part == HitPart.MISS || t < 0f || t > 0.6f) return
        val c = V3(hit.at.x.toFloat(), hit.at.y.toFloat(), 0.1f)
        val p = t / 0.6f
        val kc = kindColor(hit.kind)
        fx.add(c, 0.6f + 2f * p, 1f, 1f, 1f, (1f - p) * 0.6f)
        for (k in 0 until 24) {
            val a = 2f * PI.toFloat() * Noise.hash(k, 7, hit.atMs.toInt())
            val speed = 2.5f + 3f * Noise.hash(k, 8, hit.atMs.toInt())
            val pos = c + V3(cos(a) * speed * t, sin(a) * speed * t - 6f * t * t, (Noise.hash(k, 9, hit.atMs.toInt()) - 0.5f) * 2f * t)
            val col = if (k % 2 == 0) GOLD else kc
            fx.add(pos, 0.1f + 0.06f * (1f - p), col[0], col[1], col[2], 1f - p)
        }
        if (hit.kind == ArrowKind.FIRE || hit.kind == ArrowKind.ICE) {
            for (k in 0 until 8) {
                val a = 2f * PI.toFloat() * k / 8f
                fx.add(c + V3(cos(a) * 0.4f, sin(a) * 0.4f + p * 0.8f, 0f), 0.5f + 0.45f * p, kc[0], kc[1], kc[2], (1f - p) * 0.65f)
            }
        }
    }

    // ---- Helpers ---------------------------------------------------------------------------------------------------

    private fun ball(out: MutableList<Draw>, c: V3, r: Float, color: FloatArray, material: Int, rough: Float) {
        out += Draw(SPHERE, frame(c, V3(r, 0f, 0f), V3(0f, r, 0f), V3(0f, 0f, r)), color, material, rough)
    }

    private fun ellipsoid(out: MutableList<Draw>, c: V3, ax: V3, ay: V3, az: V3, color: FloatArray, material: Int, rough: Float) {
        out += Draw(SPHERE, frame(c, ax, ay, az), color, material, rough)
    }

    /** A rounded limb from [a] to [b]: a tube with a ball at the far end. */
    private fun limb(out: MutableList<Draw>, a: V3, b: V3, r: Float, color: FloatArray, material: Int, rough: Float) {
        out += Draw(CYLINDER, Mat4.along(a, b, r), color, material, rough)
        ball(out, b, r, color, material, rough)
    }

    private fun lightViewProj(): FloatArray {
        val centre = V3(20f, 4f, -4f)
        val view = Mat4.lookAt(centre + SUN * 90f, centre, V3(0f, 1f, 0f))
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        var minZ = Float.MAX_VALUE; var maxZ = -Float.MAX_VALUE
        for (x in floatArrayOf(-16f, 56f)) for (y in floatArrayOf(-1f, 24f)) for (z in floatArrayOf(-24f, 10f)) {
            val p = Mat4.transform(view, x, y, z)
            minX = min(minX, p[0]); maxX = maxOf(maxX, p[0])
            minY = min(minY, p[1]); maxY = maxOf(maxY, p[1])
            minZ = min(minZ, p[2]); maxZ = maxOf(maxZ, p[2])
        }
        return Mat4.mul(Mat4.ortho(minX, maxX, minY, maxY, -maxZ - 5f, -minZ + 5f), view)
    }

    companion object {
        const val SPHERE = 0
        const val CYLINDER = 1
        const val CONE = 2
        const val BOX = 3
        const val FIRST_STATIC = 4

        /** Towards the moon: from the upper left and from the viewer's side (the shader's "sun"). */
        val SUN = V3(-0.5f, 0.68f, 0.54f).unit()
        val SUN_COLOR = floatArrayOf(0.5f, 0.6f, 0.85f)

        /** How much bigger the arrows are drawn than at first (owner 2026-12-10: 30 %). */
        const val ARROW_SIZE = 1.3f

        /** How much fuller the archers are drawn across (owner 2026-12-10); their height stays the rules' height. */
        const val BULK = 1.2f

        /** Air thickness: how fast far things fade into the night. */
        const val FOG = 0.0016f

        // Colours (screen colours; the shader turns them into light).
        // After the owner's asset studio (2026-12-10).
        private val WHITE_CLOTH = floatArrayOf(0.84f, 0.86f, 0.88f)
        private val DARK_CLOTH = floatArrayOf(0.15f, 0.16f, 0.18f)
        private val STEEL_ARMOUR = floatArrayOf(0.55f, 0.59f, 0.65f)
        private val DARK_IRON = floatArrayOf(0.22f, 0.23f, 0.26f)
        private val DARK_LEATHER = floatArrayOf(0.16f, 0.13f, 0.11f)
        private val TRIM_GOLD = floatArrayOf(0.85f, 0.65f, 0.29f)
        private val DARK_WOOD = floatArrayOf(0.22f, 0.14f, 0.1f)
        private val BLADE = floatArrayOf(0.74f, 0.79f, 0.84f)
        private val FEATHER = floatArrayOf(0.72f, 0.75f, 0.78f)
        private val WOOD_SHAFT = floatArrayOf(0.64f, 0.46f, 0.28f)
        private val SKIN = floatArrayOf(0.84f, 0.63f, 0.5f)
        private val TORCH_LIGHT = floatArrayOf(2.6f, 1.25f, 0.4f)
        private val EYE = floatArrayOf(0.08f, 0.06f, 0.05f)
        private val LEATHER = floatArrayOf(0.36f, 0.22f, 0.14f)
        private val WOOD = floatArrayOf(0.5f, 0.32f, 0.17f)
        private val STRING = floatArrayOf(0.84f, 0.8f, 0.72f)
        private val METAL = floatArrayOf(0.6f, 0.65f, 0.72f)
        private val DARK_METAL = floatArrayOf(0.3f, 0.32f, 0.36f)
        private val STEEL = floatArrayOf(0.78f, 0.8f, 0.84f)
        private val EDGE = floatArrayOf(0.95f, 0.96f, 0.98f)
        private val BOMB_SHELL = floatArrayOf(0.2f, 0.2f, 0.26f)
        private val BOLT = floatArrayOf(1f, 0.96f, 0.7f)
        private val FIREBALL = floatArrayOf(1f, 0.7f, 0.3f)
        private val ICE_TINT = floatArrayOf(0.75f, 0.92f, 1f)
        private val GOLD = floatArrayOf(1f, 0.85f, 0.35f)

        fun kindColor(kind: ArrowKind): FloatArray = when (kind) {
            ArrowKind.FIRE -> floatArrayOf(1f, 0.48f, 0.1f)
            ArrowKind.ICE -> floatArrayOf(0.5f, 0.89f, 1f)
            ArrowKind.LIGHTNING -> floatArrayOf(1f, 0.89f, 0.3f)
            ArrowKind.AXE -> floatArrayOf(0.72f, 0.75f, 0.8f)
            ArrowKind.BOMB -> floatArrayOf(1f, 0.3f, 0.3f)
            ArrowKind.NORMAL -> floatArrayOf(0.95f, 0.95f, 0.95f)
        }

        /** A model matrix whose x, y and z axes are [ax], [ay], [az] and whose origin is [c]. */
        fun frame(c: V3, ax: V3, ay: V3, az: V3): FloatArray = floatArrayOf(
            ax.x, ax.y, ax.z, 0f,
            ay.x, ay.y, ay.z, 0f,
            az.x, az.y, az.z, 0f,
            c.x, c.y, c.z, 1f,
        )

        /** Where an arrow that stuck in the ground rests: its tip only a little way in. */
        fun restingPoint(flight: Flight): Pair<Vec, Vec> {
            val end = flight.end
            var i = flight.points.size - 1
            if (end is FlightEnd.Stuck && end.at.y < 0) {
                while (i > 1 && flight.points[i].y < -0.25) i--
            }
            val p = flight.points[i]
            val q = flight.points[(i - 1).coerceAtLeast(0)]
            return p to Vec(p.x - q.x, p.y - q.y)
        }
    }
}
