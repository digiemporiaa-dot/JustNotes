package app.vaultchat.domain.game

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Jet Duel (Arrow Duel, D-33; owner 2026-12-05 asked for guns, flying and ground fights in the style of a jetpack
 * shooter, original art and names only). This file has the arena, the soldiers' movement and the bullets. The arena
 * is deterministic: the same seed builds the same arena on both phones.
 *
 * World units are metres; x grows to the right, y upwards; the ground's top is y = 0. The inviter starts on the left.
 */
data class Vec(val x: Double, val y: Double) {
    operator fun plus(o: Vec) = Vec(x + o.x, y + o.y)
    operator fun minus(o: Vec) = Vec(x - o.x, y - o.y)
    operator fun times(k: Double) = Vec(x * k, y * k)
    val length: Double get() = hypot(x, y)
}

enum class Side { LEFT, RIGHT;
    val other: Side get() = if (this == LEFT) RIGHT else LEFT
}

enum class HitPart(val wire: String) {
    HEAD("head"),
    BODY("body"),
    LEGS("legs");

    companion object {
        fun fromWire(wire: String?): HitPart? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * The two guns (owner 2026-12-05). The gap between shots and the damage match the server (backend/src/games/service.ts
 * WEAPONS); the magazine, the reload and the bullet's speed and spread are the app's own.
 */
enum class Weapon(
    val wire: String,
    val gapMs: Long,
    val magazine: Int,
    val reloadMs: Long,
    /** Metres per second. */
    val speed: Double,
    /** Largest random turn of a shot, in radians. */
    val spread: Double,
    val head: Int,
    val body: Int,
    val legs: Int,
) {
    /** Steady and strong: 12 rounds. */
    PISTOL("pistol", gapMs = 300, magazine = 12, reloadMs = 1_300, speed = 80.0, spread = 0.012, head = 30, body = 18, legs = 12),
    /** Fast and light: 30 rounds, a little wild. */
    RIFLE("rifle", gapMs = 110, magazine = 30, reloadMs = 2_000, speed = 100.0, spread = 0.045, head = 14, body = 9, legs = 6);

    fun damage(part: HitPart): Int = when (part) {
        HitPart.HEAD -> head
        HitPart.BODY -> body
        HitPart.LEGS -> legs
    }

    /** How far a bullet flies before it is gone. */
    val lifeS: Double get() = RANGE / speed

    companion object {
        const val RANGE = 42.0
        fun fromWire(wire: String?): Weapon = entries.firstOrNull { it.wire == wire } ?: PISTOL
    }
}

/** A solid block (ground, a ledge, a crate, a wall): nothing walks or shoots through it. */
data class Block(val left: Double, val bottom: Double, val right: Double, val top: Double, val kind: Kind = Kind.LEDGE) {
    enum class Kind { GROUND, LEDGE, CRATE, WALL }

    val width: Double get() = right - left

    fun overlaps(l: Double, b: Double, r: Double, t: Double): Boolean = l < right && r > left && b < top && t > bottom

    fun contains(p: Vec): Boolean = p.x > left && p.x < right && p.y > bottom && p.y < top
}

/** One game's arena: a big map, mirrored left to right so both sides are fair. */
class Arena(val blocks: List<Block>) {
    fun spawn(side: Side): Vec = if (side == Side.LEFT) Vec(SPAWN_X, 0.0) else Vec(WIDTH - SPAWN_X, 0.0)

    /** Is the soldier's box at feet ([x], [y]) clear of every block? */
    fun clear(x: Double, y: Double): Boolean = blocks.none { it.overlaps(x - Soldier.HALF_W, y, x + Soldier.HALF_W, y + Soldier.HEIGHT) }

    /**
     * Where the segment [from]→[to] first enters a block, as a fraction 0..1 of the way, or null if it stays clear.
     */
    fun firstBlock(from: Vec, to: Vec): Double? {
        var best: Double? = null
        for (b in blocks) {
            val t = segmentBox(from, to, b.left, b.bottom, b.right, b.top) ?: continue
            if (best == null || t < best) best = t
        }
        return best
    }

    companion object {
        const val WIDTH = 72.0
        const val HEIGHT = 32.0
        const val SPAWN_X = 3.0

        /** The arena for [seed]: the ground, ledges at several heights, crates and walls, mirrored. */
        fun fromSeed(seed: Int): Arena {
            val rnd = Rng(seed)
            val half = mutableListOf<Block>()
            fun free(b: Block, gap: Double) = half.none { it.overlaps(b.left - gap, b.bottom - gap * 1.6, b.right + gap, b.top + gap * 1.6) }
            // Ledges: five tiers, two or three on each tier in the left half.
            for (tier in 0 until 5) {
                val y = 4.2 + tier * 4.3 + rnd.next() * 1.0
                var placed = 0
                var tries = 0
                while (placed < 3 && tries < 20) {
                    tries++
                    val w = 3.5 + rnd.next() * 5.5
                    val x = 2.0 + rnd.next() * (WIDTH / 2 - 3.0 - w)
                    val b = Block(x, y, x + w, y + 0.7, Block.Kind.LEDGE)
                    if (free(b, 1.6)) {
                        half += b
                        placed++
                    }
                }
            }
            // A centre ledge across the middle (one block, not mirrored).
            val centreY = 9.0 + rnd.next() * 3.0
            // A wall and two crates on the ground, away from the spawn.
            var crates = 0
            var tries = 0
            while (crates < 3 && tries < 30) {
                tries++
                val w = 1.4 + rnd.next() * 0.8
                val h = if (crates == 0) 3.2 + rnd.next() * 1.5 else 1.3 + rnd.next() * 1.0
                val x = 8.0 + rnd.next() * (WIDTH / 2 - 11.0)
                val b = Block(x, 0.0, x + w, h, if (crates == 0) Block.Kind.WALL else Block.Kind.CRATE)
                if (free(b, 2.2)) {
                    half += b
                    crates++
                }
            }
            val all = mutableListOf(Block(-2.0, -3.0, WIDTH + 2.0, 0.0, Block.Kind.GROUND))
            all += half
            all += half.map { Block(WIDTH - it.right, it.bottom, WIDTH - it.left, it.top, it.kind) }
            val centre = Block(WIDTH / 2 - 4.0, centreY, WIDTH / 2 + 4.0, centreY + 0.7, Block.Kind.LEDGE)
            if (all.none { it.overlaps(centre.left - 1, centre.bottom - 2, centre.right + 1, centre.top + 2) }) all += centre
            return Arena(all)
        }
    }
}

/** A small, repeatable random number source (the same on every phone for the same seed). */
class Rng(seed: Int) {
    private var s = seed.toLong() and 0xFFFFFFFFL

    /** 0 (inclusive) to 1 (exclusive). */
    fun next(): Double {
        s = (s * 1_103_515_245L + 12_345L) and 0x7FFFFFFFL
        return s / 2_147_483_648.0
    }
}

/** A soldier's movement: walking on the ground and flying with the jetpack (left stick). */
data class Soldier(
    val x: Double,
    val y: Double,
    val vx: Double = 0.0,
    val vy: Double = 0.0,
    val onGround: Boolean = false,
    /** Jetpack fuel, 0..1: it burns while flying and fills up again on the ground. */
    val fuel: Double = 1.0,
    /** True while the jetpack is firing (for the flame). */
    val flying: Boolean = false,
) {
    val feet: Vec get() = Vec(x, y)

    /**
     * Moves the soldier by [dt] seconds with the stick at [moveX] (-1..1) and [fly] (the stick pushed up), against
     * the blocks of [arena].
     */
    fun step(dt: Double, moveX: Double, fly: Boolean, arena: Arena): Soldier {
        var s = this
        var left = dt.coerceAtMost(0.1)
        while (left > 1e-9) {
            val h = min(left, MAX_STEP)
            s = s.substep(h, moveX.coerceIn(-1.0, 1.0), fly, arena)
            left -= h
        }
        return s
    }

    private fun substep(dt: Double, moveX: Double, fly: Boolean, arena: Arena): Soldier {
        val target = moveX * (if (onGround) WALK else AIR_SPEED)
        val accel = if (onGround) GROUND_ACCEL else AIR_ACCEL
        val dvx = (target - vx).coerceIn(-accel * dt, accel * dt)
        var nvx = vx + dvx
        val burning = fly && fuel > 0.0
        var nvy = vy - GRAVITY * dt + (if (burning) THRUST * dt else 0.0)
        nvy = nvy.coerceIn(-MAX_FALL, MAX_RISE)
        var nfuel = when {
            burning -> fuel - dt / FUEL_S
            onGround -> fuel + dt / REFILL_S
            else -> fuel
        }.coerceIn(0.0, 1.0)

        // Across first, then up or down, each stopped by the blocks.
        var nx = (x + nvx * dt).coerceIn(Soldier.HALF_W, Arena.WIDTH - Soldier.HALF_W)
        for (b in arena.blocks) {
            if (!b.overlaps(nx - HALF_W, y, nx + HALF_W, y + HEIGHT)) continue
            // A low step (the top of a crate's edge, under 0.35 m) is climbed instead of blocking.
            if (b.top - y in 0.0..STEP_UP && arena.clear(nx, b.top)) continue
            nx = if (nvx > 0) b.left - HALF_W - 1e-6 else b.right + HALF_W + 1e-6
            nvx = 0.0
        }
        var ny = y + nvy * dt
        var grounded = false
        for (b in arena.blocks) {
            if (!b.overlaps(nx - HALF_W, ny, nx + HALF_W, ny + HEIGHT)) continue
            if (nvy <= 0 && y >= b.top - STEP_UP) {
                ny = b.top
                nvy = 0.0
                grounded = true
            } else if (nvy > 0) {
                ny = b.bottom - HEIGHT - 1e-6
                nvy = 0.0
            }
        }
        if (ny > Arena.HEIGHT) {
            ny = Arena.HEIGHT
            nvy = min(nvy, 0.0)
        }
        // Standing still on something counts as the ground (for the fuel and the walk).
        if (!grounded && nvy <= 0) grounded = arena.blocks.any { abs(ny - it.top) < 1e-3 && nx + HALF_W > it.left && nx - HALF_W < it.right }
        return Soldier(nx, ny, nvx, nvy, grounded, nfuel, burning)
    }

    companion object {
        const val HALF_W = 0.36
        const val HEIGHT = 1.8
        const val WALK = 7.0
        const val AIR_SPEED = 8.5
        const val GROUND_ACCEL = 60.0
        const val AIR_ACCEL = 22.0
        const val GRAVITY = 24.0
        const val THRUST = 44.0
        const val MAX_RISE = 9.0
        const val MAX_FALL = 24.0
        /** A full tank flies this long. */
        const val FUEL_S = 2.8
        /** An empty tank fills up on the ground in this long. */
        const val REFILL_S = 1.8
        const val STEP_UP = 0.35
        const val MAX_STEP = 1.0 / 120

        /** Where the gun fires from: the shoulder, plus the arm and gun along the aim. */
        fun muzzle(feet: Vec, aim: Double): Vec = Vec(feet.x + cos(aim) * 0.85, feet.y + 1.32 + sin(aim) * 0.85)

        /**
         * Where the segment [from]→[to] first touches a soldier standing at [feet], with the part it hits, or null.
         * Head: a circle; body and legs: boxes.
         */
        fun hitTest(feet: Vec, from: Vec, to: Vec): Pair<Double, HitPart>? {
            val parts = listOfNotNull(
                segmentCircle(from, to, Vec(feet.x, feet.y + 1.56), 0.27)?.let { it to HitPart.HEAD },
                segmentBox(from, to, feet.x - 0.32, feet.y + 0.82, feet.x + 0.32, feet.y + 1.32)?.let { it to HitPart.BODY },
                segmentBox(from, to, feet.x - 0.3, feet.y, feet.x + 0.3, feet.y + 0.82)?.let { it to HitPart.LEGS },
            )
            return parts.minByOrNull { it.first }
        }
    }
}

/** A bullet in flight: straight and fast, from [from] at [angle] radians, fired at [startMs] (this phone's clock). */
data class Bullet(val seq: Int, val mine: Boolean, val weapon: Weapon, val from: Vec, val angle: Double, val startMs: Long) {
    val direction: Vec get() = Vec(cos(angle), sin(angle))

    fun at(tS: Double): Vec = from + direction * (weapon.speed * tS.coerceAtLeast(0.0))
}

/** Where a segment first enters the box, as a fraction 0..1, or null (slab method). A start inside counts as 0. */
fun segmentBox(a: Vec, b: Vec, left: Double, bottom: Double, right: Double, top: Double): Double? {
    var t0 = 0.0
    var t1 = 1.0
    val d = b - a
    for ((p, dp, lo, hi) in listOf(Quad(a.x, d.x, left, right), Quad(a.y, d.y, bottom, top))) {
        if (abs(dp) < 1e-12) {
            if (p < lo || p > hi) return null
        } else {
            var ta = (lo - p) / dp
            var tb = (hi - p) / dp
            if (ta > tb) ta = tb.also { tb = ta }
            t0 = maxOf(t0, ta)
            t1 = min(t1, tb)
            if (t0 > t1) return null
        }
    }
    return t0
}

/** Where a segment first enters the circle, as a fraction 0..1, or null. */
fun segmentCircle(a: Vec, b: Vec, c: Vec, r: Double): Double? {
    val d = b - a
    val f = a - c
    val aa = d.x * d.x + d.y * d.y
    val bb = 2 * (f.x * d.x + f.y * d.y)
    val cc = f.x * f.x + f.y * f.y - r * r
    if (cc <= 0) return 0.0
    if (aa < 1e-12) return null
    val disc = bb * bb - 4 * aa * cc
    if (disc < 0) return null
    val t = (-bb - sqrt(disc)) / (2 * aa)
    return if (t in 0.0..1.0) t else null
}

private data class Quad(val p: Double, val dp: Double, val lo: Double, val hi: Double)
