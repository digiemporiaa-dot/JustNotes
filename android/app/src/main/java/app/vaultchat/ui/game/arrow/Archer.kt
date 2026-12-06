package app.vaultchat.ui.game.arrow

import app.vaultchat.domain.game.arrow.Field
import app.vaultchat.domain.game.arrow.HitPart
import app.vaultchat.domain.game.arrow.Side
import app.vaultchat.domain.game.arrow.Vec
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The look of one archer in Arrow Duel (D-33): a stick figure that aims its bow, flinches when struck and, when it
 * loses, falls as a ragdoll. Only for the screen; the game's rules never read it, so it may differ between phones.
 *
 * Points are world metres. Indices: see [HEAD] … [BACK_HAND].
 */
class ArcherBody(val side: Side) {
    /** Faces the other archer: +1 to the right. */
    private val facing = if (side == Side.LEFT) 1.0 else -1.0

    /** Upper-body lean in radians (counter-clockwise), springing back after a hit. */
    private var lean = 0.0
    private var leanSpeed = 0.0

    private var points: Array<Vec>? = null
    private var previous: Array<Vec>? = null
    private var sticks: List<Triple<Int, Int, Double>> = emptyList()

    /** How hard the archer was just struck, 0..1 (for its face). */
    val flinch: Double get() = (abs(lean) * 2.5).coerceAtMost(1.0)

    /** True once the archer has fallen. */
    val fallen: Boolean get() = points != null

    /** A hit by an arrow flying along [push]: the body is knocked back, the head most. */
    fun hit(part: HitPart, push: Vec) {
        val strength = when (part) {
            HitPart.HEAD -> 5.0
            HitPart.BODY -> 3.5
            HitPart.SPLASH -> 4.0
            HitPart.LEGS -> 2.0
            HitPart.MISS -> 0.0
        }
        val dir = if (push.x == 0.0) -facing else Math.signum(push.x)
        leanSpeed += -dir * strength
        points?.let { p ->
            // Already down: the arrow still knocks it.
            val i = if (part == HitPart.HEAD) HEAD else HIP
            previous!![i] = Vec(p[i].x - dir * 0.05, p[i].y)
        }
    }

    /** Falls from its pose at the moment of defeat, thrown along [push]. */
    fun fall(feet: Vec, aim: Vec, push: Vec, timeS: Double) {
        if (fallen) return
        val start = pose(feet, aim, 0.0, timeS)
        val dir = if (push.x == 0.0) -facing else Math.signum(push.x)
        points = start
        previous = Array(start.size) { i ->
            // Higher points are thrown harder, so the body tips over.
            val height = (start[i].y - feet.y).coerceAtLeast(0.0)
            Vec(start[i].x - dir * (0.6 + height * 1.6) * STEP, start[i].y - 1.2 * STEP)
        }
        sticks = BONES.map { (a, b) -> Triple(a, b, dist(start[a], start[b])) } +
            // Keeps the head above the hips and the legs apart, so it does not fold into a knot.
            listOf(Triple(HEAD, HIP, dist(start[HEAD], start[HIP]) * 0.9), Triple(FRONT_FOOT, BACK_FOOT, 0.3))
    }

    /** Back on its feet (a new game). */
    fun reset() {
        points = null
        previous = null
        lean = 0.0
        leanSpeed = 0.0
    }

    /** Moves the flinch spring, or the fallen body, on by [dt] seconds. */
    fun step(dt: Double, field: Field) {
        // A damped spring: the archer sways back upright in about half a second.
        val accel = -60.0 * lean - 9.0 * leanSpeed
        leanSpeed += accel * dt
        lean = (lean + leanSpeed * dt).coerceIn(-1.1, 1.1)
        val p = points ?: return
        val q = previous!!
        var left = dt
        while (left > 0) {
            val h = minOf(STEP, left)
            left -= h
            for (i in p.indices) {
                val now = p[i]
                val vx = (now.x - q[i].x) * 0.995
                val vy = (now.y - q[i].y) * 0.995
                q[i] = now
                p[i] = Vec(now.x + vx, now.y + vy - 14.0 * h * h)
            }
            repeat(6) {
                for ((a, b, length) in sticks) {
                    val dx = p[b].x - p[a].x
                    val dy = p[b].y - p[a].y
                    val d = sqrt(dx * dx + dy * dy).coerceAtLeast(1e-6)
                    if (a == HEAD && b == HIP && d >= length) continue
                    if (a == FRONT_FOOT && d >= length) continue
                    val k = (d - length) / d * 0.5
                    p[a] = Vec(p[a].x + dx * k, p[a].y + dy * k)
                    p[b] = Vec(p[b].x - dx * k, p[b].y - dy * k)
                }
                for (i in p.indices) p[i] = collide(field, q[i], p[i]).also { if (it !== p[i]) q[i] = Vec(q[i].x + (it.x - q[i].x) * 0.6, it.y) }
            }
        }
    }

    /**
     * Where the joints are: standing with the bow along [aim] (a direction) drawn by [draw] (0..1), or fallen. [stride]
     * (0..1) swings the legs while it walks; [airborne] tucks them up while it flies or falls (owner 2026-12-06).
     */
    fun pose(feet: Vec, aim: Vec, draw: Double, timeS: Double, stride: Double = 0.0, airborne: Boolean = false): Array<Vec> {
        points?.let { return it.copyOf() }
        val d = facing
        val breathe = 0.012 * sin(timeS * 2.2 + if (side == Side.LEFT) 0.0 else 1.3)
        val hip = Vec(feet.x, feet.y + 0.95)
        fun upper(x: Double, y: Double): Vec {
            // Rotated about the hip by the lean.
            val c = cos(lean)
            val s = sin(lean)
            return Vec(hip.x + x * c - y * s, hip.y + x * s + y * c)
        }
        val neck = upper(0.0, 0.8 + breathe)
        val head = upper(0.0, 1.1 + breathe)
        val shoulder = upper(0.0, 0.68 + breathe)
        val len = sqrt(aim.x * aim.x + aim.y * aim.y)
        val u = if (len < 1e-6) Vec(d * 0.94, 0.34) else Vec(aim.x / len, aim.y / len)
        // Perpendicular, towards the archer's back-and-down side.
        val n = Vec(-u.y * d, u.x * d)
        val bowHand = Vec(shoulder.x + u.x * 0.55, shoulder.y + u.y * 0.55)
        val bowElbow = Vec(shoulder.x + u.x * 0.3 - n.x * 0.04, shoulder.y + u.y * 0.3 - n.y * 0.04)
        val pull = 0.42 - 0.5 * draw
        val backHand = Vec(shoulder.x + u.x * pull, shoulder.y + u.y * pull)
        val backElbow = Vec(shoulder.x + u.x * (pull * 0.4) + n.x * 0.16, shoulder.y + u.y * (pull * 0.4) + n.y * 0.16 - 0.06)
        // Legs: a walk cycle from how far the feet have come, or bent back in the air.
        val phase = feet.x * 3.4
        val swing = 0.2 * stride * sin(phase)
        val lift = 0.12 * stride
        val (frontKnee, frontFoot, backKnee, backFoot) = if (airborne) {
            listOf(Vec(feet.x + d * 0.16, feet.y + 0.5), Vec(feet.x - d * 0.02, feet.y + 0.12), Vec(feet.x - d * 0.04, feet.y + 0.5), Vec(feet.x - d * 0.26, feet.y + 0.16))
        } else {
            listOf(
                Vec(feet.x + d * (0.12 + swing * 0.5), feet.y + 0.48),
                Vec(feet.x + d * (0.22 + swing), feet.y + lift * maxOf(0.0, sin(phase))),
                Vec(feet.x - d * (0.1 + swing * 0.5), feet.y + 0.48),
                Vec(feet.x - d * (0.2 + swing), feet.y + lift * maxOf(0.0, -sin(phase))),
            )
        }
        return arrayOf(
            head,
            neck,
            hip,
            frontKnee,
            frontFoot,
            backKnee,
            backFoot,
            bowElbow,
            bowHand,
            backElbow,
            backHand,
        )
    }

    companion object {
        const val HEAD = 0
        const val NECK = 1
        const val HIP = 2
        const val FRONT_KNEE = 3
        const val FRONT_FOOT = 4
        const val BACK_KNEE = 5
        const val BACK_FOOT = 6
        const val BOW_ELBOW = 7
        const val BOW_HAND = 8
        const val BACK_ELBOW = 9
        const val BACK_HAND = 10

        /** The limbs drawn as lines. */
        val BONES = listOf(
            HEAD to NECK,
            NECK to HIP,
            HIP to FRONT_KNEE,
            FRONT_KNEE to FRONT_FOOT,
            HIP to BACK_KNEE,
            BACK_KNEE to BACK_FOOT,
            NECK to BOW_ELBOW,
            BOW_ELBOW to BOW_HAND,
            NECK to BACK_ELBOW,
            BACK_ELBOW to BACK_HAND,
        )

        private const val STEP = 1.0 / 120

        private fun dist(a: Vec, b: Vec): Double {
            val dx = a.x - b.x
            val dy = a.y - b.y
            return sqrt(dx * dx + dy * dy)
        }

        /** Keeps a falling point out of the rocks and the ground: on top if it came from above, else at the side. */
        private fun collide(field: Field, from: Vec, to: Vec): Vec {
            var p = to
            if (p.y < 0.0) p = Vec(p.x, 0.0)
            for (rock in field.rocks) {
                if (!rock.contains(p)) continue
                p = if (from.y >= rock.top - 0.02) {
                    Vec(p.x, rock.top)
                } else {
                    val toLeft = abs(p.x - rock.left)
                    val toRight = abs(rock.right - p.x)
                    Vec(if (toLeft < toRight) rock.left - 0.01 else rock.right + 0.01, p.y)
                }
            }
            return p
        }
    }
}
