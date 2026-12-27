package app.vaultchat.ui.game.arrow3d

/** Where a 3D game is seen from: what the renderer needs of a camera. */
interface View3d {
    /** The picture is mirrored left to right. */
    val mirror: Boolean
    val eye: V3
    val viewProj: FloatArray
    val invViewProj: FloatArray

    /** Pixels across a 1 m point at 1 m (the point size shader divides by the distance). */
    val pointScale: Float
}

/** A 3D game's world, drawn by [DuelRenderer] from the [S] the game screen hands over each frame. */
interface World3d<S : Any> {
    /** Every mesh, by id. */
    val meshes: List<Mesh>

    /** What stands still, the same in every frame ([Draw.fixed]). */
    val scenery: List<Draw>
    val look: Look3d

    /** The frame for [snapshot] on a view of [width] × [height] pixels. */
    fun draw(snapshot: S, width: Float, height: Float): Frame3d
}

/** The light and the air of a world. Colours are light, not screen colours (the shader's tone curve comes after). */
class Look3d(
    /** Towards the main light (the sun), which casts the shadows. */
    val sun: V3,
    val sunColor: FloatArray,
    /** Air thickness: how fast far things fade into the sky. */
    val fog: Float,
    // The sky from the top down to the horizon, and below it.
    val zenith: FloatArray,
    val mid: FloatArray,
    val horizon: FloatArray,
    val below: FloatArray,
    /** A glow in the sky towards [glowDir]: how bright, how narrow, and the size of a disc in it (0: none). */
    val glow: FloatArray,
    val glowDir: V3,
    val glowPower: Float,
    val disc: Float,
    /** How many stars show, 0..1. */
    val stars: Float,
    /** The clouds where the sun reaches them, and in their own shade. */
    val cloud: FloatArray,
    val cloudShade: FloatArray,
    /** Light from the sky above and from the ground below, and at the edges of the figures. */
    val skyLight: FloatArray,
    val groundLight: FloatArray,
    val rim: FloatArray,
    /** Mist low in the distance. */
    val mist: FloatArray,
    val grade: Grade,
)

/** Colour grading: how the finished picture is tuned (owner 2026-12-27). */
class Grade(
    /** 0: none; 1: a full S curve, darker darks and brighter lights. */
    val contrast: Float,
    val saturation: Float,
    /** What dark and bright parts are multiplied by. */
    val shadows: FloatArray,
    val lights: FloatArray,
)

// The unit shapes' ids: every world's meshes start with these four.
internal val UNIT_SHAPES: List<Mesh> by lazy { listOf(Shapes.sphere(), Shapes.cylinder(), Shapes.cone(), Shapes.box()) }

internal fun ball(out: MutableList<Draw>, c: V3, r: Float, color: FloatArray, material: Int, rough: Float) {
    out += Draw(Scene3d.SPHERE, Scene3d.frame(c, V3(r, 0f, 0f), V3(0f, r, 0f), V3(0f, 0f, r)), color, material, rough)
}

internal fun ellipsoid(out: MutableList<Draw>, c: V3, ax: V3, ay: V3, az: V3, color: FloatArray, material: Int, rough: Float) {
    out += Draw(Scene3d.SPHERE, Scene3d.frame(c, ax, ay, az), color, material, rough)
}

/** A rounded limb from [a] to [b]: a tube with a ball at the far end. */
internal fun limb(out: MutableList<Draw>, a: V3, b: V3, r: Float, color: FloatArray, material: Int, rough: Float) {
    out += Draw(Scene3d.CYLINDER, Mat4.along(a, b, r), color, material, rough)
    ball(out, b, r, color, material, rough)
}

/** The projection of the light at [sun] that covers the box [x], [y], [z] (ranges in metres) round [centre]. */
internal fun lightBox(sun: V3, centre: V3, x: ClosedFloatingPointRange<Float>, y: ClosedFloatingPointRange<Float>, z: ClosedFloatingPointRange<Float>): FloatArray {
    val view = Mat4.lookAt(centre + sun * 90f, centre, V3(0f, 1f, 0f))
    val lo = FloatArray(3) { Float.MAX_VALUE }
    val hi = FloatArray(3) { -Float.MAX_VALUE }
    for (px in floatArrayOf(x.start, x.endInclusive)) for (py in floatArrayOf(y.start, y.endInclusive)) for (pz in floatArrayOf(z.start, z.endInclusive)) {
        val p = Mat4.transform(view, px, py, pz)
        for (k in 0 until 3) {
            lo[k] = minOf(lo[k], p[k])
            hi[k] = maxOf(hi[k], p[k])
        }
    }
    return Mat4.mul(Mat4.ortho(lo[0], hi[0], lo[1], hi[1], -hi[2] - 5f, -lo[2] + 5f), view)
}
