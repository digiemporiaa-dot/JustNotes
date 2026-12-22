package app.vaultchat.ui.wellness.body3d

/** The GPU programs of the 3D body (D-37): GLSL ES 3.00, the same text on the phone and in the WebGL preview. */
internal object BodyShaders {
    // What a [BodyDraw] is made of.
    const val GLASS = 0
    const val WATER = 1
    const val ORGAN = 2
    const val VESSEL = 3
    const val SOLID = 4
    const val TUMBLER = 5
    const val POUR = 6

    const val SPOTS = 6

    private const val HEAD = "#version 300 es\nprecision highp float;\nprecision highp int;\n"

    /** Shared by the background and the figure: the room's colour in a direction on the screen. */
    private const val COMMON = """
float hash(vec2 p) { return fract(sin(dot(p, vec2(127.1, 311.7))) * 43758.5453); }
float noise(vec2 p) {
    vec2 i = floor(p); vec2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y);
}
"""

    const val BACK_VERTEX = HEAD + """
out vec2 vUv;
void main() {
    vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
    vUv = p * 0.5 + 0.5;
    gl_Position = vec4(p, 0.9999, 1.0);
}
"""

    /** A dark room lit softly behind the figure, with slow light ripples (water) or a slow glow (medicine). */
    const val BACK_FRAGMENT = HEAD + COMMON + """
in vec2 vUv;
out vec4 frag;
uniform vec3 uTop;
uniform vec3 uBottom;
uniform vec3 uAccent;
uniform vec2 uCentre;
uniform float uAspect;
uniform float uTime;
uniform float uRipple;
uniform float uPulse;
void main() {
    vec2 q = (vUv - uCentre) * vec2(uAspect, 1.0);
    vec3 c = mix(uBottom, uTop, smoothstep(0.0, 1.0, vUv.y));
    float d = length(q * vec2(1.35, 0.8));
    c += uAccent * (0.30 + 0.25 * uPulse) * exp(-d * d * 7.0);
    // Light falling through water: two sheets of moving ripples.
    vec2 r = q * vec2(9.0, 6.0) + vec2(q.y * 2.0, 0.0);
    float a = noise(r + vec2(uTime * 0.22, uTime * 0.13));
    float b = noise(r * 2.3 - vec2(uTime * 0.17, uTime * 0.25) + a * 1.5);
    float net = pow(1.0 - abs(a * 0.9 + b * 1.1 - 1.0), 5.0);
    c += uAccent * net * 0.07 * uRipple * smoothstep(0.0, 0.9, vUv.y) * smoothstep(1.1, 0.1, d);
    c *= 1.0 - 0.35 * smoothstep(0.5, 1.2, length((vUv - vec2(0.5, 0.55)) * vec2(1.0, 0.9)) * 1.3);
    c += (hash(gl_FragCoord.xy) - 0.5) / 160.0;
    frag = vec4(c, 1.0);
}
"""

    const val VERTEX = HEAD + """
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec3 aColor;
layout(location = 3) in float aAux;
uniform mat4 uViewProj;
uniform mat4 uModel;
uniform mat3 uNormalMat;
uniform float uInset;
uniform float uTime;
uniform float uBeat;
uniform int uMaterial;
out vec3 vWorld;
out vec3 vNormal;
out float vAux;
void main() {
    vec3 n = normalize(uNormalMat * aNormal);
    vec4 w = uModel * vec4(aPos - aNormal * uInset, 1.0);
    // Breathing: the chest rises and falls a little.
    float chest = exp(-pow((w.y - 1.32) / 0.13, 2.0)) * step(abs(w.x), 0.2);
    if (uMaterial <= 3) w.z += chest * 0.0045 * sin(uTime * 1.5) * sign(w.z + 0.01);
    vWorld = w.xyz;
    vNormal = n;
    vAux = aAux;
    gl_Position = uViewProj * w;
}
"""

    const val FRAGMENT = HEAD + COMMON + """
in vec3 vWorld;
in vec3 vNormal;
in float vAux;
out vec4 frag;
uniform int uMaterial;
uniform vec3 uColor;
uniform float uAlpha;
uniform vec3 uCamPos;
uniform vec3 uAccent;
uniform float uTime;
uniform float uBeat;
uniform float uLevel;
uniform float uSlosh;
uniform float uWave;
uniform float uWaveGlow;
uniform float uFlow;
uniform float uGlow;
uniform vec4 uSpots[6];
uniform vec3 uSpotColor[6];

/** The water's surface at (x, z): slow waves, and larger ones just after a drink. */
float surface(vec2 p) {
    float w = 0.0016 * sin(p.x * 34.0 + uTime * 2.1) + 0.0012 * sin(p.y * 41.0 - uTime * 1.7);
    w += uSlosh * (0.016 * sin(p.x * 13.0 + uTime * 7.5) + 0.007 * sin(p.y * 24.0 + p.x * 9.0 - uTime * 10.0));
    return uLevel + w;
}

/** Glow of the places that hurt (red) or have healed (green), and the healing wave passing through [p]. */
vec3 marks(vec3 p, float sharp) {
    vec3 c = vec3(0.0);
    for (int i = 0; i < 6; i++) {
        vec3 d = p - uSpots[i].xyz;
        c += uSpotColor[i] * uSpots[i].w * exp(-dot(d, d) * sharp);
    }
    float r = length(p - vec3(0.045, 1.15, 0.022));
    float band = exp(-pow((r - uWave) / 0.055, 2.0)) + 0.35 * exp(-pow((r - uWave + 0.12) / 0.1, 2.0));
    return c + uAccent * band * uWaveGlow;
}

void main() {
    vec3 v = normalize(uCamPos - vWorld);
    vec3 n = normalize(vNormal);
    bool back = !gl_FrontFacing;
    if (back) n = -n;
    float ndv = clamp(dot(n, v), 0.0, 1.0);
    vec3 key = normalize(vec3(-0.45, 0.75, 0.65));
    vec3 fill = normalize(vec3(0.85, 0.2, 0.25));
    vec3 hk = normalize(key + v);
    vec3 hf = normalize(fill + v);

    if (uMaterial == 0) {
        // Clear glass skin: hardly there from the front, bright along its edge.
        float edge = pow(1.0 - ndv, 2.6);
        float spec = pow(max(dot(n, hk), 0.0), 150.0) * 0.5 + pow(max(dot(n, hf), 0.0), 60.0) * 0.2;
        vec3 rim = mix(uColor, vec3(1.0), 0.35 * edge);
        vec3 glow = marks(vWorld, 95.0) * (0.30 + 0.70 * ndv);
        float soft = 0.05 + 0.05 * max(dot(n, key), 0.0);
        if (back) {
            frag = vec4(rim * edge * 0.35, edge * 0.12);
            return;
        }
        vec3 c = rim * (edge * 0.95 + soft) + vec3(spec) + glow * 0.75 + uAccent * uFlow * (0.07 + 0.35 * edge);
        float a = clamp(edge * 0.55 + soft + spec * 0.6 + dot(glow, vec3(0.16)), 0.0, 1.0);
        frag = vec4(c * uAlpha, a * uAlpha);
        return;
    }
    if (uMaterial == 1) {
        float top = surface(vWorld.xz);
        if (vWorld.y > top) discard;
        if (back) {
            // Seen from above through the opening: the surface itself.
            float shine = 0.55 + 0.45 * noise(vWorld.xz * 60.0 + uTime * 1.3);
            frag = vec4(mix(uColor, vec3(1.0), 0.45) * shine * 0.8, 0.8);
            return;
        }
        float depth = clamp((top - vWorld.y) / 1.7, 0.0, 1.0);
        vec3 deep = uColor * vec3(0.16, 0.42, 0.78);
        vec3 c = mix(uColor * vec3(0.72, 0.95, 1.0), deep, sqrt(depth) * 0.85);
        c *= 0.62 + 0.42 * max(dot(n, key), 0.0) + 0.16 * n.y;
        // Light through the waves, dancing on the inside.
        vec2 r = vec2(atan(vWorld.x, vWorld.z + 0.2) * 5.0, vWorld.y * 9.0);
        float a = noise(r + vec2(uTime * 0.5, -uTime * 0.7));
        float b = noise(r * 1.9 - vec2(uTime * 0.6, uTime * 0.4) + a);
        c += vec3(0.45, 0.85, 1.0) * pow(1.0 - abs(a + b - 1.0), 9.0) * 0.30 * (1.0 - depth * 0.6);
        // A bright line where the water ends.
        c += vec3(0.75, 0.95, 1.0) * exp(-(top - vWorld.y) * 170.0) * 0.8;
        c += vec3(1.0) * pow(max(dot(n, hk), 0.0), 60.0) * 0.45;
        c += uColor * pow(1.0 - ndv, 2.5) * 0.5;
        frag = vec4(c * uAlpha, uAlpha);
        return;
    }
    if (uMaterial == 2) {
        // Organs: soft, lit from within; the heart ([uBeat]) and the stomach ([uGlow]) brighten.
        float edge = pow(1.0 - ndv, 1.7);
        float light = 0.35 + 0.65 * max(dot(n, key), 0.0);
        vec3 c = uColor * (light * 0.75 + edge * 0.9 + uGlow * 1.3);
        c += marks(vWorld, 70.0) * 0.55 + vec3(1.0) * pow(max(dot(n, hk), 0.0), 45.0) * 0.22;
        float a = clamp(uAlpha * (0.45 + 0.55 * edge) + uGlow * 0.3, 0.0, 1.0);
        frag = vec4(c * a, a);
        return;
    }
    if (uMaterial == 3) {
        // Vessels: pulses run outwards from the heart.
        float s = vAux * 5.0 - uTime * 1.1;
        float pulse = pow(0.5 + 0.5 * cos(s * 6.2832), 14.0);
        float r = length(vWorld - vec3(0.045, 1.15, 0.022));
        float healed = smoothstep(uWave + 0.05, uWave - 0.05, r) * uWaveGlow;
        vec3 c = mix(uColor, uAccent, clamp(uFlow + healed, 0.0, 1.0));
        float power = 0.30 + pulse * (0.75 + 0.6 * uFlow) + healed * 0.7;
        c = c * power + marks(vWorld, 70.0) * 0.4;
        float a = clamp(uAlpha * (0.35 + power * 0.4), 0.0, 1.0);
        frag = vec4(c * a, a * 0.6);
        return;
    }
    if (uMaterial == 4) {
        float light = 0.42 + 0.58 * max(dot(n, key), 0.0) + 0.18 * max(dot(n, fill), 0.0);
        vec3 c = uColor * light + vec3(1.0) * pow(max(dot(n, hk), 0.0), 70.0) * 0.8 + uColor * pow(1.0 - ndv, 3.0) * 0.6;
        c += uColor * uGlow;
        frag = vec4(c * uAlpha, uAlpha);
        return;
    }
    if (uMaterial == 5) {
        float edge = pow(1.0 - ndv, 2.0);
        float spec = pow(max(dot(n, hk), 0.0), 60.0) + 0.5 * pow(max(dot(n, hf), 0.0), 40.0);
        float a = clamp(0.07 + edge * 0.55 + spec, 0.0, 1.0) * uAlpha;
        frag = vec4(mix(vec3(0.75, 0.92, 1.0), vec3(1.0), spec) * a, a);
        return;
    }
    // Water pouring, and water in the glass.
    float edge = pow(1.0 - ndv, 2.0);
    vec3 c = uColor * (0.75 + 0.35 * max(dot(n, key), 0.0)) + vec3(1.0) * (pow(max(dot(n, hk), 0.0), 40.0) * 0.9 + edge * 0.35);
    float a = uAlpha * (0.62 + 0.38 * edge);
    frag = vec4(c * a, a);
}
"""

    const val POINT_VERTEX = HEAD + """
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

    /** Soft light; [aColor].a below 0 draws a bubble (a ring with a glint) instead. */
    const val POINT_FRAGMENT = HEAD + """
in vec4 vColor;
out vec4 frag;
void main() {
    vec2 p = gl_PointCoord * 2.0 - 1.0;
    float r = length(p);
    if (r > 1.0) discard;
    if (vColor.a < 0.0) {
        float ring = smoothstep(0.55, 0.9, r) * smoothstep(1.0, 0.92, r);
        float glint = smoothstep(0.35, 0.0, length(p - vec2(-0.35, -0.4)));
        float a = (ring * 0.75 + glint * 0.9 + 0.08) * -vColor.a;
        frag = vec4(vColor.rgb * a, a * 0.7);
        return;
    }
    float s = pow(1.0 - r, 2.0);
    float a = (s + 0.6 * pow(1.0 - r, 8.0)) * vColor.a;
    frag = vec4(vColor.rgb * a, a * 0.25);
}
"""
}
