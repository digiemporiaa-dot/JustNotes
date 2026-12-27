package app.vaultchat.domain.game.arrow

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Arrow Duel (D-33, owner 2026-12-04): an original two-player archery game. This file is the field and the arrow's
 * flight. It is deterministic: the same seed gives the same field, and the same launch velocity gives the same flight
 * on every phone (fixed time steps, plain IEEE double arithmetic, no trigonometry), so the other phone can replay a
 * shot from its two numbers alone.
 *
 * World units are metres; x grows to the right, y upwards; the ground line is y = 0. The inviter stands on the left.
 *
 * Since 2026-12-06 (owner: "jetpack and joystick … thora saa hila kr player ko arrow se bacha le") each archer can walk
 * a few metres either way from its pillar and rise on a small jetpack ([ArcherMove]). An arrow's path therefore only
 * meets the rocks and the ground ([Arrow.fly]); whether it strikes an archer is checked as it flies, against where that
 * archer is at that moment ([Arrow.strike]).
 */
data class Vec(val x: Double, val y: Double)

enum class Side { LEFT, RIGHT;
    val other: Side get() = if (this == LEFT) RIGHT else LEFT
}

enum class HitPart(val wire: String, val damage: Int) {
    HEAD("head", 34),
    BODY("body", 20),
    LEGS("legs", 12),
    /** A bomb arrow landed close by without striking: a fixed blast, whatever the arrow. */
    SPLASH("splash", 16),
    /** The arrow hit nobody; told to the server so the game can end once the last arrows have landed. */
    MISS("miss", 0),
}

/**
 * The arrows (owner 2026-12-04, after a reference picture of fire, ice, lightning, axe and bomb arrows). Damage and
 * waits match the server (backend/src/games/service.ts ARROWS); the flight changes are only here, and are the same on
 * both phones.
 */
enum class ArrowKind(
    val wire: String,
    val mult: Double,
    val cooldownMs: Long,
    val speed: Double = 1.0,
    val gravity: Double = 1.0,
    val wind: Double = 1.0,
) {
    NORMAL("normal", 1.0, 0),
    /** Burns: hits harder. */
    FIRE("fire", 1.3, 6_000),
    /** Freezes the struck archer's bow for 2 s. */
    ICE("ice", 1.0, 8_000),
    /** Fast and flat, hardly moved by the wind; a little weaker. */
    LIGHTNING("lightning", 0.9, 6_000, speed = 1.35, gravity = 0.6, wind = 0.3),
    /** A spinning axe: slow and heavy, hits hardest. */
    AXE("axe", 1.6, 9_000, speed = 0.85, gravity = 1.4),
    /** Explodes where it lands; close is enough. */
    BOMB("bomb", 1.2, 10_000, gravity = 1.1);

    /** Damage of a hit in [part] (rounded like the server's Math.round). */
    fun damage(part: HitPart): Int = when (part) {
        HitPart.SPLASH, HitPart.MISS -> part.damage
        else -> Math.round(part.damage * mult).toInt()
    }

    companion object {
        fun fromWire(wire: String?): ArrowKind = entries.firstOrNull { it.wire == wire } ?: NORMAL
        /** An ice hit freezes the bow this long (the server's GAME.freezeMs). */
        const val FREEZE_MS = 2_000L
    }
}

/** A solid block of rock (axis-aligned). */
data class Rock(val left: Double, val right: Double, val top: Double) {
    fun contains(p: Vec): Boolean = p.x in left..right && p.y <= top
}

/** The field of one game: where the two archers start (on their pillars), the rocks (those two pillars; open ground between them) and the wind. */
data class Field(val leftFeet: Vec, val rightFeet: Vec, val rocks: List<Rock>, val wind: Double) {
    /** Where the archer on [side] starts: the middle of its pillar's top. */
    fun feet(side: Side): Vec = if (side == Side.LEFT) leftFeet else rightFeet

    /** Where an arrow leaves the bow of the archer on [side] standing at [feet]: in front of its shoulder. */
    fun launchPoint(side: Side, feet: Vec = feet(side)): Vec =
        Vec(if (side == Side.LEFT) feet.x + 0.45 else feet.x - 0.45, feet.y + 1.55)

    /** Which part of an archer standing at [feet] the point [p] is in, if any. */
    fun partAt(feet: Vec, p: Vec): HitPart? {
        val f = feet
        val dx = p.x - f.x
        val dy = p.y - f.y
        val hx = dx
        val hy = dy - HEAD_Y
        return when {
            hx * hx + hy * hy <= HEAD_R * HEAD_R -> HitPart.HEAD
            abs(dx) <= BODY_HALF_W && dy > LEGS_TOP && dy <= BODY_TOP -> HitPart.BODY
            abs(dx) <= LEGS_HALF_W && dy >= 0.0 && dy <= LEGS_TOP -> HitPart.LEGS
            else -> null
        }
    }

    /** How far the archer on [side] may walk: a few metres either way from where it starts. */
    fun zone(side: Side): ClosedFloatingPointRange<Double> {
        val home = feet(side).x
        return maxOf(0.6, home - ArcherMove.ZONE_HALF)..minOf(WIDTH - 0.6, home + ArcherMove.ZONE_HALF)
    }

    /** The highest the archer on [side] may rise. */
    fun ceiling(side: Side): Double = feet(side).y + ArcherMove.RISE

    /** The top of what an archer at [x] would stand on, from rocks whose top is at most [below]; else the ground. */
    fun standOn(x: Double, below: Double): Double {
        var top = 0.0
        for (r in rocks) {
            if (x + ArcherMove.HALF_W > r.left && x - ArcherMove.HALF_W < r.right && r.top <= below + 1e-6 && r.top > top) top = r.top
        }
        return top
    }

    companion object {
        const val WIDTH = 40.0
        const val HEAD_Y = 2.05
        const val HEAD_R = 0.3
        const val BODY_TOP = 1.75
        const val BODY_HALF_W = 0.32
        const val LEGS_TOP = 0.95
        const val LEGS_HALF_W = 0.28
        const val PILLAR_HALF_W = 1.6

        /** The field for a game's seed (from the server; the same on both phones). */
        fun fromSeed(seed: Int): Field {
            val r = Rng(seed)
            val leftX = 5.0 + r.steps(6) * 0.5
            val rightX = WIDTH - 5.0 - r.steps(6) * 0.5
            val leftH = r.steps(12) * 0.5
            val rightH = r.steps(12) * 0.5
            // Until 2026-12-27 a third pillar stood in the middle (owner: "bich mein se wall hta do, open ground"). Its number is
            // still drawn, so that a seed keeps its wind on a phone that has not been updated yet.
            r.steps(10)
            // Wind from −3.5 to +3.5 m/s², in half steps; positive blows to the right.
            val wind = (r.steps(15) - 7) * 0.5
            val rocks = listOf(
                Rock(leftX - PILLAR_HALF_W, leftX + PILLAR_HALF_W, leftH),
                Rock(rightX - PILLAR_HALF_W, rightX + PILLAR_HALF_W, rightH),
            )
            return Field(Vec(leftX, leftH), Vec(rightX, rightH), rocks, wind)
        }
    }
}

/** A tiny deterministic random sequence (xorshift32), so both phones build the same field from the seed. */
class Rng(seed: Int) {
    private var s = if (seed == 0) 0x2545F491 else seed

    fun next(): Int {
        var x = s
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        s = x
        return x
    }

    /** 0 until [n]. */
    fun steps(n: Int): Int = ((next().toLong() and 0xFFFFFFFFL) % n).toInt()
}

/** How a flight ended. */
sealed interface FlightEnd {
    /** The arrow struck the archer on [side] in [part]. */
    data class Hit(val side: Side, val part: HitPart, val at: Vec) : FlightEnd
    /** A bomb arrow burst close to the archer on [side]. */
    data class Blast(val side: Side, val at: Vec) : FlightEnd
    /** The arrow stuck in rock or the ground. */
    data class Stuck(val at: Vec) : FlightEnd
    /** The arrow left the field. */
    data object Gone : FlightEnd
}

/** One arrow's whole flight: positions every [Arrow.DT] seconds and how it ended. */
class Flight(val points: List<Vec>, val end: FlightEnd) {
    /** The same flight ended early at point [index] (it struck an archer there). */
    fun cut(index: Int, end: FlightEnd): Flight = Flight(points.subList(0, index.coerceIn(0, points.size - 1) + 1).toList(), end)

    /** Seconds from release to the end. */
    val duration: Double get() = (points.size - 1) * Arrow.DT

    /** Where the arrow is [t] seconds after release (the last point once it has landed). */
    fun at(t: Double): Vec = points[(t / Arrow.DT).toInt().coerceIn(0, points.size - 1)]

    /** The direction it flies at [t] (for drawing), as a unit-free vector. */
    fun headingAt(t: Double): Vec {
        val i = (t / Arrow.DT).toInt().coerceIn(1, points.size - 1)
        val a = points[i - 1]
        val b = points[i]
        return Vec(b.x - a.x, b.y - a.y)
    }
}

object Arrow {
    /** Simulation step: 1/120 s. */
    const val DT = 1.0 / 120
    const val GRAVITY = 14.0

    /** The fastest launch (a full draw), m/s. The server allows up to 60. */
    const val MAX_SPEED = 30.0

    /** Longest flight simulated, seconds. */
    const val MAX_TIME = 8.0

    /**
     * Launch velocity from the pull of the bow string: [pullX], [pullY] point from the release point back to where
     * the finger is (world directions), with length 0..1 for no draw to a full draw. The arrow flies the opposite way.
     */
    fun launch(pullX: Double, pullY: Double, kind: ArrowKind = ArrowKind.NORMAL): Vec {
        val len = sqrt(pullX * pullX + pullY * pullY)
        val scale = if (len > 1.0) 1.0 / len else 1.0
        val top = MAX_SPEED * kind.speed
        return Vec(-pullX * scale * top, -pullY * scale * top)
    }

    /** How close to the archer's middle a bomb must land to hurt. */
    const val BLAST_RADIUS = 1.8

    /**
     * Flies an arrow with launch velocity [v] from [from] across [field] for at most [maxTime] seconds, until it sticks in
     * rock or the ground or leaves the field. Archers are not in it: they move, so [strike] checks them as it flies.
     */
    fun fly(field: Field, from: Vec, v: Vec, maxTime: Double = MAX_TIME, kind: ArrowKind = ArrowKind.NORMAL): Flight {
        var p = from
        var vx = v.x
        var vy = v.y
        val points = ArrayList<Vec>((maxTime / DT).toInt() + 2)
        points += p
        val steps = (maxTime / DT).toInt()
        val ax = field.wind * kind.wind
        val ay = GRAVITY * kind.gravity
        for (i in 0 until steps) {
            vx += ax * DT
            vy -= ay * DT
            p = Vec(p.x + vx * DT, p.y + vy * DT)
            points += p
            if (p.y <= -1.0 || field.rocks.any { it.contains(p) }) return Flight(points, FlightEnd.Stuck(p))
            if (p.x < -6.0 || p.x > Field.WIDTH + 6.0) return Flight(points, FlightEnd.Gone)
        }
        return Flight(points, FlightEnd.Gone)
    }

    /** The flight of a shot by the archer on [shooter] standing at its start (an older phone's shot, and tests). */
    fun fly(field: Field, shooter: Side, v: Vec, maxTime: Double = MAX_TIME, kind: ArrowKind = ArrowKind.NORMAL): Flight =
        fly(field, field.launchPoint(shooter), v, maxTime, kind)

    /**
     * The first point of [flight] after [after] up to [upTo] (indices) that is in an archer standing at [feet]: its index
     * and the part struck; null when none is.
     */
    fun strike(field: Field, flight: Flight, after: Int, upTo: Int, feet: Vec): Pair<Int, HitPart>? {
        val last = upTo.coerceAtMost(flight.points.size - 1)
        for (i in (after + 1).coerceAtLeast(1)..last) {
            field.partAt(feet, flight.points[i])?.let { return i to it }
        }
        return null
    }

    /** A bomb that landed at [at] is close enough to hurt an archer standing at [feet]. */
    fun blasts(at: Vec, feet: Vec): Boolean {
        val dx = at.x - feet.x
        val dy = at.y - (feet.y + 1.0)
        return dx * dx + dy * dy <= BLAST_RADIUS * BLAST_RADIUS
    }
}

/**
 * Where an archer is and how it moves (owner 2026-12-06): walking with the stick, rising while the stick is pushed up
 * and the jetpack has fuel, falling otherwise; it stands on its pillar or the ground and cannot walk through rock.
 * Fixed steps, so every phone moves its own archer the same way at any frame rate.
 */
data class Mover(
    /** Where its feet are. */
    val feet: Vec,
    val vx: Double = 0.0,
    val vy: Double = 0.0,
    val onGround: Boolean = true,
    /** The jetpack is firing. */
    val flying: Boolean = false,
    /** Jetpack fuel, 0..1. */
    val fuel: Double = 1.0,
)

object ArcherMove {
    /** Metres either way from the start an archer may walk. */
    const val ZONE_HALF = 3.0
    /** Metres above the start an archer may rise. */
    const val RISE = 4.5
    /** Half the archer's width, for walls and standing. */
    const val HALF_W = 0.3
    const val WALK_SPEED = 3.2
    const val GRAVITY = 18.0
    /** Upward push of the jetpack (more than [GRAVITY]). */
    const val THRUST = 32.0
    const val MAX_UP = 5.0
    const val MAX_FALL = 14.0
    /** Seconds of jetpack from full. */
    const val FUEL_S = 1.6
    /** Seconds to refill an empty jetpack while standing. */
    const val REFUEL_S = 1.4
    const val STEP = 1.0 / 120
    /** Fuel needed to light an idle jetpack. */
    const val MIN_START = 0.15

    /**
     * Moves [m] of the archer on [side] on by [dt] seconds: [walk] -1..1 along the world's x, [up] fires the jetpack.
     */
    fun step(field: Field, side: Side, m: Mover, walk: Double, up: Boolean, dt: Double): Mover {
        var s = m
        var left = dt
        while (left > 1e-9) {
            val h = minOf(STEP, left)
            left -= h
            s = stepOnce(field, side, s, walk.coerceIn(-1.0, 1.0), up, h)
        }
        return s
    }

    private fun stepOnce(field: Field, side: Side, m: Mover, walk: Double, up: Boolean, h: Double): Mover {
        // An empty jetpack needs a little fuel back before it lifts again (no flicker while the stick is held up).
        val flying = up && m.fuel > 0.0 && (m.flying || m.fuel >= MIN_START)
        var fuel = if (flying) m.fuel - h / FUEL_S else if (m.onGround) m.fuel + h / REFUEL_S else m.fuel
        fuel = fuel.coerceIn(0.0, 1.0)
        val vx = walk * WALK_SPEED
        var vy = m.vy + (if (flying) THRUST - GRAVITY else -GRAVITY) * h
        vy = vy.coerceIn(-MAX_FALL, MAX_UP)
        val y0 = m.feet.y
        // Across first: rock higher than the feet is a wall.
        val zone = field.zone(side)
        var x = (m.feet.x + vx * h).coerceIn(zone.start, zone.endInclusive)
        for (r in field.rocks) {
            if (r.top <= y0 + 1e-6) continue
            if (x + HALF_W > r.left && x - HALF_W < r.right) {
                x = if (m.feet.x <= (r.left + r.right) / 2) r.left - HALF_W else r.right + HALF_W
            }
        }
        // Then up or down: land on whatever is under the feet.
        var y = y0 + vy * h
        var onGround = false
        val floor = field.standOn(x, y0)
        if (y <= floor) {
            y = floor
            if (vy < 0) vy = 0.0
            onGround = true
        }
        val ceiling = field.ceiling(side)
        if (y >= ceiling) {
            y = ceiling
            if (vy > 0) vy = 0.0
        }
        return Mover(Vec(x, y), vx, vy, onGround, flying, fuel)
    }
}
