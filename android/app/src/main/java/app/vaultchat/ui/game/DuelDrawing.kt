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
import androidx.compose.ui.graphics.drawscope.clipRect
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
    val SkyTop = Color(0xFF2B3A8F)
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
    val Me = Color(0xFF3BA7FF)
    val Peer = Color(0xFFFF5A7A)
    val Skin = Color(0xFFFFD4B0)
    val SkinShade = Color(0xFFF0B08A)
    val Hair = Color(0xFF6B3A1E)
    val Pants = Color(0xFF41385C)
    val Boot = Color(0xFF6E4024)
    val Leather = Color(0xFF8A5A2B)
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

// ---------------------------------------------------------------------------------------------------------------
// The valley
// ---------------------------------------------------------------------------------------------------------------

/** Distant peaks: (where across 0..1, height in metres, half-width across). */
private val PEAKS = listOf(
    Triple(0.07, 7.6, 0.13), Triple(0.22, 9.6, 0.15), Triple(0.37, 7.2, 0.12),
    Triple(0.54, 10.4, 0.16), Triple(0.72, 8.0, 0.13), Triple(0.9, 9.2, 0.15),
)
private fun mountainH(fx: Double) = PEAKS.maxOf { (c, h, hw) -> h * (1 - abs(fx - c) / hw) }.coerceAtLeast(4.0)
private fun midHillH(fx: Double) = 3.3 + 1.2 * sin(fx * 7.0 + 0.6) + 0.5 * sin(fx * 17.0)
private fun nearHillH(fx: Double) = 1.7 + 0.8 * sin(fx * 11.0 + 2.0) + 0.35 * sin(fx * 23.0)

/** A line of hills from the height function [h] (metres over the field's width), closed down to the ground. */
private fun DrawScope.hills(view: DuelView, h: (Double) -> Double, steps: Int = 64): Pair<Path, Path> {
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

/** A puffy cloud centred at [c], [s] pixels per unit. */
private fun DrawScope.cloud(c: Offset, s: Float, alpha: Float) {
    val puffs = listOf(
        Triple(-1.1f, 0.0f, 0.6f), Triple(-0.45f, -0.35f, 0.8f), Triple(0.35f, -0.45f, 0.85f),
        Triple(1.05f, -0.1f, 0.6f), Triple(0.0f, 0.1f, 0.72f),
    )
    for ((dx, dy, r) in puffs) drawCircle(Color(0xFFEBB7CE).copy(alpha = 0.9f * alpha), r * s, Offset(c.x + dx * s, c.y + dy * s + 0.16f * s))
    for ((dx, dy, r) in puffs) drawCircle(Color(0xFFFFFBF7).copy(alpha = 0.95f * alpha), r * s, Offset(c.x + dx * s, c.y + dy * s))
}

/** A round storybook tree standing at [base], [s] pixels tall. */
private fun DrawScope.tree(base: Offset, s: Float, dark: Color, light: Color) {
    drawLine(DuelColors.Trunk, base, Offset(base.x, base.y - s * 0.45f), strokeWidth = s * 0.14f, cap = StrokeCap.Round)
    val c = Offset(base.x, base.y - s * 0.7f)
    drawCircle(dark, s * 0.36f, Offset(c.x - s * 0.2f, c.y + s * 0.06f))
    drawCircle(dark, s * 0.36f, Offset(c.x + s * 0.2f, c.y + s * 0.06f))
    drawCircle(dark, s * 0.4f, Offset(c.x, c.y - s * 0.16f))
    drawCircle(light, s * 0.2f, Offset(c.x + s * 0.1f, c.y - s * 0.3f))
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

fun DrawScope.drawScenery(view: DuelView, field: Field, timeS: Double) {
    val w = size.width
    val g = view.groundY
    val t = timeS.toFloat()

    // Sky: deep blue fading to a golden horizon.
    drawRect(Brush.verticalGradient(0f to DuelColors.SkyTop, 0.42f to DuelColors.SkyMid, 0.72f to DuelColors.SkyLow, 0.84f to DuelColors.Horizon))
    // The first stars, high up.
    for (i in 0 until 22) {
        val sx = (frac(i * 0.618 + 0.13) * w).toFloat()
        val sy = (frac(i * 0.371 + 0.05) * g * 0.32).toFloat()
        val tw = (0.35 + 0.35 * sin(t * 2.2 + i * 1.7)).toFloat()
        drawCircle(Color.White.copy(alpha = tw), view.m(0.04 + 0.03 * (i % 3)), Offset(sx, sy))
    }

    // The sun, with a wide glow and slow rays.
    val sun = Offset(w * 0.7f, g - view.m(10.6))
    drawCircle(Brush.radialGradient(listOf(DuelColors.Sun.copy(alpha = 0.6f), Color.Transparent), center = sun, radius = view.m(7.5)), view.m(7.5), sun)
    for (k in 0 until 10) {
        val a = t * 0.05f + k * (2 * PI.toFloat() / 10f)
        val r = view.m(9.0)
        val ray = Path().apply {
            moveTo(sun.x, sun.y)
            lineTo(sun.x + r * cos(a - 0.07f), sun.y + r * sin(a - 0.07f))
            lineTo(sun.x + r * cos(a + 0.07f), sun.y + r * sin(a + 0.07f))
            close()
        }
        drawPath(ray, Brush.radialGradient(listOf(DuelColors.SunCore.copy(alpha = 0.16f), Color.Transparent), center = sun, radius = r))
    }
    drawCircle(DuelColors.Sun, view.m(1.7), sun)
    drawCircle(DuelColors.SunCore, view.m(1.3), sun)

    // Clouds drifting across.
    val clouds = listOf(
        doubleArrayOf(0.08, 11.0, 1.3, 0.30), doubleArrayOf(0.42, 13.2, 1.0, 0.22), doubleArrayOf(0.66, 9.6, 1.5, 0.36),
        doubleArrayOf(0.9, 12.4, 1.1, 0.26), doubleArrayOf(0.25, 7.9, 0.8, 0.42),
    )
    for ((index, c) in clouds.withIndex()) {
        val s = view.m(c[2])
        val span = w + 6 * s
        val cx = ((c[0] * w + timeS * view.m(c[3])) % span).toFloat() - 3 * s
        cloud(Offset(cx, g - view.m(c[1])), s, if (index == 4) 0.8f else 1f)
    }

    // Misty mountains with sunlit ridges.
    val (mountains, mountainRidge) = hills(view, ::mountainH, steps = 240)
    drawPath(mountains, Brush.verticalGradient(listOf(DuelColors.Mountain, DuelColors.MountainHaze), startY = g - view.m(10.4), endY = g))
    drawPath(mountainRidge, Color(0xFFFFD9B8).copy(alpha = 0.4f), style = Stroke(view.m(0.08), cap = StrokeCap.Round, join = StrokeJoin.Round))
    // Snow on each peak, following its slopes.
    for ((c, h, hw) in PEAKS) {
        if (mountainH(c) > h + 0.01) continue
        val cap = 0.2
        val snow = Path().apply {
            moveTo((c * w).toFloat(), g - view.m(h))
            lineTo(((c + hw * cap) * w).toFloat(), g - view.m(h * (1 - cap)))
            lineTo(((c + hw * cap * 0.4) * w).toFloat(), g - view.m(h * (1 - cap * 0.75)))
            lineTo((c * w).toFloat(), g - view.m(h * (1 - cap * 0.95)))
            lineTo(((c - hw * cap * 0.45) * w).toFloat(), g - view.m(h * (1 - cap * 0.7)))
            lineTo(((c - hw * cap) * w).toFloat(), g - view.m(h * (1 - cap)))
            close()
        }
        drawPath(snow, Color(0xFFF7F2FF))
        // The sunny side of the peak.
        val lit = Path().apply {
            moveTo((c * w).toFloat(), g - view.m(h))
            lineTo(((c + hw * 0.7) * w).toFloat(), g - view.m(h * 0.3))
            lineTo((c * w).toFloat(), g - view.m(h * 0.3))
            close()
        }
        drawPath(lit, Color(0xFFFFE0C8).copy(alpha = 0.18f))
    }

    // Rolling hills, the far ones with small trees.
    val (mid, midRidge) = hills(view, ::midHillH)
    drawPath(mid, Brush.verticalGradient(listOf(DuelColors.HillMidTop, DuelColors.HillMidLow), startY = g - view.m(5.0), endY = g))
    drawPath(midRidge, Color(0xFFD8F2A0).copy(alpha = 0.35f), style = Stroke(view.m(0.07), cap = StrokeCap.Round, join = StrokeJoin.Round))
    for (fx in doubleArrayOf(0.05, 0.12, 0.29, 0.47, 0.58, 0.77, 0.83, 0.96)) {
        tree(Offset((fx * w).toFloat(), g - view.m(midHillH(fx)) + view.m(0.1)), view.m(1.1), Color(0xFF4E9452), Color(0xFF86C66B))
    }
    val (near, nearRidge) = hills(view, ::nearHillH)
    drawPath(near, Brush.verticalGradient(listOf(DuelColors.HillNearTop, DuelColors.HillNearLow), startY = g - view.m(3.0), endY = g))
    drawPath(nearRidge, DuelColors.GrassLight.copy(alpha = 0.4f), style = Stroke(view.m(0.07), cap = StrokeCap.Round, join = StrokeJoin.Round))
    for (fx in doubleArrayOf(0.02, 0.18, 0.36, 0.64, 0.88)) {
        tree(Offset((fx * w).toFloat(), g - view.m(nearHillH(fx)) + view.m(0.15)), view.m(1.9), DuelColors.Leaf, DuelColors.LeafLight)
    }

    // The ground: earth under a scalloped band of grass.
    drawRect(Brush.verticalGradient(listOf(DuelColors.Soil, DuelColors.SoilDeep), startY = g, endY = size.height), topLeft = Offset(0f, g), size = Size(w, size.height - g))
    var sx = view.m(0.4)
    var k = 0
    while (sx < w) {
        drawOval(DuelColors.SoilDeep.copy(alpha = 0.6f), topLeft = Offset(sx, g + view.m(0.7 + 0.5 * (k % 3))), size = Size(view.m(0.3), view.m(0.14)))
        sx += view.m(1.9)
        k++
    }
    drawRect(DuelColors.Grass, topLeft = Offset(0f, g - view.m(0.04)), size = Size(w, view.m(0.32)))
    var gx = 0f
    while (gx < w + view.m(0.3)) {
        drawCircle(DuelColors.Grass, view.m(0.17), Offset(gx, g + view.m(0.28)))
        gx += view.m(0.3)
    }
    drawLine(DuelColors.GrassLight, Offset(0f, g - view.m(0.02)), Offset(w, g - view.m(0.02)), strokeWidth = view.m(0.06))

    // The rocks: rounded boulders with a mossy top.
    for ((index, rock) in field.rocks.withIndex()) {
        val l = min(view.x(rock.left), view.x(rock.right))
        val r = max(view.x(rock.left), view.x(rock.right))
        val top = view.y(rock.top)
        if (top >= g) continue
        val bottom = g + view.m(0.12)
        val corner = CornerRadius(view.m(0.3))
        drawRoundRect(
            Brush.verticalGradient(listOf(DuelColors.Rock, DuelColors.RockDeep), startY = top, endY = bottom),
            topLeft = Offset(l, top), size = Size(r - l, bottom - top), cornerRadius = corner,
        )
        // Shade on the side away from the sun, and a few pebbles.
        drawRoundRect(Color.Black.copy(alpha = 0.16f), topLeft = Offset(l, top), size = Size((r - l) * 0.3f, bottom - top), cornerRadius = corner)
        val h = bottom - top
        for (c in 0 until 3) {
            val px = l + (r - l) * (0.25f + 0.25f * ((index + c * 2) % 3))
            val py = top + h * (0.35f + 0.22f * c)
            if (py > g - view.m(0.25)) continue
            drawOval(DuelColors.RockDeep.copy(alpha = 0.7f), topLeft = Offset(px, py), size = Size(view.m(0.32), view.m(0.16)))
            drawOval(Color.White.copy(alpha = 0.25f), topLeft = Offset(px + view.m(0.05), py), size = Size(view.m(0.14), view.m(0.06)))
        }
        drawRoundRect(DuelColors.Outline, topLeft = Offset(l, top), size = Size(r - l, bottom - top), cornerRadius = corner, style = Stroke(view.m(0.06)))
        // Moss dripping over the edge.
        val mossH = min(view.m(0.24), h * 0.5f)
        drawRoundRect(DuelColors.Moss, topLeft = Offset(l - view.m(0.04), top - view.m(0.04)), size = Size(r - l + view.m(0.08), mossH), cornerRadius = CornerRadius(view.m(0.14)))
        var mx = l + view.m(0.12)
        var j = 0
        while (mx < r - view.m(0.08)) {
            drawCircle(DuelColors.Moss, view.m(if (j % 2 == 0) 0.12 else 0.08), Offset(mx, top + mossH - view.m(0.04)))
            mx += view.m(0.3)
            j++
        }
        drawLine(DuelColors.GrassLight, Offset(l + view.m(0.12), top), Offset(r - view.m(0.12), top), strokeWidth = view.m(0.05), cap = StrokeCap.Round)
    }

    // Grass tufts and flowers swaying in the wind.
    val sway = (field.wind * 0.03 + 0.05 * sin(timeS * 2.0)).toFloat() * (if (view.mirror) -1f else 1f)
    gx = view.m(0.2)
    var i = 0
    while (gx < w) {
        val h = view.m(0.28 + 0.16 * ((i * 37) % 5) / 4.0)
        for ((d, color) in listOf(-0.6f to DuelColors.GrassDark, 0f to DuelColors.Grass, 0.6f to DuelColors.GrassLight)) {
            val base = Offset(gx + d * view.m(0.06), g)
            drawLine(color, base, Offset(base.x + d * h * 0.35f + sway * h * 3f, g - h * (1f - abs(d) * 0.3f)), strokeWidth = view.m(0.05), cap = StrokeCap.Round)
        }
        if (i % 4 == 1) {
            val petal = listOf(Color(0xFFFF8FB8), Color(0xFFFFF27A), Color(0xFFFFFFFF), Color(0xFFB79CFF))[(i / 4) % 4]
            val fc = Offset(gx + view.m(0.25) + sway * h * 2f, g - view.m(0.3))
            drawLine(DuelColors.GrassDark, Offset(gx + view.m(0.25), g), fc, strokeWidth = view.m(0.035))
            for (p in 0 until 5) {
                val a = p * 2 * PI.toFloat() / 5f + t * 0.3f
                drawCircle(petal, view.m(0.06), Offset(fc.x + view.m(0.07) * cos(a), fc.y + view.m(0.07) * sin(a)))
            }
            drawCircle(Color(0xFFFFB627), view.m(0.045), fc)
        }
        gx += view.m(0.62)
        i++
    }

    // Fireflies drifting in the warm air.
    for (f in 0 until 14) {
        val fx = frac(f * 0.618 + 0.1) * w + view.m(0.4 * sin(timeS * 0.5 + f * 2.0))
        val fy = g - view.m(0.8 + 6.0 * frac(f * 0.37 + 0.2) + 0.4 * sin(timeS * 0.7 + f))
        val a = (0.5 + 0.5 * sin(timeS * 3.0 + f * 1.7)).toFloat()
        sparkle(Offset(fx.toFloat(), fy), view.m(0.12 + 0.06 * (f % 2)), Color(0xFFFFF3B0).copy(alpha = a))
    }

    // A soft vignette.
    drawRect(Brush.radialGradient(0.55f to Color.Transparent, 1f to Color(0x55140A30), center = Offset(w / 2f, size.height / 2f), radius = max(w, size.height) * 0.75f))
}

// ---------------------------------------------------------------------------------------------------------------
// The archers
// ---------------------------------------------------------------------------------------------------------------

/** A limb through [points]: an outline, then the colour on top, so the joints join smoothly. */
private fun DrawScope.limb(points: List<Offset>, width: Float, color: Color, outline: Float) {
    for (k in 0 until points.size - 1) drawLine(DuelColors.Outline, points[k], points[k + 1], strokeWidth = width + 2 * outline, cap = StrokeCap.Round)
    for (k in 0 until points.size - 1) drawLine(color, points[k], points[k + 1], strokeWidth = width, cap = StrokeCap.Round)
}

private fun Offset.scaled(k: Float) = Offset(x * k, y * k)
private fun unit(o: Offset): Offset {
    val l = sqrt(o.x * o.x + o.y * o.y)
    return if (l < 1e-4f) Offset(0f, -1f) else Offset(o.x / l, o.y / l)
}

/**
 * One archer, a cartoon character in a feathered cap and a tunic of the player's [color]: [pose] from
 * [ArcherBody.pose]; [aim] is the bow's direction; [frozen] wraps it in ice; [flinch] (0..1) is how hard it was just
 * struck; [nocked] is the arrow on the string while aiming.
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
) {
    val o = view.m(0.035)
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

    // A shadow on the ground beneath the feet.
    if (!fallen) {
        val fx = (p(ArcherBody.FRONT_FOOT).x + p(ArcherBody.BACK_FOOT).x) / 2f
        val fy = max(p(ArcherBody.FRONT_FOOT).y, p(ArcherBody.BACK_FOOT).y)
        drawOval(Color.Black.copy(alpha = 0.22f), topLeft = Offset(fx - view.m(0.55), fy - view.m(0.08)), size = Size(view.m(1.1), view.m(0.18)))
    }

    // Legs (the far one darker), with boots.
    for ((knee, foot, tone) in listOf(Triple(ArcherBody.BACK_KNEE, ArcherBody.BACK_FOOT, 0.8f), Triple(ArcherBody.FRONT_KNEE, ArcherBody.FRONT_FOOT, 1f))) {
        limb(listOf(hip, p(knee), p(foot)), view.m(0.15), DuelColors.Pants.shade(tone), o)
        val f = p(foot)
        val shin = unit(p(knee) - f)
        limb(listOf(f + shin.scaled(view.m(0.2)), f), view.m(0.17), DuelColors.Boot.shade(tone), o)
        limb(listOf(f, f + Offset(lookX * view.m(0.1), 0f)), view.m(0.12), DuelColors.Boot.shade(tone), o)
    }

    // The quiver on the back, three feathers showing.
    val quiverTop = at(neck, -0.3, 0.05)
    val quiverEnd = at(neck, -0.12, -0.65)
    for ((n, c) in listOf(-0.07 to DuelColors.Fletch, 0.0 to DuelColors.Feather, 0.07 to DuelColors.Fletch)) {
        limb(listOf(quiverTop, at(quiverTop, n - 0.08, 0.22)), view.m(0.06), c, o * 0.7f)
    }
    limb(listOf(quiverTop, quiverEnd), view.m(0.2), DuelColors.Leather, o)

    // The far arm, behind the body: sleeve, then forearm.
    val shoulder = at(neck, 0.0, -0.08)
    limb(listOf(shoulder, p(ArcherBody.BACK_ELBOW)), view.m(0.12), color.shade(0.75f), o)
    limb(listOf(p(ArcherBody.BACK_ELBOW), p(ArcherBody.BACK_HAND)), view.m(0.1), DuelColors.SkinShade, o)

    // The tunic, a belt with a gold buckle.
    val tunic = Path().apply {
        val shL = at(neck, -0.2, -0.02)
        val shR = at(neck, 0.2, -0.02)
        val hemR = at(hip, 0.34, -0.16)
        val hemL = at(hip, -0.34, -0.16)
        moveTo(shL.x, shL.y)
        val topC = at(neck, 0.0, 0.08)
        quadraticTo(topC.x, topC.y, shR.x, shR.y)
        val rc = at(hip, 0.3, 0.45)
        quadraticTo(rc.x, rc.y, hemR.x, hemR.y)
        val hemC = at(hip, 0.0, -0.26)
        quadraticTo(hemC.x, hemC.y, hemL.x, hemL.y)
        val lc = at(hip, -0.3, 0.45)
        quadraticTo(lc.x, lc.y, shL.x, shL.y)
        close()
    }
    drawPath(tunic, Brush.linearGradient(listOf(color.shade(1.15f), color.shade(0.8f)), start = neck, end = hip))
    drawPath(tunic, DuelColors.Outline, style = Stroke(o * 1.6f, join = StrokeJoin.Round))
    // A V of skin at the collar.
    val collar = Path().apply {
        val a = at(neck, -0.08, 0.0)
        val b = at(neck, 0.1, 0.0)
        val c = at(neck, 0.02, -0.14)
        moveTo(a.x, a.y); lineTo(b.x, b.y); lineTo(c.x, c.y); close()
    }
    drawPath(collar, DuelColors.Skin)
    limb(listOf(at(hip, -0.31, 0.14), at(hip, 0.31, 0.14)), view.m(0.08), DuelColors.Leather, o * 0.6f)
    val buckle = at(hip, 0.06, 0.14)
    drawRoundRect(DuelColors.Gold, topLeft = Offset(buckle.x - view.m(0.06), buckle.y - view.m(0.06)), size = Size(view.m(0.12), view.m(0.12)), cornerRadius = CornerRadius(view.m(0.03)))

    // The head: hair behind, face, a feathered cap.
    val r = view.m(0.33)
    drawCircle(DuelColors.Outline, view.m(0.21) + o, at(head, -0.14, -0.1))
    drawCircle(DuelColors.Hair, view.m(0.21), at(head, -0.14, -0.1))
    drawCircle(DuelColors.Outline, r + o, head)
    drawCircle(DuelColors.Skin, r, head)
    // An ear.
    drawCircle(DuelColors.Outline, view.m(0.06) + o * 0.6f, at(head, -0.17, -0.06))
    drawCircle(DuelColors.SkinShade, view.m(0.06), at(head, -0.17, -0.06))

    val hurt = !fallen && flinch > 0.22
    if (fallen) {
        // Knocked out: crossed eyes and a wobbly mouth.
        for (eye in listOf(at(head, 0.06, -0.02), at(head, 0.22, -0.01))) {
            val s = view.m(0.05)
            drawLine(DuelColors.Outline, Offset(eye.x - s, eye.y - s), Offset(eye.x + s, eye.y + s), strokeWidth = o * 1.3f, cap = StrokeCap.Round)
            drawLine(DuelColors.Outline, Offset(eye.x - s, eye.y + s), Offset(eye.x + s, eye.y - s), strokeWidth = o * 1.3f, cap = StrokeCap.Round)
        }
        val m = Path().apply {
            val a = at(head, 0.08, -0.2)
            moveTo(a.x, a.y)
            for (q in 1..4) {
                val b = at(head, 0.08 + q * 0.04, -0.2 + if (q % 2 == 0) 0.0 else 0.025)
                lineTo(b.x, b.y)
            }
        }
        drawPath(m, DuelColors.Outline, style = Stroke(o, cap = StrokeCap.Round, join = StrokeJoin.Round))
    } else {
        // Big bright eyes that blink now and then, or squeeze shut when struck.
        val blink = frac(timeS / 3.7 + if (lookX > 0) 0.0 else 0.5) < 0.035
        val eyes = listOf(at(head, 0.06, -0.02) to 0.85f, at(head, 0.22, -0.01) to 1f)
        for ((eye, sz) in eyes) {
            val ew = view.m(0.065) * sz
            val eh = view.m(0.088) * sz
            if (hurt) {
                val d = lookX * ew * 0.9f
                drawLine(DuelColors.Outline, Offset(eye.x - d, eye.y - eh * 0.6f), Offset(eye.x + d, eye.y), strokeWidth = o * 1.2f, cap = StrokeCap.Round)
                drawLine(DuelColors.Outline, Offset(eye.x + d, eye.y), Offset(eye.x - d, eye.y + eh * 0.6f), strokeWidth = o * 1.2f, cap = StrokeCap.Round)
            } else if (blink) {
                drawLine(DuelColors.Outline, Offset(eye.x - ew, eye.y), Offset(eye.x + ew, eye.y), strokeWidth = o * 1.2f, cap = StrokeCap.Round)
            } else {
                drawOval(DuelColors.Outline, topLeft = Offset(eye.x - ew - o * 0.6f, eye.y - eh - o * 0.6f), size = Size(2 * ew + o * 1.2f, 2 * eh + o * 1.2f))
                drawOval(Color.White, topLeft = Offset(eye.x - ew, eye.y - eh), size = Size(2 * ew, 2 * eh))
                val iris = Offset(eye.x + lookX * ew * 0.3f, eye.y + eh * 0.1f)
                drawCircle(color.shade(0.6f), ew * 0.78f, iris)
                drawCircle(Color(0xFF15101C), ew * 0.42f, iris)
                drawCircle(Color.White, ew * 0.26f, Offset(iris.x - ew * 0.25f, iris.y - eh * 0.3f))
            }
            // Eyebrows: calm, frowning while aiming, raised when struck.
            val (inner, outer) = when {
                hurt -> 0.14 to 0.1
                drawing -> 0.08 to 0.13
                else -> 0.12 to 0.12
            }
            val a = at(eye, -0.05, outer)
            val b = at(eye, 0.05, inner)
            drawLine(DuelColors.Hair, a, b, strokeWidth = view.m(0.035) * sz, cap = StrokeCap.Round)
        }
        // Rosy cheek and a little nose.
        drawCircle(Color(0xFFFF8A9A).copy(alpha = 0.45f), view.m(0.06), at(head, 0.17, -0.14))
        drawCircle(DuelColors.SkinShade, view.m(0.045), at(head, 0.31, -0.08))
        // The mouth.
        val mc = at(head, 0.18, -0.21)
        when {
            hurt -> {
                drawOval(Color(0xFF7A2230), topLeft = Offset(mc.x - view.m(0.04), mc.y - view.m(0.05)), size = Size(view.m(0.08), view.m(0.1)))
            }
            drawing -> drawLine(DuelColors.Outline, at(mc, -0.05, 0.0), at(mc, 0.05, 0.01), strokeWidth = o, cap = StrokeCap.Round)
            else -> drawArc(
                DuelColors.Outline, startAngle = 20f, sweepAngle = 140f, useCenter = false,
                topLeft = Offset(mc.x - view.m(0.06), mc.y - view.m(0.06)), size = Size(view.m(0.12), view.m(0.08)),
                style = Stroke(o, cap = StrokeCap.Round),
            )
        }
    }

    // The cap: pointed, drooping back, with a long feather.
    val cap = Path().apply {
        val front = at(head, 0.34, 0.17)
        val top = at(head, -0.02, 0.42)
        val tail = at(head, -0.6, 0.3)
        val back = at(head, -0.32, 0.06)
        val c1 = at(head, 0.24, 0.46)
        val c2 = at(head, -0.3, 0.52)
        val c3 = at(head, 0.02, 0.26)
        moveTo(front.x, front.y)
        quadraticTo(c1.x, c1.y, top.x, top.y)
        quadraticTo(c2.x, c2.y, tail.x, tail.y)
        lineTo(back.x, back.y)
        quadraticTo(c3.x, c3.y, front.x, front.y)
        close()
    }
    drawPath(cap, color.shade(0.85f))
    drawPath(cap, DuelColors.Outline, style = Stroke(o * 1.4f, join = StrokeJoin.Round))
    val feather = Path().apply {
        // A leaf-shaped plume sweeping back from the cap.
        val a = at(head, -0.02, 0.36)
        val b = at(head, -0.78, 0.62)
        val c1 = at(head, -0.3, 0.68)
        val c2 = at(head, -0.42, 0.4)
        moveTo(a.x, a.y)
        quadraticTo(c1.x, c1.y, b.x, b.y)
        quadraticTo(c2.x, c2.y, a.x, a.y)
        close()
    }
    drawPath(feather, DuelColors.Feather)
    drawPath(feather, DuelColors.Outline, style = Stroke(o * 1.2f, join = StrokeJoin.Round))
    val quill = Path().apply {
        val a = at(head, -0.02, 0.36)
        val c = at(head, -0.36, 0.55)
        val b = at(head, -0.74, 0.6)
        moveTo(a.x, a.y)
        quadraticTo(c.x, c.y, b.x, b.y)
    }
    drawPath(quill, DuelColors.Fletch, style = Stroke(o, cap = StrokeCap.Round))

    // The bow arm, the bow, the arrow on the string, and the hands.
    limb(listOf(shoulder, p(ArcherBody.BOW_ELBOW)), view.m(0.12), color, o)
    limb(listOf(p(ArcherBody.BOW_ELBOW), p(ArcherBody.BOW_HAND)), view.m(0.1), DuelColors.Skin, o)
    val hand = pose[ArcherBody.BOW_HAND]
    val len = sqrt(aim.x * aim.x + aim.y * aim.y).coerceAtLeast(1e-6)
    val u = if (fallen) Vec(0.0, 1.0) else Vec(aim.x / len, aim.y / len)
    val n = Vec(-u.y, u.x)
    val tip1 = Vec(hand.x + n.x * 0.55 - u.x * 0.16, hand.y + n.y * 0.55 - u.y * 0.16)
    val tip2 = Vec(hand.x - n.x * 0.55 - u.x * 0.16, hand.y - n.y * 0.55 - u.y * 0.16)
    val bend = Vec(hand.x + u.x * 0.26, hand.y + u.y * 0.26)
    val bow = Path().apply {
        moveTo(view.x(tip1.x), view.y(tip1.y))
        quadraticTo(view.x(bend.x), view.y(bend.y), view.x(tip2.x), view.y(tip2.y))
    }
    val stringTo = if (drawing && !fallen) pose[ArcherBody.BACK_HAND] else Vec((tip1.x + tip2.x) / 2, (tip1.y + tip2.y) / 2)
    drawLine(Color(0xFFFFF4E0), view.at(tip1), view.at(stringTo), strokeWidth = view.m(0.025))
    drawLine(Color(0xFFFFF4E0), view.at(stringTo), view.at(tip2), strokeWidth = view.m(0.025))
    drawPath(bow, DuelColors.Outline, style = Stroke(view.m(0.1) + 2 * o, cap = StrokeCap.Round))
    drawPath(bow, DuelColors.Bow, style = Stroke(view.m(0.1), cap = StrokeCap.Round))
    drawPath(bow, DuelColors.BowLight, style = Stroke(view.m(0.03), cap = StrokeCap.Round))
    if (drawing && !fallen && nocked != null && nocked != ArrowKind.AXE && nocked != ArrowKind.BOMB) {
        val back = pose[ArcherBody.BACK_HAND]
        drawArrow(view, Vec(back.x + u.x * 0.9, back.y + u.y * 0.9), u, nocked)
    }
    for (h in listOf(p(ArcherBody.BOW_HAND), p(ArcherBody.BACK_HAND))) {
        drawCircle(DuelColors.Outline, view.m(0.08) + o, h)
        drawCircle(DuelColors.Skin, view.m(0.08), h)
    }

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
        val pad = view.m(0.45)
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
        drawArrow(view, p, heading, arrow.kind, spin = t)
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

/** Stars where an arrow struck, the damage rising from it, and fire or ice lingering. */
fun DrawScope.drawHit(view: DuelView, hit: HitMark, nowMs: Long, text: TextMeasurer, headshot: String) {
    val t = (nowMs - hit.atMs) / 1000.0
    val color = DuelColors.of(hit.kind)
    val at = view.at(hit.at)
    if (t < 0.5 && hit.part != HitPart.MISS) {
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
    if (hit.kind == ArrowKind.FIRE) {
        for (k in 0 until 6) {
            val rise = ((t * 1.6 + k * 0.17) % 1.0)
            val x = hit.at.x + 0.12 * sin(k * 1.9 + t * 9)
            val alpha = ((1 - rise) * (1 - t / 2.5)).toFloat().coerceIn(0f, 1f)
            drawCircle((if (k % 2 == 0) Color(0xFFFF7A1A) else Color(0xFFFFD34D)).copy(alpha = alpha), radius = view.m(0.13 * (1 - rise) + 0.03), center = view.at(Vec(x, hit.at.y + rise * 0.8)))
        }
    }
    if (hit.kind == ArrowKind.ICE && t < 2.0) {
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
        drawCircle(DuelColors.Gold.copy(alpha = 0.35f * alpha), radius = view.m(0.13), center = c)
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
