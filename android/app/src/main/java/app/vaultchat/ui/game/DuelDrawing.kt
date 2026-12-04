package app.vaultchat.ui.game

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.vaultchat.domain.game.Arrow
import app.vaultchat.domain.game.ArrowKind
import app.vaultchat.domain.game.Field
import app.vaultchat.domain.game.Flight
import app.vaultchat.domain.game.FlightEnd
import app.vaultchat.domain.game.HitMark
import app.vaultchat.domain.game.HitPart
import app.vaultchat.domain.game.LiveArrow
import app.vaultchat.domain.game.Vec
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Arrow Duel's own palette: an evening valley (original art, D-33). */
object DuelColors {
    val SkyTop = Color(0xFF1B1840)
    val SkyMid = Color(0xFF5B3A78)
    val SkyLow = Color(0xFFF08A5D)
    val Sun = Color(0xFFFFD27A)
    val HillFar = Color(0xFF3B2B5C)
    val HillNear = Color(0xFF2A2145)
    val Ground = Color(0xFF2B1E2F)
    val Grass = Color(0xFF4FA36B)
    val Rock = Color(0xFF5E6378)
    val RockTop = Color(0xFF8D93AB)
    val RockCrack = Color(0xFF474B5E)
    val Me = Color(0xFF3FE0D0)
    val Peer = Color(0xFFFF6F7D)
    val Shaft = Color(0xFFE9D8B4)
    val Steel = Color(0xFFCBD2DC)
    val Bow = Color(0xFFD9A441)

    fun of(kind: ArrowKind): Color = when (kind) {
        ArrowKind.NORMAL -> Color(0xFFF2F2F2)
        ArrowKind.FIRE -> Color(0xFFFF7A1A)
        ArrowKind.ICE -> Color(0xFF7FE3FF)
        ArrowKind.LIGHTNING -> Color(0xFFFFE34D)
        ArrowKind.AXE -> Color(0xFFB8C0CC)
        ArrowKind.BOMB -> Color(0xFFFF4D4D)
    }
}

/** World metres to screen pixels. The player's own archer is always drawn on the left ([mirror] for the right one). */
class DuelView private constructor(
    private val width: Float,
    private val height: Float,
    val mirror: Boolean,
    /** Pixels per metre. */
    val scale: Float,
    private val left: Float,
    val groundY: Float,
) {
    fun x(wx: Double): Float = left + ((if (mirror) Field.WIDTH - wx else wx) + MARGIN).toFloat() * scale
    fun y(wy: Double): Float = groundY - wy.toFloat() * scale
    fun at(v: Vec) = Offset(x(v.x), y(v.y))
    fun m(metres: Double): Float = metres.toFloat() * scale

    /** A screen drag of ([dx], [dy]) pixels as a world pull of length 0..1 (a full draw is 45 % of the short side). */
    fun pull(dx: Float, dy: Float): Pair<Double, Double> {
        val full = min(width, height) * 0.45f
        return Pair(((if (mirror) -dx else dx) / full).toDouble(), (-dy / full).toDouble())
    }

    companion object {
        const val MARGIN = 1.5
        val VISIBLE_W = (Field.WIDTH + 2 * MARGIN).toFloat()

        /** The whole field across, with at least 15 m of sky above the ground. */
        fun of(width: Float, height: Float, mirror: Boolean): DuelView {
            val scale = min(width / VISIBLE_W, height * 0.84f / 15f)
            return DuelView(width, height, mirror, scale, (width - VISIBLE_W * scale) / 2f, height * 0.84f)
        }

        /** A small picture with the world's origin in the middle, about 1.2 m across (the arrow picker). */
        fun icon(width: Float, height: Float): DuelView {
            val scale = width / 1.2f
            return DuelView(width, height, false, scale, width / 2f - MARGIN.toFloat() * scale, height / 2f)
        }
    }
}

fun DrawScope.drawScenery(view: DuelView, field: Field, timeS: Double) {
    drawRect(Brush.verticalGradient(0f to DuelColors.SkyTop, 0.55f to DuelColors.SkyMid, 0.84f to DuelColors.SkyLow))
    // A low sun and two lines of hills (drawn only from sine waves, the same on every phone).
    drawCircle(DuelColors.Sun.copy(alpha = 0.9f), radius = view.m(2.2), center = Offset(size.width * 0.62f, view.groundY - view.m(3.2)))
    for ((layer, color) in listOf(0 to DuelColors.HillFar, 1 to DuelColors.HillNear)) {
        val path = Path()
        path.moveTo(0f, view.groundY)
        val steps = 48
        for (i in 0..steps) {
            val fx = i / steps.toFloat()
            val h = if (layer == 0) 4.2 + 1.6 * sin(fx * 7.0 + 0.6) + 0.8 * sin(fx * 17.0) else 2.2 + 1.1 * sin(fx * 11.0 + 2.0) + 0.5 * sin(fx * 23.0)
            path.lineTo(fx * size.width, view.groundY - view.m(h))
        }
        path.lineTo(size.width, view.groundY)
        path.close()
        drawPath(path, color)
    }
    drawRect(DuelColors.Ground, topLeft = Offset(0f, view.groundY), size = androidx.compose.ui.geometry.Size(size.width, size.height - view.groundY))
    drawRect(DuelColors.Grass, topLeft = Offset(0f, view.groundY), size = androidx.compose.ui.geometry.Size(size.width, view.m(0.18)))
    // Grass blades swaying in the wind.
    val sway = (field.wind * 0.03 + 0.04 * sin(timeS * 2.0)).toFloat()
    var gx = 0f
    var i = 0
    while (gx < size.width) {
        val h = view.m(0.25 + 0.15 * ((i * 37) % 5) / 4.0)
        val dir = if (view.mirror) -1f else 1f
        drawLine(DuelColors.Grass, Offset(gx, view.groundY), Offset(gx + dir * sway * h * 3f, view.groundY - h), strokeWidth = view.m(0.05))
        gx += view.m(0.55)
        i++
    }
    field.rocks.forEachIndexed { index, rock ->
        val l = minOf(view.x(rock.left), view.x(rock.right))
        val r = maxOf(view.x(rock.left), view.x(rock.right))
        val top = view.y(rock.top)
        if (top >= view.groundY) return@forEachIndexed
        drawRect(DuelColors.Rock, topLeft = Offset(l, top), size = androidx.compose.ui.geometry.Size(r - l, view.groundY - top))
        drawRect(DuelColors.RockTop, topLeft = Offset(l, top), size = androidx.compose.ui.geometry.Size(r - l, view.m(0.16)))
        // A few cracks, placed by the rock's number.
        val h = view.groundY - top
        for (c in 0 until 3) {
            val cx = l + (r - l) * (0.2f + 0.3f * ((index + c * 2) % 3))
            val cy = top + h * (0.25f + 0.25f * c)
            if (cy > view.groundY - view.m(0.3)) continue
            drawLine(DuelColors.RockCrack, Offset(cx, cy), Offset(cx + view.m(0.35), cy + view.m(0.3)), strokeWidth = view.m(0.05))
            drawLine(DuelColors.RockCrack, Offset(cx + view.m(0.35), cy + view.m(0.3)), Offset(cx + view.m(0.2), cy + view.m(0.6)), strokeWidth = view.m(0.05))
        }
    }
}

/** One archer: [pose] from [ArcherBody.pose]; [aim] is the bow's direction; [frozen] tints it with ice. */
fun DrawScope.drawArcher(view: DuelView, pose: Array<Vec>, aim: Vec, color: Color, fallen: Boolean, frozen: Boolean, drawing: Boolean) {
    val body = if (frozen) Color(0xFFBFF3FF) else color
    val w = view.m(0.1)
    for ((a, b) in ArcherBody.BONES) {
        drawLine(body, view.at(pose[a]), view.at(pose[b]), strokeWidth = w, cap = StrokeCap.Round)
    }
    val head = view.at(pose[ArcherBody.HEAD])
    drawCircle(body, radius = view.m(0.28), center = head)
    // A band around the head in a darker shade, and an eye looking at the other archer.
    drawCircle(Color.Black.copy(alpha = 0.25f), radius = view.m(0.28), center = head, style = Stroke(view.m(0.05)))
    if (!fallen) {
        val look = if (pose[ArcherBody.BOW_HAND].x > pose[ArcherBody.HEAD].x) 1f else -1f
        val eye = Offset(view.x(pose[ArcherBody.HEAD].x) + (if (view.mirror) -look else look) * view.m(0.12), head.y - view.m(0.04))
        drawCircle(Color(0xFF1B1840), radius = view.m(0.055), center = eye)
    }
    if (frozen) drawCircle(Color(0x667FE3FF), radius = view.m(0.9), center = view.at(pose[ArcherBody.NECK]))
    // The bow: a curve through the bow hand, bent away from the string.
    val hand = pose[ArcherBody.BOW_HAND]
    val len = sqrt(aim.x * aim.x + aim.y * aim.y).coerceAtLeast(1e-6)
    val u = if (fallen) Vec(0.0, 1.0) else Vec(aim.x / len, aim.y / len)
    val n = Vec(-u.y, u.x)
    val tip1 = Vec(hand.x + n.x * 0.5 - u.x * 0.14, hand.y + n.y * 0.5 - u.y * 0.14)
    val tip2 = Vec(hand.x - n.x * 0.5 - u.x * 0.14, hand.y - n.y * 0.5 - u.y * 0.14)
    val bend = Vec(hand.x + u.x * 0.22, hand.y + u.y * 0.22)
    val bow = Path().apply {
        moveTo(view.x(tip1.x), view.y(tip1.y))
        quadraticTo(view.x(bend.x), view.y(bend.y), view.x(tip2.x), view.y(tip2.y))
    }
    drawPath(bow, DuelColors.Bow, style = Stroke(view.m(0.07), cap = StrokeCap.Round))
    val stringTo = if (drawing && !fallen) pose[ArcherBody.BACK_HAND] else Vec((tip1.x + tip2.x) / 2, (tip1.y + tip2.y) / 2)
    drawLine(Color.White.copy(alpha = 0.8f), view.at(tip1), view.at(stringTo), strokeWidth = view.m(0.025))
    drawLine(Color.White.copy(alpha = 0.8f), view.at(stringTo), view.at(tip2), strokeWidth = view.m(0.025))
}

/** Where to draw an arrow that stuck in the ground: with its tip only a little way in. */
private fun restingPoint(flight: Flight): Pair<Vec, Vec> {
    val end = flight.end
    var i = flight.points.size - 1
    if (end is FlightEnd.Stuck && end.at.y < 0) {
        while (i > 1 && flight.points[i].y < -0.25) i--
    }
    val p = flight.points[i]
    val q = flight.points[(i - 1).coerceAtLeast(0)]
    return p to Vec(p.x - q.x, p.y - q.y)
}

/** Arrows in the air and resting where they landed; a bomb bursts when it lands. */
fun DrawScope.drawArrows(view: DuelView, arrows: List<LiveArrow>, nowMs: Long) {
    for (arrow in arrows) {
        val t = (nowMs - arrow.startMs) / 1000.0
        val flight = arrow.flight
        val landed = t >= flight.duration
        if (arrow.kind == ArrowKind.BOMB && landed) {
            val since = t - flight.duration
            if (since < 0.7) drawBurst(view, flight.points.last(), since / 0.7)
            continue
        }
        val (p, heading) = if (landed) restingPoint(flight) else flight.at(t) to flight.headingAt(t)
        if (!landed) drawTrail(view, arrow, t)
        drawArrow(view, p, heading, arrow.kind, spin = t)
    }
}

private fun DrawScope.drawTrail(view: DuelView, arrow: LiveArrow, t: Double) {
    val i = (t / Arrow.DT).toInt().coerceIn(0, arrow.flight.points.size - 1)
    val color = DuelColors.of(arrow.kind)
    when (arrow.kind) {
        ArrowKind.LIGHTNING -> {
            // A jagged bolt behind it.
            val path = Path()
            var first = true
            for (k in 0..24 step 3) {
                val p = arrow.flight.points[(i - k).coerceAtLeast(0)]
                val jitter = if (k == 0) 0.0 else 0.18 * sin(k * 2.7 + t * 40)
                if (first) path.moveTo(view.x(p.x), view.y(p.y + jitter)) else path.lineTo(view.x(p.x), view.y(p.y + jitter))
                first = false
            }
            drawPath(path, color, style = Stroke(view.m(0.07), cap = StrokeCap.Round))
        }
        ArrowKind.NORMAL, ArrowKind.AXE -> Unit
        else -> for (k in 1..10) {
            val p = arrow.flight.points[(i - k * 2).coerceAtLeast(0)]
            val fade = 1f - k / 11f
            val glow = if (arrow.kind == ArrowKind.FIRE && k % 2 == 0) Color(0xFFFFD34D) else color
            drawCircle(glow.copy(alpha = 0.55f * fade), radius = view.m(0.06 + 0.1 * fade), center = view.at(p))
        }
    }
}

/** One arrow with its tip at [tip], flying along [heading]. */
fun DrawScope.drawArrow(view: DuelView, tip: Vec, heading: Vec, kind: ArrowKind, spin: Double = 0.0) {
    val len = sqrt(heading.x * heading.x + heading.y * heading.y)
    val u = if (len < 1e-9) Vec(1.0, 0.0) else Vec(heading.x / len, heading.y / len)
    val n = Vec(-u.y, u.x)
    val color = DuelColors.of(kind)
    when (kind) {
        ArrowKind.AXE -> {
            // A spinning throwing axe.
            val a = spin * 14.0
            val d = Vec(cos(a), sin(a))
            val e = Vec(-d.y, d.x)
            val end = Vec(tip.x + d.x * 0.4, tip.y + d.y * 0.4)
            drawLine(Color(0xFF8A5A2B), view.at(Vec(tip.x - d.x * 0.4, tip.y - d.y * 0.4)), view.at(end), strokeWidth = view.m(0.07), cap = StrokeCap.Round)
            val blade = Path().apply {
                moveTo(view.x(end.x), view.y(end.y))
                lineTo(view.x(end.x + e.x * 0.32 - d.x * 0.12), view.y(end.y + e.y * 0.32 - d.y * 0.12))
                lineTo(view.x(end.x + e.x * 0.28 - d.x * 0.38), view.y(end.y + e.y * 0.28 - d.y * 0.38))
                lineTo(view.x(end.x - d.x * 0.22), view.y(end.y - d.y * 0.22))
                close()
            }
            drawPath(blade, DuelColors.Steel)
        }
        ArrowKind.BOMB -> {
            drawCircle(Color(0xFF2A2A33), radius = view.m(0.22), center = view.at(tip))
            drawCircle(Color.White.copy(alpha = 0.35f), radius = view.m(0.07), center = view.at(Vec(tip.x - 0.07, tip.y + 0.08)))
            val fuse = Vec(tip.x - u.x * 0.3, tip.y - u.y * 0.3)
            drawLine(Color(0xFF8A5A2B), view.at(tip), view.at(fuse), strokeWidth = view.m(0.04))
            val flicker = (0.6 + 0.4 * sin(spin * 50)).toFloat()
            drawCircle(Color(0xFFFFD34D).copy(alpha = flicker), radius = view.m(0.09), center = view.at(fuse))
        }
        else -> {
            val tail = Vec(tip.x - u.x * 0.85, tip.y - u.y * 0.85)
            drawLine(DuelColors.Shaft, view.at(tip), view.at(tail), strokeWidth = view.m(0.05), cap = StrokeCap.Round)
            val head = Path().apply {
                moveTo(view.x(tip.x + u.x * 0.12), view.y(tip.y + u.y * 0.12))
                lineTo(view.x(tip.x - u.x * 0.1 + n.x * 0.09), view.y(tip.y - u.y * 0.1 + n.y * 0.09))
                lineTo(view.x(tip.x - u.x * 0.1 - n.x * 0.09), view.y(tip.y - u.y * 0.1 - n.y * 0.09))
                close()
            }
            drawPath(head, if (kind == ArrowKind.NORMAL) DuelColors.Steel else color)
            // Feathers in the arrow's colour.
            for (s in listOf(1.0, -1.0)) {
                drawLine(
                    if (kind == ArrowKind.NORMAL) Color(0xFFE85D75) else color,
                    view.at(Vec(tail.x + u.x * 0.18, tail.y + u.y * 0.18)),
                    view.at(Vec(tail.x + n.x * 0.1 * s, tail.y + n.y * 0.1 * s)),
                    strokeWidth = view.m(0.05),
                )
            }
            if (kind != ArrowKind.NORMAL) drawCircle(color.copy(alpha = 0.35f), radius = view.m(0.2), center = view.at(tip))
        }
    }
}

/** A bomb's burst, [progress] 0..1. */
fun DrawScope.drawBurst(view: DuelView, at: Vec, progress: Double) {
    val p = progress.toFloat().coerceIn(0f, 1f)
    drawCircle(Color(0xFFFFD34D).copy(alpha = 1f - p), radius = view.m(Arrow.BLAST_RADIUS * (0.3 + 0.7 * p)), center = view.at(at))
    drawCircle(Color(0xFFFF6A2B).copy(alpha = (1f - p) * 0.8f), radius = view.m(Arrow.BLAST_RADIUS * (0.2 + 0.8 * p)), center = view.at(at), style = Stroke(view.m(0.25)))
}

/** Sparks where an arrow struck, the damage rising from it, and fire or ice lingering. */
fun DrawScope.drawHit(view: DuelView, hit: HitMark, nowMs: Long, text: TextMeasurer, headshot: String) {
    val t = (nowMs - hit.atMs) / 1000.0
    val color = DuelColors.of(hit.kind)
    if (t < 0.35) {
        val p = (t / 0.35).toFloat()
        drawCircle(color.copy(alpha = 1f - p), radius = view.m(0.2 + 0.6 * p), center = view.at(hit.at), style = Stroke(view.m(0.08)))
    }
    if (hit.kind == ArrowKind.FIRE) {
        for (k in 0 until 5) {
            val rise = ((t * 1.6 + k * 0.2) % 1.0)
            val x = hit.at.x + 0.12 * sin(k * 1.9 + t * 9)
            val alpha = ((1 - rise) * (1 - t / 2.5)).toFloat().coerceIn(0f, 1f)
            drawCircle((if (k % 2 == 0) Color(0xFFFF7A1A) else Color(0xFFFFD34D)).copy(alpha = alpha), radius = view.m(0.12 * (1 - rise) + 0.03), center = view.at(Vec(x, hit.at.y + rise * 0.7)))
        }
    }
    if (t < 1.4 && hit.part != HitPart.MISS) {
        val damage = hit.kind.damage(hit.part)
        val rise = view.m(0.6 + t * 0.9)
        val alpha = (1 - t / 1.4).toFloat().coerceIn(0f, 1f)
        val label = if (hit.part == HitPart.HEAD) "$headshot  −$damage" else "−$damage"
        val layout = text.measure(label, TextStyle(color = Color.White.copy(alpha = alpha), fontSize = 18.sp, fontWeight = FontWeight.Black))
        val at = view.at(hit.at)
        drawText(layout, topLeft = Offset(at.x - layout.size.width / 2f, at.y - rise - layout.size.height))
    }
}

/** The dotted start of the flight while aiming, and how far the string is drawn. */
fun DrawScope.drawAim(view: DuelView, preview: Flight?, start: Offset, finger: Offset, power: Float, color: Color) {
    drawLine(Color.White.copy(alpha = 0.25f), start, finger, strokeWidth = 3f, cap = StrokeCap.Round)
    drawCircle(Color.White.copy(alpha = 0.35f), radius = 10f, center = start)
    drawCircle(color.copy(alpha = 0.5f + 0.5f * power), radius = 8f + 10f * power, center = finger, style = Stroke(4f))
    val points = preview?.points ?: return
    var i = 0
    while (i < points.size) {
        val alpha = 1f - i / points.size.toFloat()
        drawCircle(Color.White.copy(alpha = 0.85f * alpha), radius = view.m(0.07), center = view.at(points[i]))
        i += 4
    }
}

/** A ring above the archer's head showing the reload (or the ice) wearing off; [left] 1..0. */
fun DrawScope.drawReload(view: DuelView, head: Vec, left: Float, color: Color) {
    if (left <= 0f) return
    val c = view.at(Vec(head.x, head.y + 0.65))
    val r = view.m(0.18)
    drawCircle(Color.Black.copy(alpha = 0.35f), radius = r, center = c, style = Stroke(view.m(0.07)))
    drawArc(
        color,
        startAngle = -90f,
        sweepAngle = 360f * left,
        useCenter = false,
        topLeft = Offset(c.x - r, c.y - r),
        size = androidx.compose.ui.geometry.Size(2 * r, 2 * r),
        style = Stroke(view.m(0.07), cap = StrokeCap.Round),
    )
}
