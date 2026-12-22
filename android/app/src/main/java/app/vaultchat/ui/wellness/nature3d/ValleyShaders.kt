package app.vaultchat.ui.wellness.nature3d

/** The GPU programs of the sunrise valley (D-38): GLSL ES 3.00, the same text on the phone and in the WebGL preview. */
internal object ValleyShaders {
    const val LAND = 0
    const val TREE = 1
    const val GRASS = 2
    const val FLOWER = 3
    const val BIRD = 4

    private const val HEAD = "#version 300 es\nprecision highp float;\nprecision highp int;\n"

    /** The sky in a direction, from night (uDay 0) over sunrise to day (1); the air between things takes its colour from it. */
    private const val SKY = """
uniform float uDay;
uniform float uTime;
uniform vec3 uSun;
float hash(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
float noise(vec2 p) {
    vec2 i = floor(p); vec2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y);
}
float fbm(vec2 p) { float s = 0.0; float a = 0.5; for (int i = 0; i < 5; i++) { s += a * noise(p); p = p * 2.03 + vec2(17.3, 9.1); a *= 0.5; } return s; }
float dawn() { return smoothstep(0.02, 0.42, uDay); }
float noon() { return smoothstep(0.5, 1.0, uDay); }
vec3 air(vec3 d) {
    float up = clamp(d.y, 0.0, 1.0);
    float near = clamp(dot(normalize(vec3(d.x, 0.0, d.z)), normalize(vec3(uSun.x, 0.0, uSun.z))) * 0.5 + 0.5, 0.0, 1.0);
    near = pow(near, 9.0);
    vec3 night = mix(vec3(0.030, 0.045, 0.105), vec3(0.006, 0.011, 0.040), pow(up, 0.45));
    vec3 low = mix(vec3(0.40, 0.23, 0.33), mix(vec3(0.72, 0.36, 0.26), vec3(1.15, 0.50, 0.17), smoothstep(0.3, 0.6, uDay)), near);
    vec3 rise = mix(low, vec3(0.46, 0.26, 0.38), smoothstep(0.02, 0.30, up));
    rise = mix(rise, vec3(0.085, 0.135, 0.34), smoothstep(0.16, 0.75, up));
    vec3 day = mix(mix(vec3(0.47, 0.66, 0.84), vec3(0.86, 0.74, 0.55), near * 0.7), vec3(0.055, 0.22, 0.60), pow(up, 0.48));
    return mix(mix(night, rise, dawn()), day, noon());
}
vec3 sunColor() { return mix(vec3(1.25, 0.42, 0.13), vec3(1.12, 0.96, 0.74), noon()) * smoothstep(0.12, 0.55, uDay); }
vec3 sky(vec3 d) {
    vec3 c = air(d);
    float a = max(dot(d, uSun), 0.0);
    c += sunColor() * (0.45 * pow(a, 40.0) + 0.8 * pow(a, 420.0)) * (1.0 - 0.72 * noon());
    c += sunColor() * 14.0 * smoothstep(0.99930, 0.99965, a);
    if (d.y > 0.0) {
        // Stars, going out with the first light.
        float stars = (1.0 - smoothstep(0.0, 0.40, uDay));
        if (stars > 0.0) {
            vec2 g = vec2(atan(d.x, -d.z), d.y) * 70.0;
            vec2 id = floor(g);
            float h = hash(id);
            vec2 o = fract(g) - 0.5 - 0.6 * (vec2(hash(id + 3.1), hash(id + 7.7)) - 0.5);
            float s = smoothstep(0.90, 1.0, h) * exp(-dot(o * vec2(1.0, 0.62), o * vec2(1.0, 0.62)) * (260.0 - 190.0 * hash(id + 1.7)));
            c += vec3(0.85, 0.92, 1.0) * s * 2.2 * (0.65 + 0.35 * sin(uTime * (1.5 + 3.0 * h) + h * 90.0)) * stars;
            float band = exp(-pow((d.y - 0.42 - 0.55 * d.x) / 0.16, 2.0));
            c += vec3(0.10, 0.12, 0.20) * band * fbm(g * 0.10) * stars;
        }
        // Clouds in long banks, lit from below by the low sun.
        vec2 p = d.xz / (d.y + 0.13);
        float n = fbm(p * vec2(0.55, 1.25) + vec2(uTime * 0.012, 0.0));
        float cloud = smoothstep(0.50, 0.78, n) * smoothstep(0.02, 0.16, d.y) * (0.35 + 0.65 * dawn());
        float lit = pow(a, 5.0);
        vec3 dark = mix(vec3(0.020, 0.026, 0.055), mix(vec3(0.36, 0.20, 0.30), vec3(0.78, 0.83, 0.90), noon()), dawn());
        vec3 bright = mix(vec3(0.03, 0.04, 0.08), mix(vec3(1.35, 0.52, 0.30), vec3(1.15, 1.08, 1.0), noon()), dawn());
        c = mix(c, mix(dark, bright, clamp(lit * 1.3 + (n - 0.5) * 0.9, 0.0, 1.0)), cloud * 0.85);
    }
    return c;
}
/** Film-like brightness, then screen colours. */
vec3 tone(vec3 c) { c *= 1.12; c = (c * (2.51 * c + 0.03)) / (c * (2.43 * c + 0.59) + 0.14); return pow(clamp(c, 0.0, 1.0), vec3(1.0 / 2.2)); }
"""

    const val SKY_VERTEX = HEAD + """
uniform mat4 uInvViewProj;
uniform vec3 uCamPos;
uniform float uMirror;
out vec3 vRay;
void main() {
    vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
    vec4 far = uInvViewProj * vec4(p, 1.0, 1.0);
    vRay = far.xyz / far.w - uCamPos;
    vRay.y *= uMirror;
    gl_Position = vec4(p, 0.99999, 1.0);
}
"""

    const val SKY_FRAGMENT = HEAD + SKY + """
in vec3 vRay;
out vec4 frag;
void main() { frag = vec4(tone(sky(normalize(vRay))) + (hash(gl_FragCoord.xy) - 0.5) / 200.0, 1.0); }
"""

    const val VERTEX = HEAD + """
layout(location = 0) in vec3 aPos;
layout(location = 1) in vec3 aNormal;
layout(location = 2) in vec3 aColor;
layout(location = 3) in float aAux;
uniform mat4 uViewProj;
uniform mat4 uModel;
uniform float uTime;
uniform int uMaterial;
uniform float uFlap;
out vec3 vWorld;
out vec3 vNormal;
out vec3 vColor;
out float vAux;
void main() {
    vec3 p = aPos;
    if (uMaterial == 4) p.y += abs(aAux) * sin(uFlap - abs(aAux) * 0.9) * 0.55;
    vec4 w = uModel * vec4(p, 1.0);
    if (uMaterial == 1 || uMaterial == 2 || uMaterial == 3) {
        // Wind: gusts wander over the meadow.
        float gust = sin(w.x * 0.35 + uTime * 0.9) * 0.6 + sin(w.z * 0.5 - uTime * 1.3 + w.x) * 0.4;
        float bend = uMaterial == 1 ? 0.012 : 0.11;
        w.x += aAux * bend * (gust + 0.35 * sin(uTime * 3.1 + w.x * 7.0 + w.z * 5.0));
        w.z += aAux * bend * 0.4 * gust;
    }
    vWorld = w.xyz;
    vNormal = mat3(uModel) * aNormal;
    vColor = aColor;
    vAux = aAux;
    gl_Position = uViewProj * w;
}
"""

    const val FRAGMENT = HEAD + SKY + """
in vec3 vWorld;
in vec3 vNormal;
in vec3 vColor;
in float vAux;
out vec4 frag;
uniform int uMaterial;
uniform vec3 uCamPos;
uniform float uClip;
void main() {
    if (vWorld.y < uClip) discard;
    vec3 toEye = uCamPos - vWorld;
    float dist = length(toEye);
    vec3 v = toEye / dist;
    vec3 n = normalize(vNormal);
    vec3 albedo = vColor;
    if (uMaterial == 0) {
        float rough = fbm(vWorld.xz * 0.35);
        float fine = fbm(vWorld.xz * 1.7 + 11.0);
        float far = smoothstep(45.0, 100.0, -vWorld.z);
        // Broken rock on the mountains: the normal leans with the noise.
        vec3 bump = vec3(fbm(vWorld.xy * 0.22 + 3.0) - 0.47, 0.0, fbm(vWorld.zy * 0.22 + 8.0) - 0.47);
        n = normalize(n + bump * (0.25 + 1.35 * far));
        vec3 grass = mix(vec3(0.075, 0.135, 0.030), vec3(0.16, 0.20, 0.050), rough);
        grass = mix(grass, vec3(0.23, 0.20, 0.075), smoothstep(0.55, 0.8, fine) * 0.5);
        vec3 rock = mix(vec3(0.13, 0.125, 0.13), vec3(0.27, 0.25, 0.24), fine);
        vec3 forest = vec3(0.022, 0.050, 0.030) * (0.7 + 0.8 * fine);
        albedo = mix(grass, forest, smoothstep(26.0, 48.0, -vWorld.z) * smoothstep(0.35, 0.6, rough + 0.12));
        albedo = mix(albedo, rock, smoothstep(0.80, 0.60, n.y) * smoothstep(1.5, 8.0, vWorld.y) + 0.0);
        float snow = smoothstep(19.0, 30.0, vWorld.y + 9.0 * (rough - 0.5)) * smoothstep(0.42, 0.72, n.y + 0.25 * fine);
        albedo = mix(albedo, vec3(0.80, 0.84, 0.92), snow);
        // Wet sand and pebbles by the water.
        albedo = mix(vec3(0.13, 0.115, 0.09) * (0.7 + 0.6 * fine), albedo, smoothstep(0.03, 0.17, vWorld.y + 0.10 * (rough - 0.5)));
    }
    // The light comes from the sun's side but from higher, as the glowing sky lights a valley before the sun does.
    vec3 light = normalize(uSun + vec3(0.30, 0.42 + 0.25 * uDay, 0.40));
    float facing = max(dot(n, light), 0.0);
    if (uMaterial == 2 || uMaterial == 3) facing = 0.45 + 0.55 * max(n.y, 0.0);
    vec3 above = mix(mix(vec3(0.030, 0.045, 0.110), vec3(0.34, 0.27, 0.42), dawn()), vec3(0.46, 0.60, 0.84), noon());
    vec3 c = albedo * (above * (0.55 + 0.45 * n.y) * 1.15 + sunColor() * facing * 1.55);
    // The low sun shining through leaves and petals, and along every edge.
    float through = pow(max(dot(-v, uSun), 0.0), 6.0);
    float edge = pow(1.0 - max(dot(n, v), 0.0), 3.0);
    if (uMaterial == 2 || uMaterial == 3) c += albedo * sunColor() * through * vAux * 3.2;
    else c += sunColor() * edge * through * 0.35;
    if (uMaterial == 0) {
        // Alpenglow: the peaks catch the sun first.
        float peak = smoothstep(8.0, 40.0, vWorld.y) * smoothstep(0.12, 0.40, uDay) * (1.0 - 0.65 * noon());
        c += albedo * vec3(1.6, 0.52, 0.34) * peak * (0.35 + 0.65 * max(dot(n, normalize(vec3(0.5, 0.35, 0.8))), 0.0));
    }
    // Air: thicker low down, so mist lies over the lake at sunrise.
    float low = exp(-max(vWorld.y, 0.0) * 0.16);
    float mist = dist * (0.0030 - 0.0012 * noon() + 0.0085 * low * (0.35 + 0.9 * dawn()) * (1.0 - 0.72 * noon()));
    vec3 d = -v; d.y = max(d.y, 0.0) * 0.6 + 0.015; d = normalize(d);
    vec3 haze = air(d) * mix(0.8, 0.82, noon()) + sunColor() * (0.22 - 0.12 * noon()) * pow(max(dot(-v, uSun), 0.0), 10.0);
    c = mix(c, haze, 1.0 - exp(-mist));
    if (uMaterial == 4) c = mix(c, vec3(0.02), 0.4);
    frag = vec4(tone(c), 1.0);
}
"""

    const val WATER_VERTEX = HEAD + """
layout(location = 0) in vec3 aPos;
uniform mat4 uViewProj;
out vec3 vWorld;
out vec4 vClip;
void main() { vWorld = aPos; vClip = uViewProj * vec4(aPos, 1.0); gl_Position = vClip; }
"""

    const val WATER_FRAGMENT = HEAD + SKY + """
in vec3 vWorld;
in vec4 vClip;
out vec4 frag;
uniform sampler2D uReflection;
uniform vec3 uCamPos;
void main() {
    vec3 toEye = uCamPos - vWorld;
    float dist = length(toEye);
    vec3 v = toEye / dist;
    vec2 p = vWorld.xz;
    float e = 0.04;
    float calm = smoothstep(0.30, 0.65, fbm(p * 0.05 + uTime * 0.01));
    vec2 q = p * vec2(0.9, 1.7);
    float a = noise(q * 1.6 + uTime * vec2(0.35, 0.5)) + 0.5 * noise(q * 3.9 - uTime * vec2(0.6, 0.4));
    float ax = noise((q + vec2(e, 0.0)) * 1.6 + uTime * vec2(0.35, 0.5)) + 0.5 * noise((q + vec2(e, 0.0)) * 3.9 - uTime * vec2(0.6, 0.4));
    float az = noise((q + vec2(0.0, e)) * 1.6 + uTime * vec2(0.35, 0.5)) + 0.5 * noise((q + vec2(0.0, e)) * 3.9 - uTime * vec2(0.6, 0.4));
    vec2 slope = vec2(ax - a, az - a) / e * (0.035 + 0.05 * calm);
    vec3 n = normalize(vec3(-slope.x, 1.0, -slope.y));
    vec2 uv = vClip.xy / vClip.w * 0.5 + 0.5;
    uv += slope * vec2(0.10, 0.35) * clamp(14.0 / dist, 0.05, 0.6);
    vec3 mirror = texture(uReflection, clamp(uv, 0.002, 0.998)).rgb;
    float f = 0.06 + 0.94 * pow(1.0 - max(dot(n, v), 0.0), 4.0);
    vec3 deep = mix(vec3(0.05, 0.08, 0.14), mix(vec3(0.16, 0.17, 0.25), vec3(0.10, 0.30, 0.38), noon()), dawn());
    vec3 c = mix(deep, mirror, clamp(f * 1.15 + 0.12, 0.0, 1.0));
    // The sun's path on the water.
    vec3 h = normalize(v + normalize(vec3(uSun.x, max(uSun.y, 0.02), uSun.z)));
    float glint = pow(max(dot(normalize(n + vec3(slope.x, 0.0, slope.y) * 1.5), h), 0.0), 340.0);
    c += sunColor() * glint * (1.5 - 0.7 * noon()) * smoothstep(0.0, 0.1, uSun.y + 0.05);
    frag = vec4(c, 1.0);
}
"""

    /** Rays from the sun over everything, added on top. */
    const val RAYS_FRAGMENT = HEAD + SKY + """
in vec3 vRay;
out vec4 frag;
uniform vec2 uSunAt;
uniform float uAspect;
uniform vec2 uSize;
void main() {
    vec2 p = gl_FragCoord.xy / uSize - uSunAt;
    p.x *= uAspect;
    float r = length(p);
    float a = atan(p.x, p.y);
    float beams = noise(vec2(a * 5.0, uTime * 0.12)) * 0.65 + noise(vec2(a * 13.0 + 4.0, uTime * 0.2)) * 0.35;
    float ray = smoothstep(0.35, 0.95, beams) * exp(-r * 2.3) * smoothstep(0.02, 0.14, r);
    float up = smoothstep(0.42, 0.72, uDay);
    vec3 c = sunColor() * (ray * 0.42 + exp(-r * 6.0) * 0.30) * up * (1.0 - 0.66 * noon());
    frag = vec4(c, 0.0);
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

    /** Soft light; alpha says how much it covers (mist) rather than adds (sparks). */
    const val POINT_FRAGMENT = HEAD + """
in vec4 vColor;
out vec4 frag;
void main() {
    float r = length(gl_PointCoord * 2.0 - 1.0);
    if (r > 1.0) discard;
    float s = (1.0 - r) * (1.0 - r);
    frag = vec4(vColor.rgb * s, vColor.a * s);
}
"""
}
