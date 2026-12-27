package app.vaultchat.ui.game.arrow3d

/**
 * The GPU programs of the 3D Arrow Duel (owner 2026-12-10, "Realistic 3D"; bright daylight since the owner's
 * picture of 2026-12-24) and, since 2026-12-24, of the 3D Jet Duel (each world's light and sky: [Look3d]), GLSL ES 3.00 (OpenGL ES 3.0).
 * Original shading written for these games: sunlight with soft shadows from a
 * shadow map, warm flickering torch light, a starry sky that the distance and a low mist fade into, and brick, soil and
 * grass detail made from noise (no image files). Since 2026-12-27 (owner) with normal, roughness and occlusion maps
 * ([Surfaces]), a high dynamic range sky that lights the world and is mirrored in it ([Sky3d]), and colour grading ([Grade]).
 *
 * Since 2026-12-25 (owner: "60 frame krna hai smooth") each scenery material is a program of its own ([fixedFragment]) and
 * what moves shares one ([FIGURE_FRAGMENT]); the noise comes from a small texture ([noiseTexture]) instead of sines.
 */
object Shaders {
    /** Materials: how [LIT_FRAGMENT] shades a surface (its MAT). */
    const val PLAIN = 0
    const val BRICK = 1
    const val TERRAIN = 2
    const val GRASS = 3
    const val FOLIAGE = 4
    const val FAR = 5
    const val GLOW = 6
    const val ICE = 7
    const val SKIN = 8
    const val CLOTH = 9
    const val METAL = 10
    const val WOOD = 11
    /** Natural stone in layers, mossy where it faces up. */
    const val ROCK = 12
    const val WATER = 13

    /** Vertex layout: position 3, normal 3, colour 3, aux 1 (grass height 0..1, sway). */
    const val STRIDE = 10

    /** Torch lights at most. */
    const val MAX_LIGHTS = 4

    /** The noise texture's side; it repeats after that many steps. */
    const val NOISE_SIZE = 256

    /** The size of a tile of [Surfaces] in metres, by layer. */
    val TILE_W = floatArrayOf(2.56f, 3f, 2.4f, 2.4f)
    val TILE_H = floatArrayOf(2.04f, 3f, 2.4f, 1.2f)

    /** The noise as two bytes a pixel: the value there, and the one 37 to the right and 17 up (the next layer of noise3). */
    fun noiseTexture(): ByteArray {
        val n = NOISE_SIZE
        fun at(x: Int, y: Int) = (Noise.hash(x and (n - 1), y and (n - 1), 977) * 255f).toInt().toByte()
        return ByteArray(n * n * 2) { i ->
            val x = i / 2 % n
            val y = i / 2 / n
            if (i % 2 == 0) at(x, y) else at(x + 37, y + 17)
        }
    }

    /** The sky's colour for a view direction (no stars, no disc); far things fade into it. */
    private const val SKY = """
uniform vec3 uSunDir;
uniform float uTime;
uniform vec3 uZenith;
uniform vec3 uMid;
uniform vec3 uHorizon;
uniform vec3 uBelow;
// The glow round the low sun; w: how narrow.
uniform vec3 uGlow;
uniform vec4 uGlowDir;
uniform float uDisc;

float hash2(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); }
uniform highp sampler2D uNoise;
float noise2(vec2 p) {
    vec2 i = floor(p);
    vec2 f = p - i;
    return textureLod(uNoise, (i + f * f * (3.0 - 2.0 * f) + 0.5) / 256.0, 0.0).r;
}

vec3 skyColor(vec3 d) {
    float h = clamp(d.y, -0.2, 1.0);
    vec3 c = mix(uHorizon, uMid, smoothstep(0.0, 0.18, h));
    c = mix(c, uZenith, smoothstep(0.18, 0.85, h));
    c += uGlow * pow(max(dot(d, uGlowDir.xyz), 0.0001), uGlowDir.w);
    if (h < 0.0) c = mix(c, uBelow, smoothstep(0.0, -0.2, h));
    return c;
}
"""

    /** Filmic tone curve (an ACES fit) the screen's gamma, and the world's colour grading ([Grade]). */
    private const val TONE = """
// Contrast and saturation; what the darks and the lights are tinted with.
uniform vec2 uGrade;
uniform vec3 uGradeDark;
uniform vec3 uGradeLight;
vec3 tone(vec3 c) {
    c *= 1.1;
    vec3 t = clamp((c * (2.51 * c + 0.03)) / (c * (2.43 * c + 0.59) + 0.14), 0.0, 1.0);
    t = pow(t, vec3(1.0 / 2.2));
    float l = dot(t, vec3(0.2126, 0.7152, 0.0722));
    t = clamp(mix(vec3(l), t, uGrade.y) * mix(uGradeDark, uGradeLight, l), 0.0, 1.0);
    return mix(t, t * t * (3.0 - 2.0 * t), uGrade.x);
}
"""

    /** The materials with a tile of [Surfaces]. */
    private val MAPPED = setOf(BRICK, TERRAIN, ROCK, WOOD)

    /** The sky's light on a surface facing n (see [Sky3d.light]). */
    private const val SKY_LIGHT = """
uniform highp vec3 uSh[9];
vec3 skyLight(vec3 n) {
    return max(uSh[0] + uSh[1] * n.y + uSh[2] * n.z + uSh[3] * n.x + uSh[4] * n.x * n.y + uSh[5] * n.y * n.z
        + uSh[6] * (3.0 * n.z * n.z - 1.0) + uSh[7] * n.x * n.z + uSh[8] * (n.x * n.x - n.y * n.y), 0.0);
}
"""

    /** What stands still, all in material [material]: every other material's code is left out. */
    fun fixedVertex(material: Int) = "#version 300 es\n#define MAT $material\n$LIT_VERTEX"
    fun fixedFragment(material: Int) = "#version 300 es\n#define MAT $material\n#define MAT_MAPPED ${if (material in MAPPED) 1 else 0}\n$LIT_FRAGMENT"

    /** What moves: many copies of a shape in one draw, each with its own place, colour and material (see [Batches]). */
    val FIGURE_VERTEX: String get() = "#version 300 es\n#define FIGURE\n#define MAT int(iLook.y + 0.5)\n$LIT_VERTEX"
    val FIGURE_FRAGMENT: String get() = "#version 300 es\n#define FIGURE\n#define MAT int(vLook.z + 0.5)\n#define MAT_MAPPED 0\n$LIT_FRAGMENT"

    private const val LIT_VERTEX = """
precision highp float;
precision highp int;
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec3 aColor;
layout(location = 3) in float aAux;
#ifdef FIGURE
// This copy's matrix (its rows), colour and roughness, alpha and material.
layout(location = 4) in vec4 iRow0;
layout(location = 5) in vec4 iRow1;
layout(location = 6) in vec4 iRow2;
layout(location = 7) in vec4 iColor;
layout(location = 8) in vec2 iLook;
flat out vec3 vLook;
#else
uniform vec3 uBase;
#endif
uniform mat4 uViewProj;
uniform mat4 uLightVP;
uniform vec3 uCamPos;
uniform float uFog;
uniform vec3 uMist;
uniform vec4 uLightPos[4];
uniform vec3 uLightColor[4];
uniform int uLightCount;
out vec3 vWorld;
out vec3 vNormal;
out vec3 vAlbedo;
out vec3 vLight;
out float vAux;
// What the air adds, and how much of the thing still shows through it.
out vec4 vAir;
out vec3 vTorch;
""" + SKY + SKY_LIGHT + """
void main() {
#ifdef FIGURE
    vec4 p = vec4(aPos, 1.0);
    vec3 w = vec3(dot(iRow0, p), dot(iRow1, p), dot(iRow2, p));
    vec3 c0 = vec3(iRow0.x, iRow1.x, iRow2.x);
    vec3 c1 = vec3(iRow0.y, iRow1.y, iRow2.y);
    vec3 c2 = vec3(iRow0.z, iRow1.z, iRow2.z);
    vec3 n = cross(c1, c2) * aNormal.x + cross(c2, c0) * aNormal.y + cross(c0, c1) * aNormal.z;
    if (dot(cross(c0, c1), c2) < 0.0) n = -n;
    // Scaled up first: the cross products of a small part are too small to square.
    vNormal = normalize(n / max(max(abs(n.x), abs(n.y)), max(abs(n.z), 1e-20)));
    vAlbedo = pow(iColor.rgb * aColor, vec3(2.2));
    vLook = vec3(iColor.a, iLook);
#else
    vec3 w = aPos;
    vNormal = normalize(aNormal);
    vAlbedo = pow(uBase * aColor, vec3(2.2));
#endif
    if (MAT == 3) {
        // Grass sways in gusts, the tips most.
        float k = aAux * aAux;
        float gust = sin(uTime * 1.3 + w.x * 0.21 + w.z * 0.13) * 0.5 + 0.5;
        float s = sin(uTime * 2.3 + w.x * 0.9 + w.z * 1.7) * (0.35 + gust * 0.65);
        w.x += s * 0.14 * k;
        w.z += s * 0.05 * k;
    } else if (MAT == 4) {
        w += aNormal * sin(uTime * 1.6 + w.x * 0.7 + w.y * 1.3) * 0.04;
    }
    vWorld = w;
    vAux = aAux;
    // The sun is far away: its picture of the world is flat, so this can be worked out here.
    vLight = (uLightVP * vec4(w, 1.0)).xyz * 0.5 + 0.5;
    gl_Position = uViewProj * vec4(w, 1.0);

    // The air: far things fade into the sky, and a mist lies low in the valley.
    vec3 toPoint = w - uCamPos;
    float dist = length(toPoint);
    float fog = 1.0 - exp(-dist * uFog * (MAT == 5 ? 2.0 : 1.0));
    float mist = clamp(exp(-max(w.y + 1.0, 0.0) * 0.12) * smoothstep(30.0, 160.0, dist) * 0.75, 0.0, 1.0);
    vAir = vec4(mix(skyColor(toPoint / max(dist, 0.001)) * fog, uMist, mist), (1.0 - fog) * (1.0 - mist));

    // The sky's light and the torches on leaves and blades are the same all over each: worked out here.
    vTorch = vec3(0.0);
    if (MAT == 3 || MAT == 4) {
        vTorch = skyLight(vNormal);
        for (int i = 0; i < 4; i++) {
            if (i >= uLightCount) break;
            vec3 toL = uLightPos[i].xyz - w;
            float d = length(toL);
            float fall = clamp(1.0 - d / uLightPos[i].w, 0.0, 1.0);
            fall = fall * fall / (1.0 + d * d * 0.35);
            vTorch += uLightColor[i] * fall * (0.35 + 0.65 * max(dot(vNormal, toL / max(d, 0.001)), 0.0));
        }
    }
}
"""

    private const val LIT_FRAGMENT = """
precision highp float;
precision highp int;
precision highp sampler2DShadow;
in vec3 vWorld;
in vec3 vNormal;
in vec3 vAlbedo;
in vec3 vLight;
in float vAux;
in vec4 vAir;
in vec3 vTorch;
out vec4 frag;
#ifdef FIGURE
flat in vec3 vLook;
#define ROUGH vLook.x
#define ALPHA vLook.y
#else
uniform float uRough;
#define ROUGH uRough
#define ALPHA 1.0
#endif
uniform vec3 uSunColor;
uniform vec3 uCamPos;
uniform float uFog;
// The shadows of what stands still, kept from frame to frame, and of what moves.
uniform sampler2DShadow uShadow;
uniform sampler2DShadow uShadowMoving;
uniform float uShadowTexel;
uniform float uMovingTexel;
// Torches: xyz and reach in metres; colour already scaled by its flicker.
uniform vec4 uLightPos[4];
uniform vec3 uLightColor[4];
uniform int uLightCount;
uniform vec3 uSkyLight;
// The sky as a cube of light, and its light on a surface facing any way (see Sky3d).
uniform mediump samplerCube uEnv;
// Where the figures stand: xyz and how dark it is under them.
uniform vec4 uFeet[2];
uniform mediump sampler2DArray uMaps;
uniform vec3 uRim;
""" + SKY + SKY_LIGHT + TONE + """
float noise3(vec3 p) {
    vec3 i = floor(p);
    vec3 f = p - i;
    f = f * f * (3.0 - 2.0 * f);
    vec2 ab = textureLod(uNoise, (i.xy + vec2(37.0, 17.0) * i.z + f.xy + 0.5) / 256.0, 0.0).rg;
    return mix(ab.x, ab.y, f.z);
}

#ifndef FIGURE
// The tile [layer] (each [size] metres) laid on the side the surface mostly faces: bends n, gives roughness and openness.
vec2 surface(inout vec3 n, float layer, vec2 size, float strength) {
    vec3 an = abs(n);
    vec2 uv;
    vec3 t;
    vec3 b;
    if (an.y > 0.7) { uv = vWorld.xz; t = vec3(1.0, 0.0, 0.0); b = vec3(0.0, 0.0, 1.0); }
    else if (an.x > an.z) { uv = vWorld.zy; t = vec3(0.0, 0.0, 1.0); b = vec3(0.0, 1.0, 0.0); }
    else { uv = vWorld.xy; t = vec3(1.0, 0.0, 0.0); b = vec3(0.0, 1.0, 0.0); }
    vec4 m = texture(uMaps, vec3(uv / size, layer));
    vec2 lean = (m.xy * 255.0 - 128.0) / 127.0 * strength;
    n = normalize(n + t * lean.x + b * lean.y);
    return m.zw;
}

// The figures keep some of the sky from what they stand on.
float underFeet() {
    float k = 1.0;
    if (vNormal.y < 0.5) return k;
    for (int i = 0; i < 2; i++) {
        vec3 d = vWorld - uFeet[i].xyz;
        k *= 1.0 - uFeet[i].w * exp(-dot(d.xz, d.xz) * 5.0) * clamp(1.0 - abs(d.y) * 1.2, 0.0, 1.0);
    }
    return k;
}
#endif

float shadowAt(float ndl) {
    vec3 p = vLight;
    if (p.x <= 0.0 || p.x >= 1.0 || p.y <= 0.0 || p.y >= 1.0 || p.z >= 1.0) return 1.0;
    float still = p.z - 0.0008 - 0.0025 * (1.0 - ndl);
    float moving = p.z - 0.0012 - 0.004 * (1.0 - ndl);
    if (MAT == 3) return min(texture(uShadow, vec3(p.xy, still)), texture(uShadowMoving, vec3(p.xy, moving)));
    float t = uShadowTexel;
    float s = texture(uShadow, vec3(p.xy + vec2(-t, -t), still));
    s += texture(uShadow, vec3(p.xy + vec2(t, -t), still));
    s += texture(uShadow, vec3(p.xy + vec2(-t, t), still));
    s += texture(uShadow, vec3(p.xy + vec2(t, t), still));
    t = uMovingTexel * 0.5;
    float m = texture(uShadowMoving, vec3(p.xy + vec2(-t, -t), moving));
    m += texture(uShadowMoving, vec3(p.xy + vec2(t, -t), moving));
    m += texture(uShadowMoving, vec3(p.xy + vec2(-t, t), moving));
    m += texture(uShadowMoving, vec3(p.xy + vec2(t, t), moving));
    return min(s, m) * 0.25;
}

void main() {
    vec3 n = normalize(vNormal);
    if (!gl_FrontFacing && MAT != 3 && MAT != 4) n = -n;
    vec3 v = normalize(uCamPos - vWorld);
    vec3 albedo = vAlbedo;
    float rough = ROUGH;
    float ao = 1.0;
    float translucent = 0.0;
    float metal = 0.0;

    if (MAT == 6) {
        frag = vec4(tone(albedo * 4.0), ALPHA);
        return;
    }
#ifdef FIGURE
    if (MAT == 10) metal = 1.0;
#else
    if (MAT == 1) {
        // Old castle stone: the smoother blocks are lighter, the joints dark.
        vec2 m = surface(n, 0.0, vec2(2.56, 2.04), 1.0);
        float stain = noise2(vWorld.xy * 0.8 + vWorld.z);
        albedo *= mix(1.3, 0.72, smoothstep(0.5, 0.9, m.x)) * (0.84 + 0.3 * stain) * mix(0.3, 1.0, smoothstep(0.1, 0.55, m.y));
        rough = m.x;
        ao = m.y * (1.0 - vAux) * underFeet();
    } else if (MAT == 2) {
        // Stony soil under short grass (the big patches are in the mesh's colours).
        vec2 m = surface(n, 1.0, vec2(3.0), 0.9);
        float q = noise2(vWorld.xz * 0.9 + 7.0);
        albedo *= (0.74 + 0.36 * q) * (0.72 + 0.42 * m.y);
        rough = m.x;
        ao = m.y * (1.0 - vAux) * underFeet();
    } else if (MAT == 3) {
        ao = mix(0.3, 1.0, vAux);
        translucent = 0.3 * vAux;
        rough = 0.7;
    } else if (MAT == 4) {
        float leaf = noise3(vWorld * 6.0);
        albedo *= 0.7 + 0.5 * leaf;
        ao = 0.6 + 0.4 * leaf;
        translucent = 0.3;
        rough = 0.8;
    } else if (MAT == 10) {
        metal = 1.0;
    } else if (MAT == 11) {
        // Planks, with the grain along them.
        vec2 m = surface(n, 3.0, vec2(2.4, 1.2), 1.0);
        albedo *= (0.62 + 0.62 * m.x) * mix(0.35, 1.08, m.y);
        rough = m.x;
        ao = m.y * (1.0 - vAux) * underFeet();
    } else if (MAT == 12) {
        vec3 flatN = n;
        vec2 m = surface(n, 2.0, vec2(2.4), 0.8);
        float big = noise3(vWorld * vec3(0.7, 1.1, 0.7));
        albedo *= (0.62 + 0.5 * big) * (0.45 + 0.68 * m.y);
        rough = m.x;
        float moss = smoothstep(0.55, 0.85, flatN.y + (m.y - 0.6) * 0.5);
        albedo = mix(albedo, vec3(0.075, 0.17, 0.035) * (0.6 + 0.8 * noise2(vWorld.xz * 6.0)), moss);
        rough = mix(rough, 0.95, moss);
        ao = m.y * (1.0 - vAux) * underFeet();
    } else if (MAT == 13) {
        // Still water: the sky in it, broken by small waves, brighter the flatter one looks at it.
        float wx = noise2(vWorld.xz * vec2(0.35, 1.1) + vec2(uTime * 0.25, uTime * 0.12)) - 0.5;
        float wz = noise2(vWorld.xz * vec2(0.9, 2.3) - vec2(uTime * 0.18, uTime * 0.3)) - 0.5;
        n = normalize(vec3(wx * 0.10, 1.0, (wx + wz) * 0.09));
        vec3 r = reflect(-v, n);
        r.y = abs(r.y);
        float f = 0.12 + 0.88 * pow(1.0 - max(dot(n, v), 0.0), 3.0);
        vec3 w = mix(albedo, textureLod(uEnv, r, 1.0).rgb, f);
        w += uGlow * 1.6 * pow(max(dot(r, uGlowDir.xyz), 0.0), 220.0);
        vec3 far = vWorld - uCamPos;
        w = mix(w, skyColor(normalize(far)), 1.0 - exp(-length(far) * uFog));
        frag = vec4(tone(w), ALPHA);
        return;
    }
#endif

    // Sunlight, with shadows.
    float ndl = dot(n, uSunDir);
    float sh = MAT == 5 || ndl <= 0.0 && MAT != 3 && MAT != 4 && MAT != 8 ? 1.0 : shadowAt(max(ndl, 0.0));
    float diffuseTerm = max(ndl, 0.0);
    if (MAT == 8) diffuseTerm = max((ndl + 0.35) / 1.35, 0.0);
    vec3 diffuseColor = albedo * (1.0 - metal * 0.85);
    // Deep joints and tight corners get a little less of the sun too.
    vec3 color = diffuseColor * uSunColor * sh * diffuseTerm * (MAT_MAPPED == 1 ? 0.55 + 0.45 * ao : 1.0);
    color += albedo * uSunColor * sh * translucent * max(-ndl, 0.0);
    // The sky's light from above, the ground's from below.
    if (MAT != 3 && MAT != 4) color += diffuseColor * skyLight(n) * ao;
    vec3 h = normalize(uSunDir + v);
    float gloss = 1.0 - rough;
    vec3 specColor = mix(vec3(0.04), albedo, metal);
    float fres = pow(1.0 - max(dot(h, v), 0.0), 5.0);
    float shine = mix(8.0, 220.0, gloss * gloss);
    // The far mountains and the soil do not shine.
    bool dull = MAT == 2 || MAT == 5;
    if (!dull) color += uSunColor * sh * pow(max(dot(n, h), 0.0001), shine) * gloss * max(ndl, 0.0) * (specColor + (1.0 - specColor) * fres) * 3.0;

    // Metal mirrors the sky above and the ground below, blurred by its roughness.
    if (metal > 0.0) {
        vec3 r = reflect(-v, n);
        vec3 env = textureLod(uEnv, r, rough * 5.0).rgb;
        // Half its colour only: iron under a blue sky is still grey.
        env = mix(env, vec3(dot(env, vec3(0.2126, 0.7152, 0.0722))), 0.6) + uSkyLight * smoothstep(-0.35, 0.35, r.y);
        color += env * specColor * (0.6 + 0.8 * gloss);
    }

    // Torches: warm light that falls off with distance (on grass and leaves from the vertices).
    if (MAT == 3 || MAT == 4) {
        color += diffuseColor * vTorch * ao;
    } else if (MAT != 5) {
        for (int i = 0; i < 4; i++) {
            if (i >= uLightCount) break;
            vec3 toL = uLightPos[i].xyz - vWorld;
            float reach = uLightPos[i].w;
            float d2 = dot(toL, toL);
            if (d2 >= reach * reach) continue;
            float d = sqrt(d2);
            vec3 l = toL / max(d, 0.001);
            float fall = 1.0 - d / reach;
            fall = fall * fall / (1.0 + d2 * 0.35);
            color += diffuseColor * uLightColor[i] * max(dot(n, l), 0.0) * fall * ao;
            if (!dull) color += uLightColor[i] * fall * pow(max(dot(n, normalize(l + v)), 0.0001), shine) * gloss * (specColor + (1.0 - specColor) * fres) * 2.0;
        }
    }

    // A rim of light from the sky keeps the figures apart from what is behind them.
    float rim = 1.0 - max(dot(n, v), 0.0);
    rim = rim * rim * rim;
    float rimK = MAT == 9 || MAT == 8 || MAT == 10 ? 0.5 : 0.12;
    color += uRim * rim * rimK * ao * max(n.y * 0.5 + 0.6, 0.0);

    color = color * vAir.a + vAir.rgb;

    float alpha = ALPHA;
    if (MAT == 7) {
        float f = pow(1.0 - max(dot(n, v), 0.0), 2.0);
        color = color + vec3(0.12, 0.2, 0.3) + f * 0.4;
        alpha = clamp(ALPHA + f * 0.5, 0.0, 0.9);
    }
    frag = vec4(tone(color), alpha);
}
"""

    const val SHADOW_VERTEX = """#version 300 es
layout(location = 0) in vec3 aPos;
uniform mat4 uLightVP;
void main() {
    gl_Position = uLightVP * vec4(aPos, 1.0);
}
"""

    /** The same for the copies of [FIGURE_VERTEX]. */
    const val SHADOW_MOVING_VERTEX = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 4) in vec4 iRow0;
layout(location = 5) in vec4 iRow1;
layout(location = 6) in vec4 iRow2;
uniform mat4 uLightVP;
void main() {
    vec4 p = vec4(aPos, 1.0);
    gl_Position = uLightVP * vec4(dot(iRow0, p), dot(iRow1, p), dot(iRow2, p), 1.0);
}
"""

    const val SHADOW_FRAGMENT = """#version 300 es
precision mediump float;
out vec4 frag;
void main() { frag = vec4(1.0); }
"""

    /** The sky: one triangle over the whole screen, each pixel's direction from the camera. */
    const val SKY_VERTEX = """#version 300 es
out vec2 vNdc;
void main() {
    vec2 p = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2)) * 2.0 - 1.0;
    vNdc = p;
    gl_Position = vec4(p, 0.9999, 1.0);
}
"""

    const val SKY_FRAGMENT = """#version 300 es
precision highp float;
in vec2 vNdc;
out vec4 frag;
uniform mat4 uInvViewProj;
uniform vec3 uCamPos;
uniform float uStars;
uniform vec3 uCloud;
uniform vec3 uCloudShade;
uniform mediump sampler2D uClouds;
""" + SKY + TONE + """
// Stars: one in some cells of a grid over the sky, twinkling.
float stars(vec3 d, float cells, float seed) {
    vec2 p = vec2(atan(d.x, -d.z), asin(clamp(d.y, -1.0, 1.0))) * cells;
    vec2 cell = floor(p);
    float h = hash2(cell + seed);
    if (h < 0.93) return 0.0;
    vec2 at = vec2(hash2(cell + seed + 1.7), hash2(cell + seed + 4.3)) * 0.8 + 0.1;
    float r = length(fract(p) - at);
    float size = 0.04 + 0.1 * hash2(cell + seed + 9.1);
    float tw = 0.65 + 0.35 * sin(uTime * (1.0 + 3.0 * h) + h * 50.0);
    return smoothstep(size, 0.0, r) * (h - 0.93) / 0.07 * tw;
}

void main() {
    vec4 far = uInvViewProj * vec4(vNdc, 1.0, 1.0);
    vec3 d = normalize(far.xyz / far.w - uCamPos);
    vec3 c = skyColor(d);
    if (d.y > 0.0) {
        float fade = smoothstep(0.0, 0.12, d.y);
        if (uStars > 0.0) c += vec3(0.85, 0.9, 1.0) * (stars(d, 160.0, 0.0) * 1.2 + stars(d, 90.0, 31.0) * 2.0) * fade * uStars;
        // The low sun.
        if (uDisc > 0.0) c += uGlow * 9.0 * smoothstep(cos(uDisc), cos(uDisc * 0.86), dot(d, uGlowDir.xyz));
        // Heaped clouds drifting by; fine noise frays their edges, which the picture is too coarse for.
        vec2 at = vec2(atan(d.x, -d.z) * 0.63661977 + uTime * 0.0004, asin(d.y) / 0.7);
        if (at.y < 1.0) {
            vec2 cl = textureLod(uClouds, at, 0.0).rg;
            if (cl.g > 0.0) {
                float fray = noise2(at * vec2(420.0, 190.0)) - 0.5;
                float a = clamp(cl.g + fray * 2.0 * cl.g * (1.0 - cl.g), 0.0, 1.0) * smoothstep(0.0, 0.05, d.y);
                // Far clouds fade into the haze.
                vec3 body = mix(uCloudShade, uCloud, clamp(cl.r + fray * 0.1, 0.0, 1.0));
                c = mix(c, body, a * (0.35 + 0.65 * smoothstep(0.02, 0.2, d.y)));
            }
        }
    }
    frag = vec4(tone(c), 1.0);
}
"""

    /** Sparks, flames, smoke, mist and glints: round soft points, [aSize] metres across. */
    const val POINT_VERTEX = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in float aSize;
layout(location = 2) in vec4 aColor;
uniform mat4 uViewProj;
uniform float uPointScale;
out vec4 vColor;
void main() {
    gl_Position = uViewProj * vec4(aPos, 1.0);
    gl_PointSize = max(1.0, aSize * uPointScale / gl_Position.w);
    vColor = aColor;
}
"""

    const val POINT_FRAGMENT = """#version 300 es
precision mediump float;
in vec4 vColor;
out vec4 frag;
void main() {
    float d = length(gl_PointCoord - 0.5) * 2.0;
    float a = vColor.a * pow(clamp(1.0 - d, 0.0, 1.0), 1.6);
    frag = vec4(vColor.rgb * a, a);
}
"""
}
