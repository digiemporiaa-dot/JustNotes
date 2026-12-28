// In WebRTC's own package because GlGenericDrawer is not visible outside it (LiveKit's camera library does the same).
package livekit.org.webrtc

import android.opengl.GLES20

/**
 * Draws call video a little sharper than it arrives (owner 2026-12-28: "sharpness nahi hai"). The received picture is always
 * enlarged to fill the screen, which softens every edge; here each pixel is set off against its four neighbours in the
 * received picture (contrast adaptive sharpening). Edges that are strong already get less, so no bright rims appear, and
 * almost flat areas get none, so noise and coding blocks are not brought out. It runs on the graphics chip of the phone that
 * shows the video and costs no network. Colours are lifted slightly as well.
 */
object SharpDrawer {
    /** Without [sharpen] (weak phones, whose graphics chip has no time to spare) only the colours are lifted. */
    fun create(sharpen: Boolean = true): RendererCommon.GlDrawer = GlGenericDrawer(VERTEX, FRAGMENT, Callbacks(sharpen))

    private class Callbacks(private val sharpen: Boolean) : GlGenericDrawer.ShaderCallbacks {
        private var stepX = 0
        private var stepY = 0
        private var amount = 0

        override fun onNewShader(shader: GlShader) {
            stepX = shader.getUniformLocation("step_x")
            stepY = shader.getUniformLocation("step_y")
            amount = shader.getUniformLocation("amount")
        }

        override fun onPrepareShader(shader: GlShader, texMatrix: FloatArray, frameWidth: Int, frameHeight: Int, viewportWidth: Int, viewportHeight: Int) {
            // One pixel of the received picture, in the texture's own (perhaps turned) coordinates.
            GLES20.glUniform2f(stepX, texMatrix[0] / frameWidth, texMatrix[1] / frameWidth)
            GLES20.glUniform2f(stepY, texMatrix[4] / frameHeight, texMatrix[5] / frameHeight)
            GLES20.glUniform1f(amount, if (sharpen) amountFor(viewportWidth.toFloat() / frameWidth) else 0f)
        }
    }

    /** Measured on a video conference clip: 0.12 brings back edges of an enlarged picture without moving away from the original. */
    fun amountFor(enlarged: Float): Float = when {
        enlarged >= 1.2f -> 0.12f
        enlarged >= 0.8f -> 0.07f
        else -> 0f
    }

    /** The neighbours are worked out here, not in the fragment shader, whose numbers are too coarse for a single pixel. */
    const val VERTEX =
        "varying vec2 tc;\n" +
            "varying vec2 t_n;\nvarying vec2 t_s;\nvarying vec2 t_e;\nvarying vec2 t_w;\n" +
            "attribute vec4 in_pos;\nattribute vec4 in_tc;\n" +
            "uniform mat4 tex_mat;\nuniform vec2 step_x;\nuniform vec2 step_y;\n" +
            "void main() {\n" +
            "  gl_Position = in_pos;\n" +
            "  tc = (tex_mat * in_tc).xy;\n" +
            "  t_n = tc + step_y;\n  t_s = tc - step_y;\n  t_e = tc + step_x;\n  t_w = tc - step_x;\n" +
            "}\n"

    /** WebRTC puts sample(), for each kind of frame, in front of this. */
    const val FRAGMENT =
        "varying vec2 t_n;\nvarying vec2 t_s;\nvarying vec2 t_e;\nvarying vec2 t_w;\n" +
            "uniform float amount;\n" +
            "const vec3 LUMA = vec3(0.299, 0.587, 0.114);\n" +
            "void main() {\n" +
            "  vec3 c = clamp(sample(tc).rgb, 0.0, 1.0);\n" +
            "  if (amount > 0.0) {\n" +
            "    vec3 n = clamp(sample(t_n).rgb, 0.0, 1.0);\n" +
            "    vec3 s = clamp(sample(t_s).rgb, 0.0, 1.0);\n" +
            "    vec3 e = clamp(sample(t_e).rgb, 0.0, 1.0);\n" +
            "    vec3 w = clamp(sample(t_w).rgb, 0.0, 1.0);\n" +
            "    float lc = dot(c, LUMA);\n" +
            "    float ln = dot(n, LUMA);\n    float ls = dot(s, LUMA);\n    float le = dot(e, LUMA);\n    float lw = dot(w, LUMA);\n" +
            "    float lo = min(lc, min(min(ln, ls), min(le, lw)));\n" +
            "    float hi = max(lc, max(max(ln, ls), max(le, lw)));\n" +
            "    float room = sqrt(clamp(min(lo, 1.0 - hi) / max(hi, 0.004), 0.0, 1.0));\n" +
            "    float k = -room * amount * clamp((hi - lo - 0.012) / 0.03, 0.0, 1.0);\n" +
            "    c = clamp((c + k * (n + s + e + w)) / (1.0 + 4.0 * k), 0.0, 1.0);\n" +
            "  }\n" +
            "  c = mix(vec3(dot(c, LUMA)), c, 1.1);\n" +
            "  gl_FragColor = vec4(c, 1.0);\n" +
            "}\n"
}
