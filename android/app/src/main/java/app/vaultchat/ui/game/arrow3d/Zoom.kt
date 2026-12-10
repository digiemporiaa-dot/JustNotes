package app.vaultchat.ui.game.arrow3d

/**
 * A pinch zoom of the Arrow Duel picture (owner 2026-12-10, "camera screen zoom in zoom out kr ske"): the unzoomed
 * picture is stretched [z] times and moved by ([tx], [ty]) pixels, so a point the unzoomed view drew at (x, y) is now at
 * (z·x + tx, z·y + ty). The 2D view, the touches' overlays and the 3D camera all use the same zoom, so they still line up.
 */
data class Zoom(val z: Float = 1f, val tx: Float = 0f, val ty: Float = 0f) {
    val zoomed: Boolean get() = z > 1.01f

    /**
     * Two fingers moved: their middle went from ([fromX], [fromY]) to ([toX], [toY]) and their spread changed [factor] times.
     * The point under the fingers stays under them; the picture never shows anything beyond the unzoomed one.
     */
    fun pinch(width: Float, height: Float, fromX: Float, fromY: Float, toX: Float, toY: Float, factor: Float): Zoom {
        val nz = (z * factor).coerceIn(1f, MAX)
        val k = nz / z
        val ntx = toX - (fromX - tx) * k
        val nty = toY - (fromY - ty) * k
        return Zoom(nz, ntx.coerceIn(width * (1f - nz), 0f), nty.coerceIn(height * (1f - nz), 0f))
    }

    companion object {
        val NONE = Zoom()

        /** At most this many times bigger. */
        const val MAX = 3f
    }
}
