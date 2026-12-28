package app.vaultchat.domain.call

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Decides how much a dark camera picture is brightened (owner 2026-12-28: "andhera ya rang feeke"). The brightness of the
 * middle of the picture, where the face is, is measured about twice a second; the lift follows slowly, so the picture never
 * flickers when someone moves or a lamp goes on. A picture that is bright enough is left exactly as it is.
 */
class AutoLight {
    /** 0 (nothing) to 1 (as much as there is), in [STEPS] steps. */
    var strength: Float = 0f
        private set

    /** [mean]: the average brightness of the middle of the camera's own picture, 0-255. */
    fun measured(mean: Float): Float {
        val wanted = ((BRIGHT_ENOUGH - mean) / (BRIGHT_ENOUGH - VERY_DARK)).coerceIn(0f, 1f)
        // Small changes are left alone, so that it settles.
        if (abs(wanted - strength) >= 1.5f / STEPS || (wanted == 0f && strength > 0f)) {
            val step = 1f / STEPS
            strength = if (wanted > strength) (strength + step).coerceAtMost(1f) else (strength - step).coerceAtLeast(0f)
        }
        return strength
    }

    companion object {
        const val STEPS = 16
        /** A face in good light has about this brightness. */
        const val BRIGHT_ENOUGH = 105f
        const val VERY_DARK = 35f

        /** Brightness in → out. Dark parts are lifted most; black stays black and white stays white. */
        fun brightness(strength: Float): ByteArray {
            val gamma = 1.0 - 0.42 * strength
            return ByteArray(256) { i -> (255.0 * (i / 255.0).pow(gamma)).roundToInt().coerceIn(0, 255).toByte() }
        }

        /** Colour in → out: brightening alone makes colours pale, so they are strengthened with it. */
        fun colour(strength: Float): ByteArray {
            val more = 1f + 0.35f * strength
            return ByteArray(256) { i -> (128 + (i - 128) * more).roundToInt().coerceIn(0, 255).toByte() }
        }
    }
}
