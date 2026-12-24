package app.vaultchat.ui.game.arrow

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
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import app.vaultchat.domain.game.arrow.Arrow
import app.vaultchat.domain.game.arrow.ArrowKind
import app.vaultchat.domain.game.arrow.Field
import app.vaultchat.domain.game.arrow.Flight
import app.vaultchat.domain.game.arrow.FlightEnd
import app.vaultchat.domain.game.arrow.HitMark
import app.vaultchat.domain.game.arrow.HitPart
import app.vaultchat.domain.game.arrow.LiveArrow
import app.vaultchat.domain.game.arrow.Vec
import app.vaultchat.ui.game.arrow3d.Zoom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Arrow Duel's own palette: a storybook valley at golden hour, drawn in a soft cartoon style (original art, D-33;
 * owner 2026-12-04 asked for a warmer, animated-film look). No characters, logos or places from any film.
 */
object DuelColors {
    val SkyTop = Color(0xFF130E3A)
    val SkyMid = Color(0xFF8B7CC8)
    val SkyLow = Color(0xFFFFB98A)
    val Horizon = Color(0xFFFFE2A8)
    val Sun = Color(0xFFFFE08A)
    val SunCore = Color(0xFFFFF8DC)
    val Mountain = Color(0xFF9A8ED2)
    val MountainHaze = Color(0xFFD3BFE6)
    val HillMidTop = Color(0xFF93C97C)
    val HillMidLow = Color(0xFF64A266)
    val HillNearTop = Color(0xFF62AE57)
    val HillNearLow = Color(0xFF3E8045)
    val Leaf = Color(0xFF3F8A47)
    val LeafLight = Color(0xFF6DBB5A)
    val Trunk = Color(0xFF7A4B2A)
    val Soil = Color(0xFF8A5A34)
    val SoilDeep = Color(0xFF55351F)
    val Grass = Color(0xFF5DB24A)
    val GrassLight = Color(0xFFA6E36F)
    val GrassDark = Color(0xFF3F8C35)
    val Rock = Color(0xFFB9AA98)
    val RockDeep = Color(0xFF7D6E60)
    val Moss = Color(0xFF6CBF4E)
    val Outline = Color(0xFF2B1D2E)
    val Me = Color(0xFF35C6BE)
    val Peer = Color(0xFFF2589A)
    val Skin = Color(0xFFFFD4B0)
    val SkinShade = Color(0xFFF0B08A)
    val Hair = Color(0xFF6B3A1E)
    val Pants = Color(0xFF41385C)
    val Boot = Color(0xFF6E4024)
    val Leather = Color(0xFF8A5A2B)
    /** The jetpack (owner 2026-12-06). */
    val Metal = Color(0xFF8C9BB0)
    val Gold = Color(0xFFFFD25E)
    val Shaft = Color(0xFFD9A066)
    val Steel = Color(0xFFD5DCE6)
    val Bow = Color(0xFFBF7731)
    val BowLight = Color(0xFFEDB670)
    val Feather = Color(0xFFFFF1D6)
    val Fletch = Color(0xFFE8505B)

    fun of(kind: ArrowKind): Color = when (kind) {
        ArrowKind.NORMAL -> Color(0xFFF2F2F2)
        ArrowKind.FIRE -> Color(0xFFFF7A1A)
        ArrowKind.ICE -> Color(0xFF7FE3FF)
        ArrowKind.LIGHTNING -> Color(0xFFFFE34D)
        ArrowKind.AXE -> Color(0xFFB8C0CC)
        ArrowKind.BOMB -> Color(0xFFFF4D4D)
    }
}

/** [this] colour made darker (below 1) or lighter (above 1). */
private fun Color.shade(f: Float): Color =
    if (f <= 1f) Color(red * f, green * f, blue * f, alpha)
    else Color(red + (1 - red) * (f - 1), green + (1 - green) * (f - 1), blue + (1 - blue) * (f - 1), alpha)

/** The fractional part, always 0..1. */
private fun frac(x: Double): Double = x - floor(x)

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

        /** The whole field across, with at least 15 m of sky above the ground; [zoom] stretches and moves that picture. */
        fun of(width: Float, height: Float, mirror: Boolean, zoom: Zoom = Zoom.NONE): DuelView {
            val scale = min(width / VISIBLE_W, height * 0.84f / 15f)
            val left = (width - VISIBLE_W * scale) / 2f
            return DuelView(width, height, mirror, scale * zoom.z, zoom.z * left + zoom.tx, zoom.z * height * 0.84f + zoom.ty)
        }

        /** A small picture with the world's origin in the middle, about 1.2 m across (the arrow picker). */
        fun icon(width: Float, height: Float): DuelView {
            val scale = width / 1.2f
            return DuelView(width, height, false, scale, width / 2f - MARGIN.toFloat() * scale, height / 2f)
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------
// The valley: a soft, lit look (owner 2026-12-04, after a reference picture: a dusk sky, a big setting sun behind dark
// hills, stacked stone pillars and thick grass). Original art; only the screen reads it.
// ---------------------------------------------------------------------------------------------------------------

/** A repeatable pseudo-random number 0..1 for item [i] of set [s] (scenery only, the same every frame). */
private fun hash(i: Int, s: Int): Double = frac(sin(i * 12.9898 + s * 78.233) * 43758.5453)

private fun farHillH(fx: Double) = 3.6 + 1.3 * sin(fx * 5.2 + 1.0) + 0.55 * sin(fx * 13.0 + 0.4)
private fun nearHillH(fx: Double) = 2.0 + 0.8 * sin(fx * 8.0 + 2.4) + 0.3 * sin(fx * 19.0)

/** A line of hills from the height function [h] (metres over the field's width), closed down to the ground. */
private fun DrawScope.hills(view: DuelView, h: (Double) -> Double, steps: Int = 72): Pair<Path, Path> {
    val fill = Path()
    val ridge = Path()
    fill.moveTo(0f, view.groundY)
    for (i in 0..steps) {
        val fx = i / steps.toDouble()
        val px = (fx * size.width).toFloat()
        val py = view.groundY - view.m(h(fx))
        fill.lineTo(px, py)
        if (i == 0) ridge.moveTo(px, py) else ridge.lineTo(px, py)
    }
    fill.lineTo(size.width, view.groundY)
    fill.close()
    return fill to ridge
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

/** A five-pointed star (hits). */
private fun DrawScope.star(c: Offset, r: Float, turn: Float, color: Color) {
    val p = Path()
    for (k in 0 until 10) {
        val a = turn + k * PI.toFloat() / 5f - PI.toFloat() / 2f
        val rr = if (k % 2 == 0) r else r * 0.45f
        val x = c.x + rr * cos(a)
        val y = c.y + rr * sin(a)
        if (k == 0) p.moveTo(x, y) else p.lineTo(x, y)
    }
    p.close()
    drawPath(p, DuelColors.Outline.copy(alpha = color.alpha), style = Stroke(r * 0.28f, join = StrokeJoin.Round))
    drawPath(p, color)
}

/**
 * One layer of grass blades along the bottom, standing on [baseY]: every [spacing] metres a tapering blade
 * [minH]..[maxH] metres tall, leaning with the wind; drawn as one path with [base] at the roots and [tip] at the tips.
 */
private fun DrawScope.grass(view: DuelView, baseY: Float, seed: Int, spacing: Double, minH: Double, maxH: Double, base: Color, tip: Color, sway: Float, timeS: Double) {
    val path = Path()
    val step = view.m(spacing)
    var x = -step
    var i = 0
    while (x < size.width + step) {
        val r1 = hash(i, seed)
        val r2 = hash(i, seed + 1)
        val h = view.m(minH + (maxH - minH) * r1)
        val bx = x + step * (r2.toFloat() - 0.5f)
        val lean = (hash(i, seed + 2).toFloat() - 0.5f) * 0.7f + sway + 0.06f * sin((timeS * 1.7 + i * 0.37).toFloat())
        val half = view.m(0.03 + 0.03 * r2)
        val tx = bx + lean * h
        val ty = baseY - h
        path.moveTo(bx - half, baseY)
        path.quadraticTo(bx - half * 0.2f + lean * h * 0.35f, baseY - h * 0.55f, tx, ty)
        path.quadraticTo(bx + half * 0.4f + lean * h * 0.35f, baseY - h * 0.5f, bx + half, baseY)
        path.close()
        x += step
        i++
    }
    drawPath(path, Brush.verticalGradient(listOf(tip, base), startY = baseY - view.m(maxH), endY = baseY))
}

/** A stone pillar of stacked, weathered blocks with moss, from [top] down into the grass. */
private fun DrawScope.pillar(view: DuelView, index: Int, l: Float, r: Float, top: Float, bottom: Float, heightM: Double) {
    val blocks = maxOf(1, Math.round(heightM / 1.25).toInt())
    val bh = (bottom - top) / blocks
    val corner = CornerRadius(view.m(0.2))
    for (k in 0 until blocks) {
        val y0 = top + k * bh
        // Each block sits a little off the one above it.
        val jl = view.m(0.12) * (hash(index * 7 + k, 3).toFloat() - 0.5f)
        val jr = view.m(0.12) * (hash(index * 7 + k, 4).toFloat() - 0.5f)
        val bl = l + jl
        val br = r + jr
        val face = Brush.horizontalGradient(
            0f to Color(0xFF5E5A4E), 0.18f to Color(0xFF9C9683), 0.45f to Color(0xFFADA790), 0.8f to Color(0xFF7D7766), 1f to Color(0xFF4A473E),
            startX = bl, endX = br,
        )
        drawRoundRect(face, topLeft = Offset(bl, y0), size = Size(br - bl, bh - view.m(0.04)), cornerRadius = corner)
        // Light on the top edge, shade along the bottom.
        drawRoundRect(Color.White.copy(alpha = 0.16f), topLeft = Offset(bl + view.m(0.08), y0 + view.m(0.03)), size = Size(br - bl - view.m(0.16), view.m(0.09)), cornerRadius = CornerRadius(view.m(0.05)))
        drawRoundRect(
            Brush.verticalGradient(listOf(Color.Transparent, Color(0x55201C16)), startY = y0 + bh * 0.6f, endY = y0 + bh),
            topLeft = Offset(bl, y0), size = Size(br - bl, bh - view.m(0.04)), cornerRadius = corner,
        )
        // Weathering: dark pits and pale flecks.
        for (s in 0 until 6) {
            val px = bl + (br - bl) * (0.12f + 0.76f * hash(index * 31 + k * 5 + s, 5).toFloat())
            val py = y0 + bh * (0.15f + 0.7f * hash(index * 31 + k * 5 + s, 6).toFloat())
            val pw = view.m(0.1 + 0.22 * hash(index * 31 + k * 5 + s, 7))
            val dark = s % 2 == 0
            drawOval(
                (if (dark) Color(0xFF3B382F) else Color(0xFFC9C3AC)).copy(alpha = if (dark) 0.35f else 0.22f),
                topLeft = Offset(px, py), size = Size(pw, pw * 0.45f),
            )
        }
        // Moss in the cracks and on the ledges.
        for (s in 0 until 3) {
            if (hash(index * 13 + k * 3 + s, 8) < 0.45) continue
            val px = bl + (br - bl) * hash(index * 13 + k * 3 + s, 9).toFloat()
            val pw = view.m(0.25 + 0.35 * hash(index * 13 + k * 3 + s, 10))
            drawOval(Color(0xFF55702E).copy(alpha = 0.75f), topLeft = Offset(px - pw / 2, y0 - view.m(0.03)), size = Size(pw, view.m(0.16)))
            drawOval(Color(0xFF7E9A45).copy(alpha = 0.6f), topLeft = Offset(px - pw / 3, y0 - view.m(0.03)), size = Size(pw * 0.6f, view.m(0.08)))
        }
        if (k > 0) drawLine(Color(0x99242019), Offset(bl + view.m(0.1), y0 - view.m(0.02)), Offset(br - view.m(0.1), y0 - view.m(0.02)), strokeWidth = view.m(0.05), cap = StrokeCap.Round)
    }
    // The top the archer stands on: worn flat with a mossy rim.
    drawRoundRect(Color(0xFFB7B19A), topLeft = Offset(l + view.m(0.05), top - view.m(0.04)), size = Size(r - l - view.m(0.1), view.m(0.14)), cornerRadius = CornerRadius(view.m(0.07)))
    var mx = l + view.m(0.1)
    var j = 0
    while (mx < r - view.m(0.1)) {
        if (hash(index * 17 + j, 11) > 0.35) {
            val mw = view.m(0.18 + 0.14 * hash(index * 17 + j, 12))
            drawOval(Color(0xFF5F7C33).copy(alpha = 0.85f), topLeft = Offset(mx - mw / 2, top - view.m(0.02)), size = Size(mw, view.m(0.09)))
        }
        mx += view.m(0.22)
        j++
    }
}

fun DrawScope.drawScenery(view: DuelView, field: Field, timeS: Double) {
    val w = size.width
    val g = view.groundY
    val t = timeS.toFloat()

    // Dusk: deep indigo high up, glowing orange at the horizon.
    drawRect(
        Brush.verticalGradient(
            0f to DuelColors.SkyTop, 0.32f to Color(0xFF2A1F5E), 0.56f to Color(0xFF5A2F6E), 0.7f to Color(0xFFB04F6F),
            0.8f to Color(0xFFF08A4E), 0.84f to Color(0xFFFFB35C),
        ),
    )
    // Stars, fading towards the glow.
    for (i in 0 until 70) {
        val sx = (hash(i, 1) * w).toFloat()
        val fy = hash(i, 2)
        val sy = (fy * fy * g * 0.62).toFloat()
        val tw = (0.45 + 0.4 * sin(t * (1.5f + (i % 5) * 0.4f) + i * 1.7f)).toFloat() * (1f - sy / (g * 0.7f)).coerceIn(0f, 1f)
        val r = view.m(0.025 + 0.035 * hash(i, 3))
        drawCircle(Color.White.copy(alpha = tw), r, Offset(sx, sy))
        if (i % 9 == 0) sparkle(Offset(sx, sy), r * 4f, Color.White.copy(alpha = tw * 0.7f))
    }

    // A big setting sun with a wide glow, half behind the hills.
    val sun = Offset(w * 0.6f, g - view.m(3.6))
    val sunR = view.m(3.3)
    drawCircle(Brush.radialGradient(listOf(Color(0xFFFF9F45).copy(alpha = 0.55f), Color(0xFFFF6F5E).copy(alpha = 0.18f), Color.Transparent), center = sun, radius = sunR * 4.5f), sunR * 4.5f, sun)
    drawCircle(
        Brush.radialGradient(listOf(Color(0xFFFFF7CF), Color(0xFFFFE07A), Color(0xFFFFB238)), center = Offset(sun.x - sunR * 0.15f, sun.y - sunR * 0.25f), radius = sunR * 1.1f),
        sunR, sun,
    )

    // Two lines of dark hills, their ridges lit by the sun.
    val rim = Brush.radialGradient(listOf(Color(0xFFFFB46A), Color(0xFFFF8A5A).copy(alpha = 0.35f), Color.Transparent), center = sun, radius = w * 0.45f)
    val (far, farRidge) = hills(view, ::farHillH)
    drawPath(far, Brush.verticalGradient(listOf(Color(0xFF4A2C5E), Color(0xFF2E1C42)), startY = g - view.m(5.5), endY = g))
    drawPath(farRidge, rim, style = Stroke(view.m(0.09), cap = StrokeCap.Round, join = StrokeJoin.Round))
    val (near, nearRidge) = hills(view, ::nearHillH)
    drawPath(near, Brush.verticalGradient(listOf(Color(0xFF2C1B40), Color(0xFF1B1129)), startY = g - view.m(3.2), endY = g))
    drawPath(nearRidge, rim, style = Stroke(view.m(0.07), cap = StrokeCap.Round, join = StrokeJoin.Round))
    // Evening haze over the valley floor.
    drawRect(
        Brush.verticalGradient(listOf(Color.Transparent, Color(0x667A4A7A)), startY = g - view.m(2.2), endY = g),
        topLeft = Offset(0f, g - view.m(2.2)), size = Size(w, view.m(2.2)),
    )

    // The ground and the far grass.
    drawRect(Brush.verticalGradient(listOf(Color(0xFF22401A), Color(0xFF0C1A08)), startY = g - view.m(0.2), endY = size.height), topLeft = Offset(0f, g - view.m(0.2)), size = Size(w, size.height - g + view.m(0.2)))
    val sway = (field.wind * 0.04).toFloat() * (if (view.mirror) -1f else 1f)
    grass(view, g + view.m(0.05), 20, 0.11, 0.45, 0.95, Color(0xFF173012), Color(0xFF3E6A2A), sway, timeS)

    // The stone pillars.
    for ((index, rock) in field.rocks.withIndex()) {
        val l = min(view.x(rock.left), view.x(rock.right))
        val r = max(view.x(rock.left), view.x(rock.right))
        val top = view.y(rock.top)
        if (top >= g) continue
        pillar(view, index, l, r, top, g + view.m(0.3), rock.top)
    }

    // Thick grass in front, lit by the low sun, and leafy clumps.
    grass(view, g + view.m(0.35), 30, 0.1, 0.4, 0.85, Color(0xFF1F3F16), Color(0xFF5F9436), sway, timeS)
    for (b in 0 until 9) {
        val bx = (hash(b, 40) * w).toFloat()
        val by = g + view.m(0.55)
        val br = view.m(0.35 + 0.3 * hash(b, 41))
        for (k in 0 until 5) {
            val ox = br * (k - 2) * 0.45f
            val oy = -br * (0.3f + 0.4f * hash(b * 5 + k, 42).toFloat())
            drawCircle(Color(0xFF244A19), br * 0.55f, Offset(bx + ox, by + oy))
            drawCircle(Color(0xFF4F8A2E).copy(alpha = 0.8f), br * 0.3f, Offset(bx + ox - br * 0.1f, by + oy - br * 0.15f))
        }
    }
    grass(view, g + view.m(0.75), 50, 0.085, 0.35, 0.75, Color(0xFF2A5219), Color(0xFF9ACB4F), sway, timeS)
    grass(view, g + view.m(1.4), 60, 0.1, 0.55, 1.0, Color(0xFF1C3A12), Color(0xFF6FA83A), sway, timeS)
    grass(view, g + view.m(2.2), 70, 0.12, 0.7, 1.3, Color(0xFF14290C), Color(0xFF8CC248), sway, timeS)
    grass(view, size.height + view.m(0.2), 80, 0.14, 0.8, 1.5, Color(0xFF0F2009), Color(0xFF4E8A2A), sway, timeS)

    // Twinkles drifting low over the grass.
    for (f in 0 until 10) {
        val fx = hash(f, 60) * w + view.m(0.4 * sin(timeS * 0.5 + f * 2.0))
        val fy = g - view.m(0.3 + 2.5 * hash(f, 61) + 0.3 * sin(timeS * 0.7 + f))
        val a = (0.4 + 0.5 * sin(timeS * 2.6 + f * 1.7)).toFloat().coerceIn(0f, 1f)
        sparkle(Offset(fx.toFloat(), fy), view.m(0.14 + 0.08 * (f % 2)), Color(0xFFFFF3C4).copy(alpha = a))
    }

    // A soft vignette.
    drawRect(Brush.radialGradient(0.55f to Color.Transparent, 1f to Color(0x66100828), center = Offset(w / 2f, size.height / 2f), radius = max(w, size.height) * 0.75f))
}

// ---------------------------------------------------------------------------------------------------------------
// The archers: smooth, rounded figures in the player's colour, shaded as if lit from above-left
// ---------------------------------------------------------------------------------------------------------------

private fun Offset.scaled(k: Float) = Offset(x * k, y * k)
private fun unit(o: Offset): Offset {
    val l = sqrt(o.x * o.x + o.y * o.y)
    return if (l < 1e-4f) Offset(0f, -1f) else Offset(o.x / l, o.y / l)
}

/** Light falls from above-left on the screen. */
private val LIGHT = Offset(-0.45f, -0.89f)

private fun DrawScope.line(points: List<Offset>, width: Float, color: Color) {
    for (k in 0 until points.size - 1) drawLine(color, points[k], points[k + 1], strokeWidth = width, cap = StrokeCap.Round)
}

/** A rounded limb through [points]: a shaded rim, the colour, and a soft highlight toward the light. */
private fun DrawScope.tube(points: List<Offset>, width: Float, color: Color) {
    line(points, width, color.shade(0.55f))
    val s = LIGHT.scaled(width * 0.12f)
    line(points.map { it + s }, width * 0.74f, color)
    line(points.map { it + s.scaled(2.2f) }, width * 0.3f, color.shade(1.35f).copy(alpha = 0.75f))
}

/** A shaded ball, lit from above-left. */
private fun DrawScope.ball(c: Offset, r: Float, color: Color) {
    drawCircle(
        Brush.radialGradient(
            0f to color.shade(1.45f), 0.45f to color, 1f to color.shade(0.5f),
            center = Offset(c.x + LIGHT.x * r * 0.4f, c.y + LIGHT.y * r * 0.4f), radius = r * 1.5f,
        ),
        r, c,
    )
}

/**
 * One archer, a smooth rounded figure in the player's [color]: [pose] from [ArcherBody.pose]; [aim] is the bow's
 * direction; [frozen] wraps it in ice; [flinch] (0..1) is how hard it was just struck; [nocked] is the arrow on the
 * string while aiming.
 */
fun DrawScope.drawArcher(
    view: DuelView,
    pose: Array<Vec>,
    aim: Vec,
    color: Color,
    fallen: Boolean,
    frozen: Boolean,
    drawing: Boolean,
    timeS: Double = 0.0,
    flinch: Double = 0.0,
    nocked: ArrowKind? = null,
    /** The jetpack is firing (owner 2026-12-06): a flame under it. */
    jet: Boolean = false,
) {
    fun p(i: Int) = view.at(pose[i])
    val hip = p(ArcherBody.HIP)
    val neck = p(ArcherBody.NECK)
    val head = p(ArcherBody.HEAD)
    // The body's own up (from the hips to the neck) and forward (towards the other archer) on the screen.
    val up = unit(neck - hip)
    val side = Offset(-up.y, up.x)
    val lookX = if (p(ArcherBody.BOW_HAND).x >= head.x) 1f else -1f
    val fwd = if (side.x * lookX >= 0) side else side.scaled(-1f)
    fun at(base: Offset, f: Double, u: Double) = base + fwd.scaled(view.m(f)) + up.scaled(view.m(u))
    val far = color.shade(0.78f)

    // A soft shadow beneath the feet.
    if (!fallen) {
        val fx = (p(ArcherBody.FRONT_FOOT).x + p(ArcherBody.BACK_FOOT).x) / 2f
        val fy = max(p(ArcherBody.FRONT_FOOT).y, p(ArcherBody.BACK_FOOT).y)
        drawOval(
            Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent), center = Offset(fx, fy), radius = view.m(0.6)),
            topLeft = Offset(fx - view.m(0.6), fy - view.m(0.1)), size = Size(view.m(1.2), view.m(0.2)),
        )
    }

    // Legs (the far one darker) and rounded boots.
    for ((knee, foot, tone) in listOf(Triple(ArcherBody.BACK_KNEE, ArcherBody.BACK_FOOT, far), Triple(ArcherBody.FRONT_KNEE, ArcherBody.FRONT_FOOT, color))) {
        tube(listOf(hip, p(knee), p(foot)), view.m(0.25), tone)
        val f = p(foot)
        tube(listOf(Offset(f.x - lookX * view.m(0.04), f.y - view.m(0.03)), Offset(f.x + lookX * view.m(0.11), f.y - view.m(0.02))), view.m(0.22), tone.shade(0.8f))
    }

    // The jetpack (owner 2026-12-06): a small round tank on the lower back, a nozzle, and a flame while it fires.
    val packTop = at(neck, -0.36, -0.18)
    val packEnd = at(neck, -0.4, -0.66)
    tube(listOf(packTop, packEnd), view.m(0.26), DuelColors.Metal)
    tube(listOf(at(packTop, 0.04, -0.04), at(packEnd, 0.04, 0.06)), view.m(0.08), DuelColors.Metal.shade(1.35f))
    val nozzle = at(packEnd, 0.0, -0.1)
    tube(listOf(at(packEnd, 0.0, -0.02), nozzle), view.m(0.14), DuelColors.Metal.shade(0.6f))
    if (jet && !fallen) {
        val flicker = (0.75 + 0.25 * sin(timeS * 47.0)).toFloat()
        val tip = nozzle + up.scaled(-view.m(1.05) * flicker)
        val flame = Path().apply {
            moveTo(nozzle.x - view.m(0.14), nozzle.y)
            quadraticTo(tip.x - view.m(0.08), (nozzle.y + tip.y) / 2, tip.x, tip.y)
            quadraticTo(tip.x + view.m(0.1), (nozzle.y + tip.y) / 2, nozzle.x + view.m(0.14), nozzle.y)
            close()
        }
        drawPath(flame, Brush.verticalGradient(listOf(Color(0xFFFFF3B0), Color(0xFFFF9F1C), Color(0x00FF5A1F)), startY = nozzle.y, endY = tip.y))
        drawCircle(Color(0xCCFFF3B0), view.m(0.09), nozzle)
    }

    // The quiver on the back, its arrows showing.
    val quiverTop = at(neck, -0.3, 0.08)
    val quiverEnd = at(neck, -0.12, -0.62)
    for ((n, c) in listOf(-0.07 to DuelColors.Fletch, 0.0 to DuelColors.Feather, 0.07 to DuelColors.Fletch)) {
        line(listOf(quiverTop, at(quiverTop, n - 0.06, 0.26)), view.m(0.06), c)
    }
    tube(listOf(quiverTop, quiverEnd), view.m(0.2), DuelColors.Leather)

    // The far arm, behind the body.
    val shoulder = at(neck, 0.0, -0.1)
    tube(listOf(shoulder, p(ArcherBody.BACK_ELBOW), p(ArcherBody.BACK_HAND)), view.m(0.18), far)

    // The body: a rounded suit, shaded across.
    val body = Path().apply {
        val shL = at(neck, -0.27, -0.06)
        val shR = at(neck, 0.27, -0.06)
        val hipR = at(hip, 0.3, -0.06)
        val hipL = at(hip, -0.3, -0.06)
        moveTo(shL.x, shL.y)
        val topC = at(neck, 0.0, 0.1)
        quadraticTo(topC.x, topC.y, shR.x, shR.y)
        val rc = at(hip, 0.36, 0.42)
        quadraticTo(rc.x, rc.y, hipR.x, hipR.y)
        val bottom = at(hip, 0.0, -0.2)
        quadraticTo(bottom.x, bottom.y, hipL.x, hipL.y)
        val lc = at(hip, -0.36, 0.42)
        quadraticTo(lc.x, lc.y, shL.x, shL.y)
        close()
    }
    val bodyW = view.m(0.6)
    drawPath(
        body,
        Brush.linearGradient(
            0f to color.shade(1.3f), 0.45f to color, 1f to color.shade(0.55f),
            start = Offset(neck.x - bodyW, neck.y - bodyW * 0.4f), end = Offset(hip.x + bodyW, hip.y + bodyW * 0.3f),
        ),
    )
    drawPath(body, color.shade(0.5f).copy(alpha = 0.6f), style = Stroke(view.m(0.025)))
    // A belt.
    line(listOf(at(hip, -0.3, 0.12), at(hip, 0.3, 0.12)), view.m(0.07), color.shade(0.5f))
    // The strap of the quiver across the chest.
    line(listOf(at(neck, -0.18, -0.02), at(hip, 0.2, 0.2)), view.m(0.045), DuelColors.Leather.shade(0.85f))

    // The head: a big shaded ball.
    val r = view.m(0.4)
    ball(head, r, color)
    // A warm rim of sunset light on one side.
    drawArc(
        Color(0xFFFFB46A).copy(alpha = 0.45f), startAngle = -50f, sweepAngle = 100f, useCenter = false,
        topLeft = Offset(head.x - r + view.m(0.02), head.y - r), size = Size(2 * r - view.m(0.04), 2 * r),
        style = Stroke(view.m(0.035), cap = StrokeCap.Round),
    )

    val hurt = !fallen && flinch > 0.22
    val ink = Color(0xFF1B1424)
    if (fallen) {
        // Knocked out: crossed eyes and a wobbly mouth.
        for (eye in listOf(at(head, 0.05, 0.02), at(head, 0.22, 0.03))) {
            val s = view.m(0.055)
            drawLine(ink, Offset(eye.x - s, eye.y - s), Offset(eye.x + s, eye.y + s), strokeWidth = view.m(0.035), cap = StrokeCap.Round)
            drawLine(ink, Offset(eye.x - s, eye.y + s), Offset(eye.x + s, eye.y - s), strokeWidth = view.m(0.035), cap = StrokeCap.Round)
        }
        val m = Path().apply {
            val a = at(head, 0.06, -0.18)
            moveTo(a.x, a.y)
            for (q in 1..4) {
                val b = at(head, 0.06 + q * 0.045, -0.18 + if (q % 2 == 0) 0.0 else 0.03)
                lineTo(b.x, b.y)
            }
        }
        drawPath(m, ink, style = Stroke(view.m(0.03), cap = StrokeCap.Round, join = StrokeJoin.Round))
    } else {
        // Big glossy eyes that blink now and then, or squeeze shut when struck.
        val blink = frac(timeS / 3.7 + if (lookX > 0) 0.0 else 0.5) < 0.035
        for ((eye, sz) in listOf(at(head, 0.03, 0.03) to 0.88f, at(head, 0.22, 0.04) to 1f)) {
            val ew = view.m(0.085) * sz
            val eh = view.m(0.11) * sz
            if (hurt) {
                val d = lookX * ew * 0.9f
                drawLine(ink, Offset(eye.x - d, eye.y - eh * 0.6f), Offset(eye.x + d, eye.y), strokeWidth = view.m(0.035), cap = StrokeCap.Round)
                drawLine(ink, Offset(eye.x + d, eye.y), Offset(eye.x - d, eye.y + eh * 0.6f), strokeWidth = view.m(0.035), cap = StrokeCap.Round)
            } else if (blink) {
                drawLine(ink, Offset(eye.x - ew, eye.y), Offset(eye.x + ew, eye.y), strokeWidth = view.m(0.035), cap = StrokeCap.Round)
            } else {
                drawOval(Brush.verticalGradient(listOf(Color.White, Color(0xFFD9DEE8)), startY = eye.y - eh, endY = eye.y + eh), topLeft = Offset(eye.x - ew, eye.y - eh), size = Size(2 * ew, 2 * eh))
                val iris = Offset(eye.x + lookX * ew * 0.3f, eye.y + eh * 0.12f)
                drawCircle(Color(0xFF3A2416), ew * 0.72f, iris)
                drawCircle(ink, ew * 0.45f, iris)
                drawCircle(Color.White, ew * 0.24f, Offset(iris.x - ew * 0.25f, iris.y - eh * 0.32f))
                drawCircle(Color.White.copy(alpha = 0.7f), ew * 0.11f, Offset(iris.x + ew * 0.22f, iris.y + eh * 0.2f))
            }
            // Eyebrows: calm, frowning while aiming, raised when struck.
            val (inner, outer) = when {
                hurt -> 0.15 to 0.1
                drawing -> 0.09 to 0.15
                else -> 0.14 to 0.13
            }
            drawLine(color.shade(0.4f), at(eye, -0.06, outer), at(eye, 0.06, inner), strokeWidth = view.m(0.04) * sz, cap = StrokeCap.Round)
        }
        drawCircle(Color(0xFFFF8A9A).copy(alpha = 0.35f), view.m(0.07), at(head, 0.18, -0.13))
        val mc = at(head, 0.16, -0.19)
        when {
            hurt -> drawOval(Color(0xFF4A1525), topLeft = Offset(mc.x - view.m(0.045), mc.y - view.m(0.055)), size = Size(view.m(0.09), view.m(0.11)))
            drawing -> drawLine(ink, at(mc, -0.06, 0.0), at(mc, 0.06, 0.012), strokeWidth = view.m(0.03), cap = StrokeCap.Round)
            else -> {
                // A happy open smile.
                drawArc(
                    Color(0xFF4A1525), startAngle = 0f, sweepAngle = 180f, useCenter = true,
                    topLeft = Offset(mc.x - view.m(0.08), mc.y - view.m(0.06)), size = Size(view.m(0.16), view.m(0.12)),
                )
                drawArc(
                    Color(0xFFFF7A8A), startAngle = 40f, sweepAngle = 100f, useCenter = true,
                    topLeft = Offset(mc.x - view.m(0.05), mc.y - view.m(0.01)), size = Size(view.m(0.1), view.m(0.06)),
                )
            }
        }
    }

    // The bow arm, the bow, the arrow on the string, and the hands.
    tube(listOf(shoulder, p(ArcherBody.BOW_ELBOW), p(ArcherBody.BOW_HAND)), view.m(0.18), color)
    val hand = pose[ArcherBody.BOW_HAND]
    val len = sqrt(aim.x * aim.x + aim.y * aim.y).coerceAtLeast(1e-6)
    val u = if (fallen) Vec(0.0, 1.0) else Vec(aim.x / len, aim.y / len)
    val n = Vec(-u.y, u.x)
    val tip1 = Vec(hand.x + n.x * 0.6 - u.x * 0.18, hand.y + n.y * 0.6 - u.y * 0.18)
    val tip2 = Vec(hand.x - n.x * 0.6 - u.x * 0.18, hand.y - n.y * 0.6 - u.y * 0.18)
    val bend = Vec(hand.x + u.x * 0.3, hand.y + u.y * 0.3)
    // Recurved tips curl away from the archer.
    val curl1 = Vec(tip1.x + u.x * 0.1 + n.x * 0.04, tip1.y + u.y * 0.1 + n.y * 0.04)
    val curl2 = Vec(tip2.x + u.x * 0.1 - n.x * 0.04, tip2.y + u.y * 0.1 - n.y * 0.04)
    val bow = Path().apply {
        moveTo(view.x(curl1.x), view.y(curl1.y))
        lineTo(view.x(tip1.x), view.y(tip1.y))
        quadraticTo(view.x(bend.x), view.y(bend.y), view.x(tip2.x), view.y(tip2.y))
        lineTo(view.x(curl2.x), view.y(curl2.y))
    }
    val stringTo = if (drawing && !fallen) pose[ArcherBody.BACK_HAND] else Vec((tip1.x + tip2.x) / 2, (tip1.y + tip2.y) / 2)
    drawLine(Color(0xFFEDE3CC), view.at(tip1), view.at(stringTo), strokeWidth = view.m(0.022))
    drawLine(Color(0xFFEDE3CC), view.at(stringTo), view.at(tip2), strokeWidth = view.m(0.022))
    drawPath(bow, Color(0xFF3E2414), style = Stroke(view.m(0.11), cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(bow, Color(0xFF8B5530), style = Stroke(view.m(0.075), cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(bow, Color(0xFFC88A55), style = Stroke(view.m(0.025), cap = StrokeCap.Round, join = StrokeJoin.Round))
    if (drawing && !fallen && nocked != null && nocked != ArrowKind.AXE && nocked != ArrowKind.BOMB) {
        val back = pose[ArcherBody.BACK_HAND]
        drawArrow(view, Vec(back.x + u.x * 0.9, back.y + u.y * 0.9), u, nocked)
    }
    ball(p(ArcherBody.BACK_HAND), view.m(0.085), far)
    ball(p(ArcherBody.BOW_HAND), view.m(0.09), color)

    // Ice: a clear block around the whole body, with a shine.
    if (frozen) {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (v in pose) {
            val q = view.at(v)
            minX = min(minX, q.x); maxX = max(maxX, q.x); minY = min(minY, q.y); maxY = max(maxY, q.y)
        }
        val pad = view.m(0.5)
        val tl = Offset(minX - pad, minY - pad)
        val sz = Size(maxX - minX + 2 * pad, maxY - minY + 2 * pad)
        drawRoundRect(Color(0x6694E8FF), topLeft = tl, size = sz, cornerRadius = CornerRadius(view.m(0.25)))
        drawRoundRect(Color(0xDDE6FBFF), topLeft = tl, size = sz, cornerRadius = CornerRadius(view.m(0.25)), style = Stroke(view.m(0.05)))
        drawLine(Color.White.copy(alpha = 0.8f), Offset(tl.x + sz.width * 0.18f, tl.y + sz.height * 0.12f), Offset(tl.x + sz.width * 0.08f, tl.y + sz.height * 0.32f), strokeWidth = view.m(0.06), cap = StrokeCap.Round)
        sparkle(Offset(tl.x + sz.width * 0.85f, tl.y + sz.height * 0.15f), view.m(0.16), Color.White)
    }
}

// ---------------------------------------------------------------------------------------------------------------
// Arrows and effects
// ---------------------------------------------------------------------------------------------------------------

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
            if (since < 0.9) drawBurst(view, flight.points.last(), since / 0.9)
            continue
        }
        val (p, heading) = if (landed) restingPoint(flight) else flight.at(t) to flight.headingAt(t)
        if (!landed) drawTrail(view, arrow, t)
        // 30 % bigger than at first (owner 2026-12-10), grown back from the tip.
        scale(1.3f, view.at(p)) { drawArrow(view, p, heading, arrow.kind, spin = t) }
    }
}

private fun DrawScope.drawTrail(view: DuelView, arrow: LiveArrow, t: Double) {
    val i = (t / Arrow.DT).toInt().coerceIn(0, arrow.flight.points.size - 1)
    val color = DuelColors.of(arrow.kind)
    when (arrow.kind) {
        ArrowKind.LIGHTNING -> {
            // A jagged bolt behind it, with a bright core.
            val path = Path()
            var first = true
            for (k in 0..24 step 3) {
                val p = arrow.flight.points[(i - k).coerceAtLeast(0)]
                val jitter = if (k == 0) 0.0 else 0.18 * sin(k * 2.7 + t * 40)
                if (first) path.moveTo(view.x(p.x), view.y(p.y + jitter)) else path.lineTo(view.x(p.x), view.y(p.y + jitter))
                first = false
            }
            drawPath(path, color.copy(alpha = 0.5f), style = Stroke(view.m(0.16), cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, Color.White, style = Stroke(view.m(0.05), cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
        ArrowKind.AXE -> Unit
        ArrowKind.NORMAL -> {
            // A faint swoosh.
            for (k in 1..5) {
                val p = arrow.flight.points[(i - k * 3).coerceAtLeast(0)]
                drawCircle(Color.White.copy(alpha = 0.22f * (1f - k / 6f)), view.m(0.04), view.at(p))
            }
        }
        else -> for (k in 1..12) {
            val p = arrow.flight.points[(i - k * 2).coerceAtLeast(0)]
            val fade = 1f - k / 13f
            val glow = when {
                arrow.kind == ArrowKind.FIRE && k % 2 == 0 -> Color(0xFFFFD34D)
                arrow.kind == ArrowKind.ICE && k % 3 == 0 -> Color.White
                else -> color
            }
            drawCircle(glow.copy(alpha = 0.6f * fade), radius = view.m(0.06 + 0.12 * fade), center = view.at(p))
        }
    }
}

/** One arrow with its tip at [tip], flying along [heading]. */
fun DrawScope.drawArrow(view: DuelView, tip: Vec, heading: Vec, kind: ArrowKind, spin: Double = 0.0) {
    val len = sqrt(heading.x * heading.x + heading.y * heading.y)
    val u = if (len < 1e-9) Vec(1.0, 0.0) else Vec(heading.x / len, heading.y / len)
    val n = Vec(-u.y, u.x)
    val color = DuelColors.of(kind)
    val o = view.m(0.025)
    when (kind) {
        ArrowKind.AXE -> {
            // A spinning throwing axe.
            val a = spin * 14.0
            val d = Vec(cos(a), sin(a))
            val e = Vec(-d.y, d.x)
            val end = Vec(tip.x + d.x * 0.4, tip.y + d.y * 0.4)
            val start = view.at(Vec(tip.x - d.x * 0.4, tip.y - d.y * 0.4))
            drawLine(DuelColors.Outline, start, view.at(end), strokeWidth = view.m(0.08) + 2 * o, cap = StrokeCap.Round)
            drawLine(DuelColors.Leather, start, view.at(end), strokeWidth = view.m(0.08), cap = StrokeCap.Round)
            val blade = Path().apply {
                moveTo(view.x(end.x), view.y(end.y))
                lineTo(view.x(end.x + e.x * 0.34 - d.x * 0.1), view.y(end.y + e.y * 0.34 - d.y * 0.1))
                quadraticTo(view.x(end.x + e.x * 0.44 - d.x * 0.26), view.y(end.y + e.y * 0.44 - d.y * 0.26), view.x(end.x + e.x * 0.3 - d.x * 0.4), view.y(end.y + e.y * 0.3 - d.y * 0.4))
                lineTo(view.x(end.x - d.x * 0.22), view.y(end.y - d.y * 0.22))
                close()
            }
            drawPath(blade, DuelColors.Steel)
            drawPath(blade, DuelColors.Outline, style = Stroke(o * 1.4f, join = StrokeJoin.Round))
            drawLine(Color.White, view.at(Vec(end.x + e.x * 0.36 - d.x * 0.12, end.y + e.y * 0.36 - d.y * 0.12)), view.at(Vec(end.x + e.x * 0.34 - d.x * 0.32, end.y + e.y * 0.34 - d.y * 0.32)), strokeWidth = o, cap = StrokeCap.Round)
        }
        ArrowKind.BOMB -> {
            // A round cartoon bomb with a fizzing fuse.
            drawCircle(DuelColors.Outline, radius = view.m(0.24) + o, center = view.at(tip))
            drawCircle(Color(0xFF34344A), radius = view.m(0.24), center = view.at(tip))
            drawCircle(Color.White.copy(alpha = 0.45f), radius = view.m(0.07), center = view.at(Vec(tip.x - 0.08, tip.y + 0.09)))
            val neck = Vec(tip.x - u.x * 0.22, tip.y - u.y * 0.22)
            drawLine(DuelColors.Outline, view.at(tip), view.at(neck), strokeWidth = view.m(0.12))
            val fuse = Vec(neck.x - u.x * 0.14 + n.x * 0.06, neck.y - u.y * 0.14 + n.y * 0.06)
            drawLine(DuelColors.Leather, view.at(neck), view.at(fuse), strokeWidth = view.m(0.04), cap = StrokeCap.Round)
            val flicker = (0.6 + 0.4 * sin(spin * 50)).toFloat()
            sparkle(view.at(fuse), view.m(0.16 + 0.06 * flicker), Color(0xFFFFE066).copy(alpha = flicker))
        }
        else -> {
            val tail = Vec(tip.x - u.x * 0.85, tip.y - u.y * 0.85)
            if (kind != ArrowKind.NORMAL) drawCircle(color.copy(alpha = 0.35f), radius = view.m(0.24), center = view.at(tip))
            drawLine(DuelColors.Outline, view.at(tip), view.at(tail), strokeWidth = view.m(0.05) + 2 * o, cap = StrokeCap.Round)
            drawLine(DuelColors.Shaft, view.at(tip), view.at(tail), strokeWidth = view.m(0.05), cap = StrokeCap.Round)
            val head = Path().apply {
                moveTo(view.x(tip.x + u.x * 0.14), view.y(tip.y + u.y * 0.14))
                lineTo(view.x(tip.x - u.x * 0.1 + n.x * 0.1), view.y(tip.y - u.y * 0.1 + n.y * 0.1))
                lineTo(view.x(tip.x - u.x * 0.04), view.y(tip.y - u.y * 0.04))
                lineTo(view.x(tip.x - u.x * 0.1 - n.x * 0.1), view.y(tip.y - u.y * 0.1 - n.y * 0.1))
                close()
            }
            drawPath(head, if (kind == ArrowKind.NORMAL) DuelColors.Steel else color)
            drawPath(head, DuelColors.Outline, style = Stroke(o, join = StrokeJoin.Round))
            // Feathers in the arrow's colour.
            val fletch = if (kind == ArrowKind.NORMAL) DuelColors.Fletch else color
            for (s in listOf(1.0, -1.0)) {
                val f = Path().apply {
                    moveTo(view.x(tail.x + u.x * 0.26), view.y(tail.y + u.y * 0.26))
                    lineTo(view.x(tail.x + u.x * 0.04 + n.x * 0.12 * s), view.y(tail.y + u.y * 0.04 + n.y * 0.12 * s))
                    lineTo(view.x(tail.x - u.x * 0.02 + n.x * 0.1 * s), view.y(tail.y - u.y * 0.02 + n.y * 0.1 * s))
                    lineTo(view.x(tail.x), view.y(tail.y))
                    close()
                }
                drawPath(f, fletch)
                drawPath(f, DuelColors.Outline, style = Stroke(o * 0.8f, join = StrokeJoin.Round))
            }
        }
    }
}

/** A bomb's burst, [progress] 0..1: a puffy fireball turning to smoke. */
fun DrawScope.drawBurst(view: DuelView, at: Vec, progress: Double) {
    val p = progress.toFloat().coerceIn(0f, 1f)
    val c = view.at(at)
    val r = view.m(Arrow.BLAST_RADIUS)
    if (p < 0.25f) drawCircle(Color.White.copy(alpha = 1f - p * 4f), r * (0.4f + p * 2f), c)
    for (k in 0 until 9) {
        val a = k * 2 * PI.toFloat() / 9f + 0.3f
        val d = r * (0.2f + 0.55f * p)
        val puff = Offset(c.x + d * cos(a), c.y + d * sin(a) - r * 0.3f * p)
        val smoke = p > 0.45f
        val tint = when {
            smoke -> Color(0xFF8C8399).copy(alpha = (1f - p) * 1.4f)
            k % 2 == 0 -> Color(0xFFFFD34D)
            else -> Color(0xFFFF7A2B)
        }
        drawCircle(tint.copy(alpha = tint.alpha.coerceIn(0f, 1f)), r * (0.32f + 0.2f * (k % 3) / 2f) * (1f - 0.35f * p), puff)
    }
    if (p < 0.6f) drawCircle(Color(0xFFFFF3B0).copy(alpha = 1f - p / 0.6f), r * 0.35f, c)
    for (k in 0 until 5) {
        val a = k * 2 * PI.toFloat() / 5f
        star(Offset(c.x + r * (0.5f + p) * cos(a), c.y + r * (0.5f + p) * sin(a)), view.m(0.18) * (1f - p), p * 6f, DuelColors.Gold.copy(alpha = 1f - p))
    }
}

/**
 * Stars where an arrow struck, the damage rising from it, and fire or ice lingering. With [effects] false (the 3D view,
 * which draws its own sparks) only the damage.
 */
fun DrawScope.drawHit(view: DuelView, hit: HitMark, nowMs: Long, text: TextMeasurer, headshot: String, effects: Boolean = true) {
    val t = (nowMs - hit.atMs) / 1000.0
    val color = DuelColors.of(hit.kind)
    val at = view.at(hit.at)
    if (!effects) {
        // Only the damage, below.
    } else if (t < 0.5 && hit.part != HitPart.MISS) {
        val p = (t / 0.5).toFloat()
        drawCircle(Color.White.copy(alpha = (1f - p) * 0.8f), radius = view.m(0.25 + 0.5 * p), center = at, style = Stroke(view.m(0.1) * (1f - p)))
        for (k in 0 until 6) {
            val a = k * PI.toFloat() / 3f + 0.4f
            val d = view.m(0.25 + 0.8 * p)
            star(Offset(at.x + d * cos(a), at.y + d * sin(a) - view.m(0.3) * p), view.m(0.14) * (1f - p * 0.6f), p * 5f, (if (k % 2 == 0) DuelColors.Gold else color).copy(alpha = 1f - p))
        }
    } else if (t < 0.35) {
        val p = (t / 0.35).toFloat()
        drawCircle(color.copy(alpha = 1f - p), radius = view.m(0.2 + 0.5 * p), center = at, style = Stroke(view.m(0.06)))
    }
    if (effects && hit.kind == ArrowKind.FIRE) {
        for (k in 0 until 6) {
            val rise = ((t * 1.6 + k * 0.17) % 1.0)
            val x = hit.at.x + 0.12 * sin(k * 1.9 + t * 9)
            val alpha = ((1 - rise) * (1 - t / 2.5)).toFloat().coerceIn(0f, 1f)
            drawCircle((if (k % 2 == 0) Color(0xFFFF7A1A) else Color(0xFFFFD34D)).copy(alpha = alpha), radius = view.m(0.13 * (1 - rise) + 0.03), center = view.at(Vec(x, hit.at.y + rise * 0.8)))
        }
    }
    if (effects && hit.kind == ArrowKind.ICE && t < 2.0) {
        val a = (1 - t / 2.0).toFloat()
        for (k in 0 until 4) sparkle(view.at(Vec(hit.at.x + 0.3 * sin(k * 2.1 + t), hit.at.y + 0.25 * cos(k * 1.7 + t * 1.3))), view.m(0.12), Color.White.copy(alpha = a))
    }
    if (t < 1.4 && hit.part != HitPart.MISS) {
        val damage = hit.kind.damage(hit.part)
        val pop = if (t < 0.15) (0.6 + t / 0.15 * 0.6).toFloat() else if (t < 0.3) (1.2 - (t - 0.15) / 0.15 * 0.2).toFloat() else 1f
        val rise = view.m(0.6 + t * 0.9)
        val alpha = (1 - t / 1.4).toFloat().coerceIn(0f, 1f)
        val label = if (hit.part == HitPart.HEAD) "$headshot  −$damage" else "−$damage"
        val fill = if (hit.part == HitPart.HEAD) DuelColors.Gold else Color.White
        val style = TextStyle(fontSize = (19 * pop).sp, fontWeight = FontWeight.Black)
        val shadow = text.measure(label, style.copy(color = DuelColors.Outline.copy(alpha = alpha)))
        val layout = text.measure(label, style.copy(color = fill.copy(alpha = alpha)))
        val topLeft = Offset(at.x - layout.size.width / 2f, at.y - rise - layout.size.height)
        for ((dx, dy) in listOf(-2f to 0f, 2f to 0f, 0f to -2f, 0f to 3f)) drawText(shadow, topLeft = Offset(topLeft.x + dx, topLeft.y + dy))
        drawText(layout, topLeft = topLeft)
    }
}

/** A heart at [c], [r] pixels across half its width. */
private fun DrawScope.heart(c: Offset, r: Float, color: Color, outline: Float) {
    val p = Path().apply {
        moveTo(c.x, c.y + r * 0.9f)
        cubicTo(c.x - r * 1.4f, c.y - r * 0.1f, c.x - r * 0.8f, c.y - r * 1.25f, c.x, c.y - r * 0.45f)
        cubicTo(c.x + r * 0.8f, c.y - r * 1.25f, c.x + r * 1.4f, c.y - r * 0.1f, c.x, c.y + r * 0.9f)
        close()
    }
    drawPath(p, DuelColors.Outline.copy(alpha = color.alpha), style = Stroke(outline, join = StrokeJoin.Round))
    drawPath(p, color)
    drawCircle(Color.White.copy(alpha = 0.6f * color.alpha), r * 0.22f, Offset(c.x - r * 0.45f, c.y - r * 0.45f))
}

/** A life lost [sinceMs] ago by the archer standing at [feet]: a heart pops up and breaks, with the label rising. */
fun DrawScope.drawLifeLost(view: DuelView, feet: Vec, sinceMs: Long, text: TextMeasurer, label: String) {
    val t = sinceMs / 1000f
    val alpha = (1f - ((t - 1.2f) / 1f)).coerceIn(0f, 1f)
    val pop = if (t < 0.2f) 0.5f + t / 0.2f * 0.7f else if (t < 0.35f) 1.2f - (t - 0.2f) / 0.15f * 0.2f else 1f
    val c = view.at(Vec(feet.x, feet.y + 3.2 + 0.5 * t))
    val r = view.m(0.42) * pop
    val red = Color(0xFFFF4D6D).copy(alpha = alpha)
    if (t < 0.6f) {
        heart(c, r, red, view.m(0.06))
    } else {
        // Broken in two halves drifting apart.
        val apart = view.m(0.25) * (t - 0.6f) * 2f
        for (s in listOf(-1f, 1f)) {
            val half = Offset(c.x + s * apart, c.y + apart * 0.5f)
            clipRect(left = if (s < 0) 0f else half.x, right = if (s < 0) half.x else size.width) {
                heart(half, r, red, view.m(0.06))
            }
        }
    }
    val style = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Black)
    val shadow = text.measure(label, style.copy(color = DuelColors.Outline.copy(alpha = alpha)))
    val layout = text.measure(label, style.copy(color = Color.White.copy(alpha = alpha)))
    val topLeft = Offset(c.x - layout.size.width / 2f, c.y - r * 1.4f - layout.size.height)
    for ((dx, dy) in listOf(-2f to 0f, 2f to 0f, 0f to -2f, 0f to 3f)) drawText(shadow, topLeft = Offset(topLeft.x + dx, topLeft.y + dy))
    drawText(layout, topLeft = topLeft)
}

/** The dotted start of the flight while aiming, and how far the string is drawn. */
fun DrawScope.drawAim(view: DuelView, preview: Flight?, start: Offset, finger: Offset, power: Float, color: Color) {
    drawLine(Color.White.copy(alpha = 0.3f), start, finger, strokeWidth = 3f, cap = StrokeCap.Round)
    drawCircle(Color.White.copy(alpha = 0.4f), radius = 10f, center = start)
    drawCircle(color.copy(alpha = 0.5f + 0.5f * power), radius = 8f + 10f * power, center = finger, style = Stroke(4f))
    val points = preview?.points ?: return
    var i = 0
    while (i < points.size) {
        val alpha = 1f - i / points.size.toFloat()
        val c = view.at(points[i])
        // A dark edge, so the dots show against a bright sky too.
        drawCircle(DuelColors.Outline.copy(alpha = 0.6f * alpha), radius = view.m(0.1), center = c)
        drawCircle(Color(0xFFFFF8DC).copy(alpha = 0.95f * alpha), radius = view.m(0.065), center = c)
        i += 4
    }
}

/** A ring above the archer's head showing the reload (or the ice) wearing off; [left] 1..0. */
fun DrawScope.drawReload(view: DuelView, head: Vec, left: Float, color: Color) {
    if (left <= 0f) return
    val c = view.at(Vec(head.x, head.y + 0.95))
    val r = view.m(0.18)
    drawCircle(DuelColors.Outline.copy(alpha = 0.55f), radius = r, center = c, style = Stroke(view.m(0.1)))
    drawArc(
        color,
        startAngle = -90f,
        sweepAngle = 360f * left,
        useCenter = false,
        topLeft = Offset(c.x - r, c.y - r),
        size = Size(2 * r, 2 * r),
        style = Stroke(view.m(0.07), cap = StrokeCap.Round),
    )
}
