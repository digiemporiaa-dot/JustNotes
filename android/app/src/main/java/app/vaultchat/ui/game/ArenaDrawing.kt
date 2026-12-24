package app.vaultchat.ui.game

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.vaultchat.domain.game.Arena
import app.vaultchat.domain.game.Block
import app.vaultchat.domain.game.Bullet
import app.vaultchat.domain.game.HitPart
import app.vaultchat.domain.game.Impact
import app.vaultchat.domain.game.Soldier
import app.vaultchat.domain.game.Vec
import app.vaultchat.domain.game.Weapon
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Jet Duel's own palette and art (D-33): a dusk valley with stone ledges, and two round little jetpack troopers in the
 * players' colours. Original art, drawn in code; no characters, maps or logos from any game.
 */
object DuelColors {
    val SkyTop = Color(0xFF130E3A)
    val Sun = Color(0xFFFFE08A)
    val Gold = Color(0xFFFFD25E)
    val Outline = Color(0xFF231629)
    val Me = Color(0xFF35C6BE)
    val Peer = Color(0xFFF2589A)
    val Skin = Color(0xFFFFD4B0)
    val Pants = Color(0xFF3A3352)
    val Boot = Color(0xFF5B3820)
    val Metal = Color(0xFF9AA3B5)
    val Gun = Color(0xFF2E3138)
    val Visor = Color(0xFF1B2440)
    val Tracer = Color(0xFFFFF0A0)
    val Flame = Color(0xFFFF9A3C)
}

/** [this] colour made darker (below 1) or lighter (above 1). */
internal fun Color.shade(f: Float): Color =
    if (f <= 1f) Color(red * f, green * f, blue * f, alpha)
    else Color(red + (1 - red) * (f - 1), green + (1 - green) * (f - 1), blue + (1 - blue) * (f - 1), alpha)

private fun frac(x: Double): Double = x - floor(x)

/** A repeatable pseudo-random number 0..1 for item [i] of set [s] (scenery only, the same every frame). */
private fun hash(i: Int, s: Int): Double = frac(sin(i * 12.9898 + s * 78.233) * 43758.5453)

/** The camera: world metres to screen pixels, centred on ([camX], [camY]). */
class ArenaView(val width: Float, val height: Float, val camX: Double, val camY: Double, val scale: Float) {
    fun x(wx: Double): Float = width / 2f + ((wx - camX) * scale).toFloat()
    fun y(wy: Double): Float = height / 2f - ((wy - camY) * scale).toFloat()
    fun at(v: Vec) = Offset(x(v.x), y(v.y))
    fun m(metres: Double): Float = (metres * scale).toFloat()

    val left: Double get() = camX - width / 2.0 / scale
    val right: Double get() = camX + width / 2.0 / scale
    val bottom: Double get() = camY - height / 2.0 / scale
    val top: Double get() = camY + height / 2.0 / scale

    companion object {
        /** Metres of the world shown from the top of the screen to the bottom. */
        const val VISIBLE_H = 12.5

        /** A view centred near [target], kept inside the map (with a strip of ground at the bottom). */
        fun of(width: Float, height: Float, target: Vec): ArenaView {
            val scale = height / VISIBLE_H.toFloat()
            val halfW = width / 2.0 / scale
            val halfH = height / 2.0 / scale
            val cx = if (halfW * 2 >= Arena.WIDTH + 2) Arena.WIDTH / 2 else target.x.coerceIn(halfW - 1.0, Arena.WIDTH + 1.0 - halfW)
            val cy = target.y.coerceIn(halfH - 2.2, max(halfH - 2.2, Arena.HEIGHT + 2.0 - halfH))
            return ArenaView(width, height, cx, cy, scale)
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------
// The backdrop: a dusk sky with stars, a big low sun and three lines of hills that move slower than the arena
// ---------------------------------------------------------------------------------------------------------------

fun DrawScope.drawBackdrop(view: ArenaView, timeS: Double) {
    val w = size.width
    val h = size.height
    drawRect(
        Brush.verticalGradient(
            0f to DuelColors.SkyTop, 0.35f to Color(0xFF2A1F5E), 0.6f to Color(0xFF5A2F6E), 0.78f to Color(0xFFB04F6F),
            0.92f to Color(0xFFF08A4E), 1f to Color(0xFFFFB35C),
        ),
    )
    // Stars, drifting a very little with the camera.
    val drift = (view.camX * view.scale * 0.04).toFloat()
    for (i in 0 until 70) {
        val sx = frac(hash(i, 1) - drift / (w * 1.0)).toFloat() * w
        val fy = hash(i, 2)
        val sy = (fy * fy * h * 0.6).toFloat()
        val tw = (0.45 + 0.4 * sin(timeS * (1.5 + (i % 5) * 0.4) + i * 1.7)).toFloat() * (1f - sy / (h * 0.65f)).coerceIn(0f, 1f)
        val r = h * (0.0018f + 0.0026f * hash(i, 3).toFloat())
        drawCircle(Color.White.copy(alpha = tw), r, Offset(sx, sy))
        if (i % 9 == 0) sparkle(Offset(sx, sy), r * 4f, Color.White.copy(alpha = tw * 0.7f))
    }
    // The low sun.
    val sun = Offset(w * 0.6f - (view.camX * view.scale * 0.06).toFloat() % w, h * 0.66f + (view.camY * view.scale * 0.08).toFloat())
    val sunR = h * 0.17f
    drawCircle(Brush.radialGradient(listOf(Color(0xFFFF9F45).copy(alpha = 0.5f), Color(0xFFFF6F5E).copy(alpha = 0.16f), Color.Transparent), center = sun, radius = sunR * 4f), sunR * 4f, sun)
    drawCircle(Brush.radialGradient(listOf(Color(0xFFFFF7CF), Color(0xFFFFE07A), Color(0xFFFFB238)), center = Offset(sun.x - sunR * 0.15f, sun.y - sunR * 0.25f), radius = sunR * 1.1f), sunR, sun)

    val rim = Brush.radialGradient(listOf(Color(0xFFFFB46A), Color(0xFFFF8A5A).copy(alpha = 0.3f), Color.Transparent), center = sun, radius = w * 0.5f)
    hillLayer(view, 0.2, 1.2, { u -> 3.6 + 1.6 * sin(u * 0.11 + 1.0) + 0.7 * sin(u * 0.31 + 0.4) }, Color(0xFF3A2350), Color(0xFF26173A), rim)
    hillLayer(view, 0.4, 0.5, { u -> 2.2 + 1.0 * sin(u * 0.17 + 2.4) + 0.4 * sin(u * 0.47) }, Color(0xFF241536), Color(0xFF170D24), rim)
    treeLine(view, 0.62, 0.0)
    // Evening haze low down.
    drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color(0x557A4A7A)), startY = view.y(4.0), endY = view.y(0.0)))
}

/** One line of hills moving at [p] of the camera's speed, its base [lift] metres over the ground's horizon. */
private fun DrawScope.hillLayer(view: ArenaView, p: Double, lift: Double, height: (Double) -> Double, top: Color, bottom: Color, rim: Brush) {
    val baseY = size.height * 0.74f + (view.y(0.0) - size.height * 0.74f) * p.toFloat() - view.m(lift * (1 - p))
    val fill = Path()
    val ridge = Path()
    val steps = 64
    fill.moveTo(0f, size.height)
    for (i in 0..steps) {
        val px = size.width * i / steps
        val u = (px - size.width / 2f) / view.scale + view.camX * p
        val py = baseY - view.m(height(u) * (0.6 + 0.4 * p))
        fill.lineTo(px, py)
        if (i == 0) ridge.moveTo(px, py) else ridge.lineTo(px, py)
    }
    fill.lineTo(size.width, size.height)
    fill.close()
    drawPath(fill, Brush.verticalGradient(listOf(top, bottom), startY = baseY - view.m(6.0), endY = size.height))
    drawPath(ridge, rim, style = Stroke(view.m(0.05), cap = StrokeCap.Round, join = StrokeJoin.Round))
}

/** Round dark treetops in front of the hills. */
private fun DrawScope.treeLine(view: ArenaView, p: Double, lift: Double) {
    val baseY = size.height * 0.74f + (view.y(0.0) - size.height * 0.74f) * p.toFloat() - view.m(lift * (1 - p))
    val spacing = 2.3
    val first = floor(((0 - size.width / 2f) / view.scale + view.camX * p) / spacing).toInt() - 1
    val last = first + (size.width / view.scale / spacing).toInt() + 3
    drawRect(Color(0xFF150D20), topLeft = Offset(0f, baseY), size = Size(size.width, size.height - baseY))
    for (k in first..last) {
        val u = k * spacing + spacing * hash(k, 21)
        val px = size.width / 2f + ((u - view.camX * p) * view.scale).toFloat()
        val r = view.m(0.9 + 0.8 * hash(k, 22))
        val trunkH = view.m(0.6 + 1.2 * hash(k, 23))
        drawCircle(Color(0xFF150D20), r, Offset(px, baseY - trunkH))
        drawCircle(Color(0xFF150D20), r * 0.75f, Offset(px - r * 0.6f, baseY - trunkH + r * 0.3f))
        drawCircle(Color(0xFF150D20), r * 0.7f, Offset(px + r * 0.6f, baseY - trunkH + r * 0.35f))
        drawRect(Color(0xFF150D20), topLeft = Offset(px - r * 0.12f, baseY - trunkH), size = Size(r * 0.24f, trunkH))
    }
}

/** A four-pointed twinkle. */
private fun DrawScope.sparkle(c: Offset, r: Float, color: Color) {
    val p = Path().apply {
        moveTo(c.x, c.y - r)
        quadraticTo(c.x, c.y, c.x + r, c.y)
        quadraticTo(c.x, c.y, c.x, c.y + r)
        quadraticTo(c.x, c.y, c.x - r, c.y)
        quadraticTo(c.x, c.y, c.x, c.y - r)
        close()
    }
    drawCircle(color.copy(alpha = color.alpha * 0.35f), r * 0.6f, c)
    drawPath(p, color)
}

/** A five-pointed star (muzzle flashes, hits). */
private fun DrawScope.star(c: Offset, r: Float, turn: Float, color: Color, inner: Float = 0.45f) {
    val p = Path()
    for (k in 0 until 10) {
        val a = turn + k * PI.toFloat() / 5f - PI.toFloat() / 2f
        val rr = if (k % 2 == 0) r else r * inner
        val x = c.x + rr * cos(a)
        val y = c.y + rr * sin(a)
        if (k == 0) p.moveTo(x, y) else p.lineTo(x, y)
    }
    p.close()
    drawPath(p, color)
}

// ---------------------------------------------------------------------------------------------------------------
// The arena's blocks: grassy ground, stone ledges with moss, wooden crates and brick walls
// ---------------------------------------------------------------------------------------------------------------

fun DrawScope.drawBlocks(view: ArenaView, arena: Arena, timeS: Double) {
    for ((index, b) in arena.blocks.withIndex()) {
        if (b.right < view.left - 1 || b.left > view.right + 1 || b.top < view.bottom - 1 || b.bottom > view.top + 1) continue
        when (b.kind) {
            Block.Kind.GROUND -> ground(view, b, timeS)
            Block.Kind.LEDGE -> ledge(view, b, index, timeS)
            Block.Kind.CRATE -> crate(view, b, index)
            Block.Kind.WALL -> wall(view, b, index)
        }
    }
}

private fun DrawScope.ground(view: ArenaView, b: Block, timeS: Double) {
    val top = view.y(b.top)
    drawRect(
        Brush.verticalGradient(listOf(Color(0xFF4A2F22), Color(0xFF24160F)), startY = top, endY = size.height),
        topLeft = Offset(0f, top), size = Size(size.width, size.height - top),
    )
    // Pebbles in the earth.
    val first = floor(view.left).toInt() - 1
    for (k in first..(view.right.toInt() + 1)) {
        for (j in 0 until 2) {
            val px = view.x(k + hash(k * 3 + j, 31))
            val py = top + view.m(0.5 + 1.6 * hash(k * 3 + j, 32))
            val r = view.m(0.06 + 0.1 * hash(k * 3 + j, 33))
            drawOval(Color(0xFF6E4A35), topLeft = Offset(px - r, py - r * 0.6f), size = Size(r * 2, r * 1.2f))
        }
    }
    grassTop(view, view.left - 1, view.right + 1, b.top, 1, timeS)
}

/** A strip of grass on top of something, with blades swaying a little. */
private fun DrawScope.grassTop(view: ArenaView, from: Double, to: Double, topM: Double, seed: Int, timeS: Double) {
    val top = view.y(topM)
    val l = view.x(from)
    val r = view.x(to)
    drawRoundRect(Color(0xFF2F5A22), topLeft = Offset(l, top - view.m(0.08)), size = Size(r - l, view.m(0.3)), cornerRadius = CornerRadius(view.m(0.12)))
    drawRoundRect(Color(0xFF5E9A3A), topLeft = Offset(l, top - view.m(0.1)), size = Size(r - l, view.m(0.14)), cornerRadius = CornerRadius(view.m(0.07)))
    val blades = Path()
    val step = 0.16
    var u = floor(from / step) * step
    var i = (u / step).toInt()
    while (u < to) {
        val hgt = view.m(0.18 + 0.22 * hash(i, seed + 40))
        val bx = view.x(u + step * hash(i, seed + 41))
        val lean = (hash(i, seed + 42).toFloat() - 0.5f) * 0.8f + 0.12f * sin((timeS * 1.6 + i * 0.37).toFloat())
        val half = view.m(0.035)
        blades.moveTo(bx - half, top)
        blades.quadraticTo(bx + lean * hgt * 0.4f, top - hgt * 0.6f, bx + lean * hgt, top - hgt)
        blades.quadraticTo(bx + lean * hgt * 0.4f + half, top - hgt * 0.5f, bx + half, top)
        blades.close()
        u += step
        i++
    }
    drawPath(blades, Brush.verticalGradient(listOf(Color(0xFF9ACB4F), Color(0xFF3E6A2A)), startY = top - view.m(0.4), endY = top))
}

private fun DrawScope.ledge(view: ArenaView, b: Block, index: Int, timeS: Double) {
    val l = view.x(b.left)
    val r = view.x(b.right)
    val t = view.y(b.top)
    val bot = view.y(b.bottom)
    val corner = CornerRadius(view.m(0.22))
    // A soft shadow under the slab.
    drawRoundRect(Color(0x33000000), topLeft = Offset(l + view.m(0.15), bot), size = Size(r - l - view.m(0.3), view.m(0.18)), cornerRadius = corner)
    drawRoundRect(DuelColors.Outline, topLeft = Offset(l - view.m(0.05), t - view.m(0.05)), size = Size(r - l + view.m(0.1), bot - t + view.m(0.1)), cornerRadius = corner)
    drawRoundRect(
        Brush.verticalGradient(listOf(Color(0xFFB4A6C2), Color(0xFF7A6B8C), Color(0xFF4E4262)), startY = t, endY = bot),
        topLeft = Offset(l, t), size = Size(r - l, bot - t), cornerRadius = corner,
    )
    // Cracks and lighter flecks.
    val n = max(2, (b.width / 1.2).toInt())
    for (k in 0 until n) {
        val cx = l + (r - l) * ((k + 0.5f) / n + (hash(index * 11 + k, 50).toFloat() - 0.5f) * 0.2f)
        drawLine(Color(0x88302640), Offset(cx, t + (bot - t) * 0.25f), Offset(cx + view.m(0.12), bot - (bot - t) * 0.2f), strokeWidth = view.m(0.035), cap = StrokeCap.Round)
        drawOval(Color(0x33FFFFFF), topLeft = Offset(cx - view.m(0.35), t + (bot - t) * 0.4f), size = Size(view.m(0.22), view.m(0.08)))
    }
    // Vines hanging from the edges.
    for (k in 0 until 3) {
        if (hash(index * 5 + k, 51) < 0.4) continue
        val vx = l + (r - l) * hash(index * 5 + k, 52).toFloat()
        val len = view.m(0.4 + 0.8 * hash(index * 5 + k, 53))
        val sway = view.m(0.05) * sin((timeS * 1.2 + k + index).toFloat())
        drawLine(Color(0xFF3F7A2E), Offset(vx, bot - view.m(0.05)), Offset(vx + sway, bot + len), strokeWidth = view.m(0.05), cap = StrokeCap.Round)
        drawCircle(Color(0xFF5E9A3A), view.m(0.08), Offset(vx + sway, bot + len))
    }
    grassTop(view, b.left + 0.05, b.right - 0.05, b.top, index * 7 + 3, timeS)
}

private fun DrawScope.crate(view: ArenaView, b: Block, index: Int) {
    val l = view.x(b.left)
    val r = view.x(b.right)
    val t = view.y(b.top)
    val bot = view.y(b.bottom)
    val o = view.m(0.06)
    drawRoundRect(DuelColors.Outline, topLeft = Offset(l - o, t - o), size = Size(r - l + 2 * o, bot - t + 2 * o), cornerRadius = CornerRadius(view.m(0.1)))
    drawRect(Brush.verticalGradient(listOf(Color(0xFFC98A4B), Color(0xFF8E5A2C)), startY = t, endY = bot), topLeft = Offset(l, t), size = Size(r - l, bot - t))
    // Planks, a frame and a cross brace.
    val plank = view.m(0.33)
    var y = t + plank
    while (y < bot - view.m(0.1)) {
        drawLine(Color(0x664A2A12), Offset(l, y), Offset(r, y), strokeWidth = view.m(0.03))
        y += plank
    }
    val fw = view.m(0.14)
    drawRect(Color(0xFF6E431F), topLeft = Offset(l, t), size = Size(r - l, fw))
    drawRect(Color(0xFF6E431F), topLeft = Offset(l, bot - fw), size = Size(r - l, fw))
    drawRect(Color(0xFF6E431F), topLeft = Offset(l, t), size = Size(fw, bot - t))
    drawRect(Color(0xFF6E431F), topLeft = Offset(r - fw, t), size = Size(fw, bot - t))
    drawLine(Color(0xFF7A4B24), Offset(l + fw, bot - fw), Offset(r - fw, t + fw), strokeWidth = fw * 0.9f, cap = StrokeCap.Round)
    for ((nx, ny) in listOf(l to t, r to t, l to bot, r to bot)) drawCircle(Color(0xFFD8C9A8), view.m(0.03), Offset(nx + (if (nx == l) fw / 2 else -fw / 2), ny + (if (ny == t) fw / 2 else -fw / 2)))
    // The sun's warm light on the top.
    drawRect(Color(0x33FFD9A0), topLeft = Offset(l, t), size = Size(r - l, view.m(0.06)))
    if (hash(index, 60) > 0.5) drawRoundRect(Color(0xFF5E9A3A), topLeft = Offset(l + view.m(0.1), t - view.m(0.06)), size = Size((r - l) * 0.4f, view.m(0.1)), cornerRadius = CornerRadius(view.m(0.05)))
}

private fun DrawScope.wall(view: ArenaView, b: Block, index: Int) {
    val l = view.x(b.left)
    val r = view.x(b.right)
    val t = view.y(b.top)
    val bot = view.y(b.bottom)
    val o = view.m(0.06)
    drawRoundRect(DuelColors.Outline, topLeft = Offset(l - o, t - o), size = Size(r - l + 2 * o, bot - t + 2 * o), cornerRadius = CornerRadius(view.m(0.12)))
    val row = view.m(0.45)
    var y = t
    var k = 0
    while (y < bot - 1f) {
        val rh = min(row, bot - y)
        val shift = if (k % 2 == 0) 0f else (r - l) * 0.5f
        var x = l - shift
        var j = 0
        while (x < r) {
            val bw = (r - l) * 0.5f
            val x0 = max(x, l)
            val x1 = min(x + bw, r)
            if (x1 > x0 + 1f) {
                val tone = 0.85f + 0.25f * hash(index * 37 + k * 5 + j, 61).toFloat()
                drawRoundRect(
                    Brush.verticalGradient(listOf(Color(0xFF9C8FB0).shade(tone), Color(0xFF6A5C80).shade(tone)), startY = y, endY = y + rh),
                    topLeft = Offset(x0 + view.m(0.03), y + view.m(0.03)), size = Size(x1 - x0 - view.m(0.06), rh - view.m(0.06)), cornerRadius = CornerRadius(view.m(0.07)),
                )
            }
            x += bw
            j++
        }
        y += row
        k++
    }
    drawRoundRect(Color(0xFF5E9A3A), topLeft = Offset(l, t - view.m(0.08)), size = Size(r - l, view.m(0.14)), cornerRadius = CornerRadius(view.m(0.07)))
}

// ---------------------------------------------------------------------------------------------------------------
// The troopers: a round helmet with a visor, a puffy suit in the player's colour, a twin-tank jetpack and a gun
// ---------------------------------------------------------------------------------------------------------------

/** Draws through a small transform: metres from the feet, x forward (the way the trooper faces), y up, tilted. */
private class Rig(val view: ArenaView, val feet: Vec, val facing: Float, val tilt: Double) {
    private val c = cos(tilt)
    private val s = sin(tilt)

    fun p(lx: Double, ly: Double): Offset {
        val x = lx * facing
        return view.at(Vec(feet.x + x * c - ly * s, feet.y + x * s + ly * c))
    }

    fun m(metres: Double) = view.m(metres)
}

private fun DrawScope.limb(points: List<Offset>, width: Float, color: Color) {
    for (k in 0 until points.size - 1) drawLine(DuelColors.Outline, points[k], points[k + 1], strokeWidth = width * 1.35f, cap = StrokeCap.Round)
    for (k in 0 until points.size - 1) drawLine(color, points[k], points[k + 1], strokeWidth = width, cap = StrokeCap.Round)
    for (k in 0 until points.size - 1) {
        val a = points[k] + Offset(-width * 0.12f, -width * 0.15f)
        val b = points[k + 1] + Offset(-width * 0.12f, -width * 0.15f)
        drawLine(color.shade(1.3f).copy(alpha = 0.6f), a, b, strokeWidth = width * 0.35f, cap = StrokeCap.Round)
    }
}

private fun DrawScope.blob(c: Offset, r: Float, color: Color) {
    drawCircle(DuelColors.Outline, r * 1.14f, c)
    drawCircle(
        Brush.radialGradient(0f to color.shade(1.35f), 0.5f to color, 1f to color.shade(0.6f), center = Offset(c.x - r * 0.35f, c.y - r * 0.4f), radius = r * 1.5f),
        r, c,
    )
}

/** A quad along [dir] from [base]: [a0]..[a1] metres along, [w0]..[w1] across (positive is "up" for the gun). */
private fun quad(view: ArenaView, base: Vec, dir: Vec, a0: Double, a1: Double, w0: Double, w1: Double): Path {
    val n = Vec(-dir.y, dir.x)
    fun pt(a: Double, w: Double) = view.at(base + dir * a + n * w)
    return Path().apply {
        val p0 = pt(a0, w0)
        moveTo(p0.x, p0.y)
        pt(a1, w0).let { lineTo(it.x, it.y) }
        pt(a1, w1).let { lineTo(it.x, it.y) }
        pt(a0, w1).let { lineTo(it.x, it.y) }
        close()
    }
}

/**
 * One trooper at [soldier]'s place, aiming at [aim] radians, in the player's [color]. [down]: lying after losing a
 * life; [flashAgeMs]: time since its last shot (the muzzle flash); [walk]: the walk cycle in radians.
 */
fun DrawScope.drawSoldier(
    view: ArenaView,
    soldier: Soldier,
    aim: Double,
    color: Color,
    weapon: Weapon,
    down: Boolean,
    timeS: Double,
    walk: Double,
    flashAgeMs: Long,
) {
    val facing = if (cos(aim) >= 0) 1f else -1f
    val rig = Rig(view, soldier.feet, facing, if (down) PI / 2 * -facing else 0.0)
    val body = if (down) color.shade(0.75f) else color
    val moving = soldier.onGround && abs(soldier.vx) > 0.4 && !down
    val swing = if (moving) sin(walk) * 0.55 else if (!soldier.onGround && !down) 0.25 + 0.08 * sin(timeS * 6) else 0.0

    // The jetpack on the back, with its flames while flying.
    val tank1 = rig.p(-0.36, 1.18)
    val tank2 = rig.p(-0.24, 1.2)
    if (soldier.flying && !down) {
        for ((k, nozzle) in listOf(rig.p(-0.36, 0.78), rig.p(-0.24, 0.8)).withIndex()) {
            val flick = (0.75 + 0.25 * sin(timeS * 40 + k * 2.1)).toFloat()
            val len = rig.m(0.75) * flick
            val half = rig.m(0.11)
            val flame = Path().apply {
                moveTo(nozzle.x - half, nozzle.y)
                quadraticTo(nozzle.x - half * 0.6f, nozzle.y + len * 0.6f, nozzle.x, nozzle.y + len)
                quadraticTo(nozzle.x + half * 0.6f, nozzle.y + len * 0.6f, nozzle.x + half, nozzle.y)
                close()
            }
            drawCircle(Brush.radialGradient(listOf(Color(0x99FF9A3C), Color.Transparent), center = Offset(nozzle.x, nozzle.y + len * 0.4f), radius = len), len, Offset(nozzle.x, nozzle.y + len * 0.4f))
            drawPath(flame, Brush.verticalGradient(listOf(Color(0xFFFFF4C2), DuelColors.Flame, Color(0x00FF4A1A)), startY = nozzle.y, endY = nozzle.y + len))
        }
    }
    for (t in listOf(tank1, tank2)) {
        val top = Offset(t.x, t.y - rig.m(0.28))
        val bot = Offset(t.x, t.y + rig.m(0.34))
        limb(listOf(top, bot), rig.m(0.2), DuelColors.Metal)
    }
    drawLine(body.shade(0.8f), rig.p(-0.42, 1.12), rig.p(-0.18, 1.12), strokeWidth = rig.m(0.07), cap = StrokeCap.Round)

    // Legs, then the suit, the head and the gun.
    val hip = rig.p(0.0, 0.86)
    val backFoot = rig.p(-0.18 - swing * 0.45, 0.08 + (if (moving) max(0.0, -sin(walk)) * 0.15 else 0.0))
    val frontFoot = rig.p(0.18 + swing * 0.45, 0.08 + (if (moving) max(0.0, sin(walk)) * 0.15 else 0.0))
    val knee = { f: Offset -> Offset((hip.x + f.x) / 2f + rig.m(0.08) * facing, (hip.y + f.y) / 2f) }
    limb(listOf(hip, knee(backFoot), backFoot), rig.m(0.2), DuelColors.Pants.shade(0.8f))
    blob(Offset(backFoot.x + rig.m(0.06) * facing, backFoot.y), rig.m(0.12), DuelColors.Boot.shade(0.8f))

    val dir = Vec(cos(aim), sin(aim))
    val shoulder = soldier.feet + Vec(0.05 * facing, 1.3)
    if (!down) {
        // The far arm reaches the gun's front grip.
        val grip = shoulder + dir * (if (weapon == Weapon.RIFLE) 0.78 else 0.55)
        limb(listOf(view.at(shoulder + Vec(-0.1 * facing, 0.02)), view.at(grip)), rig.m(0.15), body.shade(0.75f))
    }

    limb(listOf(hip, knee(frontFoot), frontFoot), rig.m(0.21), DuelColors.Pants)
    blob(Offset(frontFoot.x + rig.m(0.06) * facing, frontFoot.y), rig.m(0.13), DuelColors.Boot)

    // A puffy suit: three overlapping round shapes, a belt and a strap.
    blob(rig.p(0.0, 0.98), rig.m(0.33), body)
    blob(rig.p(0.0, 1.22), rig.m(0.31), body)
    drawLine(DuelColors.Outline, rig.p(-0.3, 0.86), rig.p(0.3, 0.86), strokeWidth = rig.m(0.09), cap = StrokeCap.Round)
    drawLine(Color(0xFF6B4A2A), rig.p(-0.29, 0.86), rig.p(0.29, 0.86), strokeWidth = rig.m(0.06), cap = StrokeCap.Round)
    drawCircle(DuelColors.Gold, rig.m(0.05), rig.p(0.05, 0.86))
    drawLine(body.shade(0.7f), rig.p(-0.22, 1.42), rig.p(0.18, 0.95), strokeWidth = rig.m(0.07), cap = StrokeCap.Round)

    // The head: a round helmet in the player's colour and a dark visor with a shine.
    val head = rig.p(0.03, 1.66)
    blob(head, rig.m(0.33), body)
    drawCircle(DuelColors.Skin, rig.m(0.2), rig.p(0.12, 1.6))
    val visor = Path().apply {
        val a = rig.p(-0.02, 1.74)
        val b = rig.p(0.34, 1.74)
        val c2 = rig.p(0.34, 1.56)
        val d = rig.p(0.0, 1.58)
        moveTo(a.x, a.y)
        lineTo(b.x, b.y)
        quadraticTo(rig.p(0.4, 1.66).x, rig.p(0.4, 1.66).y, c2.x, c2.y)
        lineTo(d.x, d.y)
        close()
    }
    drawPath(visor, DuelColors.Outline, style = Stroke(rig.m(0.05), join = StrokeJoin.Round))
    drawPath(visor, Brush.verticalGradient(listOf(Color(0xFF3A5A9A), DuelColors.Visor), startY = rig.p(0.0, 1.76).y, endY = rig.p(0.0, 1.56).y))
    drawLine(Color.White.copy(alpha = 0.7f), rig.p(0.06, 1.71), rig.p(0.18, 1.71), strokeWidth = rig.m(0.04), cap = StrokeCap.Round)
    // A small antenna with a light.
    drawLine(DuelColors.Metal, rig.p(-0.18, 1.92), rig.p(-0.26, 2.15), strokeWidth = rig.m(0.04), cap = StrokeCap.Round)
    drawCircle(DuelColors.Gold, rig.m(0.06), rig.p(-0.26, 2.17))

    if (down) {
        // Dizzy stars over the head.
        for (k in 0 until 3) {
            val a = timeS * 4 + k * 2.1
            val c = rig.p(0.1, 2.1)
            star(Offset(c.x + rig.m(0.32) * cos(a).toFloat(), c.y + rig.m(0.12) * sin(a).toFloat()), rig.m(0.1), a.toFloat(), DuelColors.Gold)
        }
        return
    }

    // The gun along the aim, held at the hand; then the near arm.
    val hand = shoulder + dir * 0.42
    drawGun(view, hand, dir, facing, weapon)
    limb(listOf(view.at(shoulder), view.at(hand)), rig.m(0.16), body)
    blob(view.at(hand), rig.m(0.09), DuelColors.Skin)
    if (flashAgeMs in 0..70) {
        val tip = Soldier.muzzle(soldier.feet, aim)
        val muzzle = hand + dir * (if (weapon == Weapon.RIFLE) 0.95 else 0.5)
        val c = view.at(if ((tip - muzzle).length < 0.6) muzzle else tip)
        val k = 1f - flashAgeMs / 70f
        drawCircle(Brush.radialGradient(listOf(Color(0xCCFFF0A0), Color.Transparent), center = c, radius = rig.m(0.6)), rig.m(0.6) * (0.6f + 0.4f * k), c)
        star(c, rig.m(0.3) * (0.7f + 0.3f * k), (aim + timeS * 30).toFloat(), Color(0xFFFFF7D0), inner = 0.35f)
    }
}

/** A pistol or a rifle in dark metal, its back end at [hand], pointing along [dir]. */
private fun DrawScope.drawGun(view: ArenaView, hand: Vec, dir: Vec, facing: Float, weapon: Weapon) {
    // "Up" across the gun is the side away from the grip, whichever way the trooper faces.
    val up = if (facing > 0) 1.0 else -1.0
    val outline = Stroke(view.m(0.035), join = StrokeJoin.Round)
    val parts = when (weapon) {
        Weapon.PISTOL -> listOf(
            quad(view, hand, dir, -0.05, 0.42, -0.04 * up, 0.07 * up) to DuelColors.Gun,
            quad(view, hand, dir, -0.04, 0.08, -0.04 * up, -0.2 * up) to Color(0xFF4A3426),
            quad(view, hand, dir, 0.0, 0.36, 0.05 * up, 0.09 * up) to Color(0xFF555A66),
        )
        Weapon.RIFLE -> listOf(
            quad(view, hand, dir, -0.38, -0.02, -0.07 * up, 0.06 * up) to Color(0xFF6B4A2A),
            quad(view, hand, dir, -0.04, 0.62, -0.05 * up, 0.08 * up) to DuelColors.Gun,
            quad(view, hand, dir, 0.6, 0.95, -0.02 * up, 0.04 * up) to Color(0xFF3B3F48),
            quad(view, hand, dir, 0.18, 0.3, -0.05 * up, -0.28 * up) to Color(0xFF3B3F48),
            quad(view, hand, dir, 0.1, 0.3, 0.08 * up, 0.13 * up) to Color(0xFF555A66),
        )
    }
    for ((path, _) in parts) drawPath(path, DuelColors.Outline, style = outline)
    for ((path, c) in parts) drawPath(path, c)
    // A shine along the top.
    val a = view.at(hand + dir * 0.05 + Vec(-dir.y, dir.x) * (0.05 * up))
    val b = view.at(hand + dir * (if (weapon == Weapon.RIFLE) 0.55 else 0.35) + Vec(-dir.y, dir.x) * (0.05 * up))
    drawLine(Color.White.copy(alpha = 0.3f), a, b, strokeWidth = view.m(0.025), cap = StrokeCap.Round)
}

/** The player's name over the other trooper. */
fun DrawScope.drawNameTag(view: ArenaView, feet: Vec, name: String, color: Color, text: TextMeasurer) {
    val layout = text.measure(name, TextStyle(color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold))
    val c = view.at(feet + Vec(0.0, 2.6))
    val w = layout.size.width.toFloat()
    val h = layout.size.height.toFloat()
    drawRoundRect(color.shade(0.55f).copy(alpha = 0.8f), topLeft = Offset(c.x - w / 2 - 10f, c.y - h / 2 - 3f), size = Size(w + 20f, h + 6f), cornerRadius = CornerRadius(h))
    drawText(layout, topLeft = Offset(c.x - w / 2, c.y - h / 2))
}

// ---------------------------------------------------------------------------------------------------------------
// Bullets and hits
// ---------------------------------------------------------------------------------------------------------------

/** Each bullet as a short glowing streak behind its head. */
fun DrawScope.drawBullets(view: ArenaView, bullets: List<Bullet>, nowMs: Long, mine: Color, theirs: Color) {
    for (b in bullets) {
        val t = (nowMs - b.startMs) / 1000.0
        if (t < 0 || t > b.weapon.lifeS) continue
        val head = view.at(b.at(t))
        val tail = view.at(b.at((t - 0.035).coerceAtLeast(0.0)))
        val tint = if (b.mine) mine else theirs
        drawLine(tint.copy(alpha = 0.35f), tail, head, strokeWidth = view.m(0.2), cap = StrokeCap.Round)
        drawLine(DuelColors.Tracer, tail, head, strokeWidth = view.m(0.07), cap = StrokeCap.Round)
        drawCircle(Color.White, view.m(0.06), head)
    }
}

/** [effects] false: the 3D view shows the sparks, so only the numbers. Sparks where a bullet struck a block; a pop, the damage and "Headshot!" where it struck a trooper. */
fun DrawScope.drawImpacts(view: ArenaView, impacts: List<Impact>, nowMs: Long, text: TextMeasurer, headshot: String, effects: Boolean = true) {
    for (hit in impacts) {
        val age = (nowMs - hit.atMs).coerceAtLeast(0)
        val k = (age / 900f).coerceIn(0f, 1f)
        val c = view.at(hit.at)
        if (hit.side == null) {
            if (age > 320 || !effects) continue
            val q = age / 320f
            for (s in 0 until 6) {
                val a = (s * 1.05 + hit.atMs % 7).toFloat()
                val r0 = view.m(0.08 + 0.3 * q)
                val r1 = view.m(0.18 + 0.45 * q)
                drawLine(Color(0xFFFFE08A).copy(alpha = 1f - q), Offset(c.x + r0 * cos(a), c.y + r0 * sin(a)), Offset(c.x + r1 * cos(a), c.y + r1 * sin(a)), strokeWidth = view.m(0.04), cap = StrokeCap.Round)
            }
            drawCircle(Color(0x88B9A98F), view.m(0.12 + 0.25 * q), Offset(c.x, c.y - view.m(0.2 * q)))
            continue
        }
        if (age < 220 && effects) {
            val q = age / 220f
            drawCircle(Color.White.copy(alpha = 1f - q), view.m(0.2 + 0.45 * q), c, style = Stroke(view.m(0.07)))
            star(c, view.m(0.22) * (1f - q * 0.5f), q * 3f, Color(0xFFFFF3B0).copy(alpha = 1f - q))
        }
        if (hit.damage > 0) {
            val rise = view.m(0.6 + 1.2 * k)
            val alpha = (1f - k * k).coerceIn(0f, 1f)
            val big = hit.part == HitPart.HEAD
            val layout = text.measure(
                "−${hit.damage}",
                TextStyle(color = (if (big) Color(0xFFFFD25E) else Color.White).copy(alpha = alpha), fontSize = if (big) 22.sp else 17.sp, fontWeight = FontWeight.Black),
            )
            // Beside the head, so it does not cover the name over it.
            val tl = Offset(c.x + view.m(0.45), c.y - rise - layout.size.height)
            drawText(text.measure("−${hit.damage}", TextStyle(color = DuelColors.Outline.copy(alpha = alpha), fontSize = if (big) 22.sp else 17.sp, fontWeight = FontWeight.Black)), topLeft = tl + Offset(2f, 2f))
            drawText(layout, topLeft = tl)
            if (big) {
                val label = text.measure(headshot, TextStyle(color = Color(0xFFFFD25E).copy(alpha = alpha), fontSize = 13.sp, fontWeight = FontWeight.Bold))
                drawText(label, topLeft = Offset(tl.x, tl.y - label.size.height))
            }
        }
    }
}

/** Where the gun points while the right stick is held: dots along the aim, up to the first block. */
fun DrawScope.drawAimGuide(view: ArenaView, arena: Arena, me: Soldier, aim: Double) {
    val from = Soldier.muzzle(me.feet, aim)
    val dir = Vec(cos(aim), sin(aim))
    val reach = AIM_GUIDE_M * (arena.firstBlock(from, from + dir * AIM_GUIDE_M) ?: 1.0)
    var d = 0.6
    while (d < reach) {
        drawCircle(Color.White.copy(alpha = (0.5 * (1 - d / AIM_GUIDE_M)).toFloat()), view.m(0.045), view.at(from + dir * d))
        d += 0.55
    }
}

private const val AIM_GUIDE_M = 13.0

/** Red at the edges of the screen: a flash when this player is struck, and a slow pulse while little health is left. */
fun DrawScope.drawDanger(struckMsAgo: Long?, lowHealth: Boolean, nowMs: Long) {
    val struck = struckMsAgo?.let { (1f - it / 380f).coerceIn(0f, 1f) } ?: 0f
    val low = if (lowHealth) 0.2f + 0.1f * sin(nowMs / 260.0).toFloat() else 0f
    val a = max(struck * 0.45f, low)
    if (a <= 0.01f) return
    drawRect(
        Brush.radialGradient(
            0.55f to Color.Transparent, 1f to Color(0xFFE5173A).copy(alpha = a),
            center = Offset(size.width / 2f, size.height / 2f), radius = max(size.width, size.height) * 0.6f,
        ),
    )
}

/** When the other trooper is off the screen: a pointer at the edge, toward them. */
fun DrawScope.drawPeerPointer(view: ArenaView, peer: Vec, color: Color) {
    val target = view.at(peer + Vec(0.0, 1.0))
    val margin = 40f
    if (target.x in 0f..size.width && target.y in 0f..size.height) return
    val cx = size.width / 2f
    val cy = size.height / 2f
    val dx = target.x - cx
    val dy = target.y - cy
    val k = min((cx - margin) / max(abs(dx), 1e-3f), (cy - margin) / max(abs(dy), 1e-3f))
    val at = Offset(cx + dx * k, cy + dy * k)
    val a = atan2(dy, dx)
    val r = 18f
    val tri = Path().apply {
        moveTo(at.x + r * cos(a), at.y + r * sin(a))
        lineTo(at.x + r * 0.7f * cos(a + 2.4f), at.y + r * 0.7f * sin(a + 2.4f))
        lineTo(at.x + r * 0.7f * cos(a - 2.4f), at.y + r * 0.7f * sin(a - 2.4f))
        close()
    }
    drawCircle(Color.Black.copy(alpha = 0.35f), r * 1.15f, at)
    drawPath(tri, color)
}

/** A thumb stick: a ring at [origin] and its knob pushed by [knob] (each axis -1..1); faint while not held. */
fun DrawScope.drawStick(origin: Offset, radius: Float, knob: Offset, held: Boolean, tint: Color) {
    val a = if (held) 1f else 0.55f
    drawCircle(Color.Black.copy(alpha = 0.22f * a), radius, origin)
    drawCircle(Color.White.copy(alpha = 0.45f * a), radius, origin, style = Stroke(3f))
    val k = Offset(origin.x + knob.x * radius, origin.y - knob.y * radius)
    drawCircle(tint.copy(alpha = 0.55f * a), radius * 0.42f, k)
    drawCircle(Color.White.copy(alpha = 0.8f * a), radius * 0.42f, k, style = Stroke(3f))
}

/** Fraction 0..1 of [v] along its length, for the joystick's knob. */
internal fun clampUnit(x: Float, y: Float): Offset {
    val l = sqrt(x * x + y * y)
    return if (l <= 1f) Offset(x, y) else Offset(x / l, y / l)
}
