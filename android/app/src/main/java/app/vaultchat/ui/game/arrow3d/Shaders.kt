package app.vaultchat.ui.game.arrow3d

/**
 * The GPU programs of the 3D Arrow Duel (owner 2026-12-10, "Realistic 3D"; bright daylight since the owner's
 * picture of 2026-12-24) and, since 2026-12-24, of the 3D Jet Duel (each world's light and sky: [Look3d]), GLSL ES 3.00 (OpenGL ES 3.0).
 * Original shading written for these games: sunlight with soft shadows from a
 * shadow map, warm flickering torch light, a starry sky that the distance and a low mist fade into, and brick, soil and
 * grass detail made from noise (no image files).
 */
object Shaders {
    /** Materials: how [LIT_FRAGMENT] shades a surface (the uMaterial uniform). */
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
float noise2(vec2 p) {
    vec2 i = floor(p);
    vec2 f = fract(p);
    vec2 u = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash2(i), hash2(i + vec2(1.0, 0.0)), u.x), mix(hash2(i + vec2(0.0, 1.0)), hash2(i + vec2(1.0, 1.0)), u.x), u.y);
}

vec3 skyColor(vec3 d) {
    float h = clamp(d.y, -0.2, 1.0);
    vec3 c = mix(uHorizon, uMid, smoothstep(0.0, 0.18, h));
    c = mix(c, uZenith, smoothstep(0.18, 0.85, h));
    float s = max(dot(d, uGlowDir.xyz), 0.0);
    c += uGlow * pow(s, uGlowDir.w);
    if (h < 0.0) c = mix(c, uBelow, smoothstep(0.0, -0.2, h));
    return c;
}
"""

    /** Filmic tone curve (an ACES fit) and the screen's gamma. */
    private const val TONE = """
vec3 tone(vec3 c) {
    c *= 1.1;
    vec3 t = clamp((c * (2.51 * c + 0.03)) / (c * (2.43 * c + 0.59) + 0.14), 0.0, 1.0);
    return pow(t, vec3(1.0 / 2.2));
}
"""

    const val LIT_VERTEX = """#version 300 es
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec3 aColor;
layout(location = 3) in float aAux;
uniform mat4 uModel;
uniform mat3 uNormalMat;
uniform mat4 uViewProj;
uniform mat4 uLightVP;
uniform int uMaterial;
uniform float uTime;
out vec3 vWorld;
out vec3 vNormal;
out vec3 vColor;
out vec4 vLight;
out float vAux;
void main() {
    vec4 w = uModel * vec4(aPos, 1.0);
    if (uMaterial == 3) {
        // Grass sways in gusts, the tips most.
        float k = aAux * aAux;
        float gust = sin(uTime * 1.3 + w.x * 0.21 + w.z * 0.13) * 0.5 + 0.5;
        float s = sin(uTime * 2.3 + w.x * 0.9 + w.z * 1.7) * (0.35 + gust * 0.65);
        w.x += s * 0.14 * k;
        w.z += s * 0.05 * k;
    } else if (uMaterial == 4) {
        w.xyz += aNormal * sin(uTime * 1.6 + w.x * 0.7 + w.y * 1.3) * 0.04;
    }
    vWorld = w.xyz;
    vNormal = normalize(uNormalMat * aNormal);
    vColor = aColor;
    vAux = aAux;
    vLight = uLightVP * w;
    gl_Position = uViewProj * w;
}
"""

    const val LIT_FRAGMENT = """#version 300 es
precision highp float;
precision highp int;
precision highp sampler2DShadow;
in vec3 vWorld;
in vec3 vNormal;
in vec3 vColor;
in vec4 vLight;
in float vAux;
out vec4 frag;
uniform vec3 uBase;
uniform float uRough;
uniform float uAlpha;
uniform int uMaterial;
uniform vec3 uSunColor;
uniform vec3 uCamPos;
uniform float uFog;
uniform sampler2DShadow uShadow;
uniform float uShadowTexel;
// Torches: xyz and reach in metres; colour already scaled by its flicker.
uniform vec4 uLightPos[4];
uniform vec3 uLightColor[4];
uniform int uLightCount;
uniform vec3 uSkyLight;
uniform vec3 uGroundLight;
uniform vec3 uRim;
uniform vec3 uMist;
""" + SKY + TONE + """
float hash3(vec3 p) { return fract(sin(dot(p, vec3(127.1, 311.7, 74.7))) * 43758.5453); }
float noise3(vec3 p) {
    vec3 i = floor(p);
    vec3 f = fract(p);
    vec3 u = f * f * (3.0 - 2.0 * f);
    float a = mix(mix(hash3(i), hash3(i + vec3(1, 0, 0)), u.x), mix(hash3(i + vec3(0, 1, 0)), hash3(i + vec3(1, 1, 0)), u.x), u.y);
    float b = mix(mix(hash3(i + vec3(0, 0, 1)), hash3(i + vec3(1, 0, 1)), u.x), mix(hash3(i + vec3(0, 1, 1)), hash3(i + vec3(1, 1, 1)), u.x), u.y);
    return mix(a, b, u.z);
}
float fbm2(vec2 p) { return noise2(p) * 0.55 + noise2(p * 2.07) * 0.3 + noise2(p * 4.2) * 0.15; }

float shadowAt(float ndl) {
    vec3 p = vLight.xyz / vLight.w * 0.5 + 0.5;
    if (p.x <= 0.0 || p.x >= 1.0 || p.y <= 0.0 || p.y >= 1.0 || p.z >= 1.0) return 1.0;
    float bias = 0.0008 + 0.0025 * (1.0 - ndl);
    float t = uShadowTexel;
    float s = texture(uShadow, vec3(p.xy + vec2(-t, -t), p.z - bias));
    s += texture(uShadow, vec3(p.xy + vec2(t, -t), p.z - bias));
    s += texture(uShadow, vec3(p.xy + vec2(-t, t), p.z - bias));
    s += texture(uShadow, vec3(p.xy + vec2(t, t), p.z - bias));
    return s * 0.25;
}

// Stone blocks in rows on the walls, flagstones on top: 1 on a stone, 0 in the mortar; id names the stone.
float bricks(vec3 n, out vec2 id, out vec2 edge) {
    vec3 an = abs(n);
    vec2 uv;
    vec2 size;
    if (an.y > 0.7) {
        uv = vWorld.xz;
        size = vec2(0.62, 0.5);
    } else {
        uv = vec2(an.x > an.z ? vWorld.z : vWorld.x, vWorld.y);
        size = vec2(0.64, 0.34);
    }
    float row = floor(uv.y / size.y);
    float col = uv.x / size.x + row * 0.5 + hash2(vec2(row, 7.0)) * 0.3;
    id = vec2(floor(col), row);
    vec2 f = vec2(fract(col), fract(uv.y / size.y));
    edge = min(f, 1.0 - f) * size;
    float d = min(edge.x, edge.y);
    return smoothstep(0.008, 0.026, d + (noise2(uv * 11.0) - 0.5) * 0.012);
}

void main() {
    vec3 n = normalize(vNormal);
    if (!gl_FrontFacing && uMaterial != 3 && uMaterial != 4) n = -n;
    vec3 v = normalize(uCamPos - vWorld);
    vec3 albedo = pow(uBase * vColor, vec3(2.2));
    float rough = uRough;
    float ao = 1.0;
    float translucent = 0.0;
    float metal = 0.0;

    if (uMaterial == 6) {
        frag = vec4(tone(albedo * 4.0), uAlpha);
        return;
    }
    if (uMaterial == 1) {
        // Old castle stone: blocks of slightly different greys, dark mortar, chipped faces.
        vec2 id;
        vec2 edge;
        float stone = bricks(n, id, edge);
        float tint = 0.65 + 0.5 * hash2(id + 3.1);
        float grain = noise3(vWorld * 9.0);
        albedo *= tint * (0.88 + 0.2 * grain) * mix(0.2, 1.0, stone);
        // Rounded block edges catch the light.
        float bevel = 1.0 - smoothstep(0.0, 0.06, min(edge.x, edge.y));
        n = normalize(n + (vec3(noise3(vWorld * 5.0), grain, noise3(vWorld * 5.0 + 9.0)) - 0.5) * 0.35 * stone);
        ao = mix(0.55, 1.0, stone) * (1.0 - bevel * 0.2);
        rough = 0.9;
    } else if (uMaterial == 2) {
        // Bare, stony soil with dark grass in patches (the big patches are in vColor).
        float q = fbm2(vWorld.xz * 0.9 + 7.0);
        float speck = noise2(vWorld.xz * 9.0);
        albedo *= (0.75 + 0.45 * q) * (0.85 + 0.3 * speck);
        rough = 0.95;
    } else if (uMaterial == 3) {
        ao = mix(0.3, 1.0, vAux);
        translucent = 0.3 * vAux;
        rough = 0.7;
    } else if (uMaterial == 4) {
        float leaf = noise3(vWorld * 6.0);
        albedo *= 0.7 + 0.5 * leaf;
        ao = 0.6 + 0.4 * leaf;
        translucent = 0.3;
        rough = 0.8;
    } else if (uMaterial == 10) {
        metal = 1.0;
    } else if (uMaterial == 11) {
        // Planks, with the grain along them.
        vec3 an = abs(n);
        vec2 uv = an.x > 0.6 ? vWorld.zy : (an.y > 0.6 ? vWorld.xz : vWorld.xy);
        float plank = uv.y / 0.3;
        float id = floor(plank);
        float gap = min(fract(plank), 1.0 - fract(plank)) * 0.3;
        float grain = noise2(vec2(uv.x * 1.6 + id * 7.3, uv.y * 26.0));
        albedo *= (0.72 + 0.35 * hash2(vec2(id, 3.0))) * (0.8 + 0.35 * grain) * mix(0.3, 1.0, smoothstep(0.004, 0.02, gap));
        rough = 0.75;
    } else if (uMaterial == 12) {
        float big = noise3(vWorld * vec3(0.7, 1.1, 0.7));
        float fine = noise3(vWorld * 5.0);
        float layer = noise2(vec2(vWorld.y * 5.0 + big * 2.5, 3.0));
        albedo *= (0.6 + 0.5 * big) * (0.78 + 0.34 * layer) * (0.85 + 0.25 * fine);
        n = normalize(n + (vec3(noise3(vWorld * 3.0), noise3(vWorld * 3.0 + 5.0), noise3(vWorld * 3.0 + 9.0)) - 0.5) * 0.55 * (1.0 - smoothstep(0.7, 0.95, n.y)));
        float moss = smoothstep(0.55, 0.85, n.y + (fine - 0.5) * 0.4);
        albedo = mix(albedo, vec3(0.075, 0.17, 0.035) * (0.6 + 0.8 * noise2(vWorld.xz * 6.0)), moss);
        rough = 0.92;
    } else if (uMaterial == 13) {
        // Still water: the sky in it, broken by small waves, brighter the flatter one looks at it.
        float wx = noise2(vWorld.xz * vec2(0.35, 1.1) + vec2(uTime * 0.25, uTime * 0.12)) - 0.5;
        float wz = noise2(vWorld.xz * vec2(0.9, 2.3) - vec2(uTime * 0.18, uTime * 0.3)) - 0.5;
        n = normalize(vec3(wx * 0.10, 1.0, (wx + wz) * 0.09));
        vec3 r = reflect(-v, n);
        r.y = abs(r.y);
        float f = 0.12 + 0.88 * pow(1.0 - max(dot(n, v), 0.0), 3.0);
        vec3 w = mix(albedo, skyColor(normalize(r)), f);
        w += uGlow * 1.6 * pow(max(dot(r, uGlowDir.xyz), 0.0), 220.0);
        vec3 far = vWorld - uCamPos;
        w = mix(w, skyColor(normalize(far)), 1.0 - exp(-length(far) * uFog));
        frag = vec4(tone(w), uAlpha);
        return;
    }

    // Sunlight, with shadows.
    float ndl = dot(n, uSunDir);
    float sh = uMaterial == 5 ? 1.0 : shadowAt(max(ndl, 0.0));
    float diffuseTerm = max(ndl, 0.0);
    if (uMaterial == 8) diffuseTerm = max((ndl + 0.35) / 1.35, 0.0);
    vec3 diffuseColor = albedo * (1.0 - metal * 0.85);
    vec3 color = diffuseColor * uSunColor * sh * diffuseTerm;
    color += albedo * uSunColor * sh * translucent * max(-ndl, 0.0);
    // The sky's light from above, the ground's from below.
    color += diffuseColor * mix(uGroundLight, uSkyLight, n.y * 0.5 + 0.5) * ao;
    vec3 h = normalize(uSunDir + v);
    float gloss = 1.0 - rough;
    vec3 specColor = mix(vec3(0.04), albedo, metal);
    float fres = pow(1.0 - max(dot(h, v), 0.0), 5.0);
    float spec = pow(max(dot(n, h), 0.0), mix(8.0, 220.0, gloss * gloss));
    color += uSunColor * sh * spec * gloss * max(ndl, 0.0) * (specColor + (1.0 - specColor) * fres) * 3.0;

    // Metal mirrors the sky above and the ground below.
    if (metal > 0.0) {
        vec3 r = reflect(-v, n);
        vec3 env = mix(uGroundLight * 1.5, skyColor(r) + uSkyLight, smoothstep(-0.35, 0.35, r.y));
        color += env * specColor * (0.6 + 0.8 * gloss);
    }

    // Torches: warm light that falls off with distance.
    for (int i = 0; i < 4; i++) {
        if (i >= uLightCount) break;
        vec3 toL = uLightPos[i].xyz - vWorld;
        float d = length(toL);
        vec3 l = toL / max(d, 1e-4);
        float reach = uLightPos[i].w;
        float fall = clamp(1.0 - d / reach, 0.0, 1.0);
        fall = fall * fall / (1.0 + d * d * 0.35);
        float nl = max(dot(n, l), 0.0);
        if (uMaterial == 3 || uMaterial == 4) nl = 0.35 + 0.65 * nl;
        color += diffuseColor * uLightColor[i] * nl * fall * ao;
        vec3 hl = normalize(l + v);
        color += uLightColor[i] * fall * pow(max(dot(n, hl), 0.0), mix(8.0, 220.0, gloss * gloss)) * gloss * (specColor + (1.0 - specColor) * fres) * 2.0;
    }

    // A rim of light from the sky keeps the figures apart from what is behind them.
    float rim = pow(1.0 - max(dot(n, v), 0.0), 3.0);
    float rimK = uMaterial == 9 || uMaterial == 8 || uMaterial == 10 ? 0.5 : 0.12;
    color += uRim * rim * rimK * ao * max(n.y * 0.5 + 0.6, 0.0);

    // The air: far things fade into the sky, and a mist lies low in the valley.
    vec3 toPoint = vWorld - uCamPos;
    float dist = length(toPoint);
    float fog = 1.0 - exp(-dist * uFog * (uMaterial == 5 ? 2.0 : 1.0));
    color = mix(color, skyColor(normalize(toPoint)), clamp(fog, 0.0, 1.0));
    float mist = exp(-max(vWorld.y + 1.0, 0.0) * 0.12) * smoothstep(30.0, 160.0, dist);
    color = mix(color, uMist, clamp(mist * 0.75, 0.0, 1.0));

    float alpha = uAlpha;
    if (uMaterial == 7) {
        float f = pow(1.0 - max(dot(n, v), 0.0), 2.0);
        color = color + vec3(0.12, 0.2, 0.3) + f * 0.4;
        alpha = clamp(uAlpha + f * 0.5, 0.0, 0.9);
    }
    frag = vec4(tone(color), alpha);
}
"""

    const val SHADOW_VERTEX = """#version 300 es
layout(location = 0) in vec3 aPos;
uniform mat4 uModel;
uniform mat4 uLightVP;
void main() {
    gl_Position = uLightVP * uModel * vec4(aPos, 1.0);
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
        float s = stars(d, 160.0, 0.0) * 1.2 + stars(d, 90.0, 31.0) * 2.0;
        c += vec3(0.85, 0.9, 1.0) * s * fade * uStars;
        // The low sun.
        if (uDisc > 0.0) c += uGlow * 9.0 * smoothstep(cos(uDisc), cos(uDisc * 0.86), dot(d, uGlowDir.xyz));
        // Thin cloud drifting low.
        vec2 p = d.xz / max(d.y, 0.02) * 0.6 + vec2(uTime * 0.003, 0.0);
        float cl = noise2(p * 1.3) * 0.55 + noise2(p * 2.9) * 0.3 + noise2(p * 6.1) * 0.15;
        cl = smoothstep(0.55, 0.85, cl) * smoothstep(0.02, 0.2, d.y) * (1.0 - smoothstep(0.35, 0.7, d.y));
        c = mix(c, uCloud, cl * 0.6);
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
