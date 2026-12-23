package app.vaultchat.ui.finance.tree3d

/** The GPU programs of the money tree (D-39): GLSL ES 3.00, the same text on the phone and in the WebGL preview. */
internal object TreeShaders {
    const val ISLAND = 0
    const val WOOD = 1
    const val LEAVES = 2
    const val HANGING = 3
    const val FLYING_COIN = 4
    const val HEAP = 5
    const val GRASS = 6
    const val FLYING_LEAF = 7

    private const val HEAD = "#version 300 es\nprecision highp float;\nprecision highp int;\n"

    /** Evening air: dark above, where the title is, and golden behind the tree; dull when the tree is dry. */
    private const val AIR = """
uniform float uTime;
uniform float uDry;
uniform float uGlow;
float hash(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
float noise(vec2 p) {
    vec2 i = floor(p); vec2 f = fract(p); f = f * f * (3.0 - 2.0 * f);
    return mix(mix(hash(i), hash(i + vec2(1.0, 0.0)), f.x), mix(hash(i + vec2(0.0, 1.0)), hash(i + vec2(1.0, 1.0)), f.x), f.y);
}
vec3 air(vec3 d) {
    float up = d.y + 0.10;
    vec3 high = mix(vec3(0.004, 0.030, 0.036), vec3(0.018, 0.024, 0.034), uDry);
    vec3 middle = mix(vec3(0.020, 0.135, 0.120), vec3(0.090, 0.080, 0.080), uDry);
    vec3 low = mix(vec3(0.78, 0.31, 0.055), vec3(0.24, 0.13, 0.09), uDry);
    vec3 c = mix(middle, high, smoothstep(-0.02, 0.34, up));
    c = mix(c, mix(vec3(0.16, 0.085, 0.045), vec3(0.06, 0.05, 0.05), uDry), smoothstep(-0.02, -0.16, up));
    float side = exp(-d.x * d.x * 9.0);
    c += low * exp(-pow((up + 0.03) / 0.15, 2.0)) * (0.30 + 0.70 * side) * (0.75 + 0.35 * uGlow);
    return c;
}
vec3 tone(vec3 c) { c *= 0.80; c = (c * (2.51 * c + 0.03)) / (c * (2.43 * c + 0.59) + 0.14); return pow(clamp(c, 0.0, 1.0), vec3(1.0 / 2.2)); }
"""

    const val SKY_VERTEX = HEAD + """
uniform mat4 uInvViewProj;
uniform vec3 uCamPos;
out vec3 vRay;
void main() {
    vec2 p = vec2(gl_VertexID == 1 ? 3.0 : -1.0, gl_VertexID == 2 ? 3.0 : -1.0);
    vec4 far = uInvViewProj * vec4(p, 1.0, 1.0);
    vRay = far.xyz / far.w - uCamPos;
    gl_Position = vec4(p, 0.99999, 1.0);
}
"""

    const val SKY_FRAGMENT = HEAD + AIR + """
in vec3 vRay;
out vec4 frag;
void main() {
    // The eye is far away, so that the tree keeps its shape on a tall screen; the sky is spread out to make up for it.
    vec2 q = vRay.xy / -vRay.z;
    q = vec2(q.x, q.y + 0.125) * 1.7 - vec2(0.0, 0.125);
    vec3 d = normalize(vec3(q, -1.0));
    vec3 c = air(d);
    // Soft lights far away, out of focus.
    for (int k = 0; k < 2; k++) {
        float n = k == 0 ? 11.0 : 19.0;
        vec2 g = q * n + vec2(uTime * 0.02, float(k) * 7.3 - uTime * 0.03);
        vec2 id = floor(g);
        float h = hash(id + float(k) * 31.0);
        vec2 o = fract(g) - 0.5 - 0.4 * (vec2(hash(id + 3.1), hash(id + 7.7)) - 0.5);
        float r = 0.12 + 0.16 * hash(id + 1.7);
        float disc = smoothstep(r, r * 0.72, length(o)) * smoothstep(0.62, 1.0, h);
        c += mix(vec3(0.95, 0.60, 0.20), vec3(0.25, 0.60, 0.42), hash(id + 9.1)) * disc * (0.10 + 0.05 * sin(uTime * 0.7 + h * 40.0)) * (1.0 - 0.7 * uDry);
    }
    // Clouds low behind the island.
    float cloud = smoothstep(0.45, 0.85, noise(vec2(d.x * 7.0 + uTime * 0.02, d.y * 22.0)) * 0.65 + noise(vec2(d.x * 17.0 - uTime * 0.03, d.y * 46.0)) * 0.35);
    c += mix(vec3(0.40, 0.17, 0.05), vec3(0.10, 0.08, 0.075), uDry) * cloud * smoothstep(0.02, -0.12, d.y);
    frag = vec4(tone(c) + (hash(gl_FragCoord.xy) - 0.5) / 200.0, 1.0);
}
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
/** How many of these are out: leaves, coins or the heap, 0..1. */
uniform float uOut;
out vec3 vWorld;
out vec3 vNormal;
out vec3 vColor;
out vec2 vFace;
out float vAux;
float hash(vec2 p) { p = fract(p * vec2(123.34, 456.21)); p += dot(p, p + 45.32); return fract(p.x * p.y); }
vec3 turnY(vec3 p, float a) { float c = cos(a); float s = sin(a); return vec3(c * p.x + s * p.z, p.y, c * p.z - s * p.x); }
vec3 turnX(vec3 p, float a) { float c = cos(a); float s = sin(a); return vec3(p.x, c * p.y - s * p.z, s * p.y + c * p.z); }
void main() {
    vec3 p = aPos;
    vec3 n = aNormal;
    vColor = aColor;
    vAux = aAux;
    vFace = vec2(0.0);
    float gust = sin(uTime * 1.1 + aPos.x * 0.8) * 0.6 + sin(uTime * 1.9 + aPos.z * 1.3 + aPos.y) * 0.4;
    if (uMaterial >= 2 && uMaterial != 6) {
        // Leaves and coins: the "normal" is the corner's way from the middle, the "colour" is the normal.
        float mine = hash(aPos.xz + aPos.y);
        float s = uMaterial == 4 || uMaterial == 7 ? 1.0 : smoothstep(0.0, 0.07, uOut * 1.07 - aAux);
        vec3 o = aNormal * s;
        n = aColor;
        vFace = aColor.z > 0.9 ? aNormal.xy : vec2(-aNormal.x, aNormal.y);
        vFace *= abs(aColor.z) > 0.9 ? 1.0 : 0.0;
        if (uMaterial == 2) o += n * length(o) * 0.35 * sin(uTime * (2.0 + 2.0 * mine) + mine * 40.0);
        if (uMaterial == 3) {
            float a = mine * 6.28 + 0.9 * sin(uTime * (0.7 + 0.6 * mine) + mine * 30.0);
            o = turnY(o, a); n = turnY(n, a);
        }
        if (uMaterial == 5) {
            float tilt = -1.5708 + (mine - 0.5) * 1.3;
            o = turnY(turnX(o, tilt), mine * 60.0); n = turnY(turnX(n, tilt), mine * 60.0);
        }
        p = aPos + o;
        vColor = vec3(mine, hash(aPos.zy + 3.7), s);
    }
    if (uMaterial == 1 || uMaterial == 2 || uMaterial == 3) p.xz += vec2(0.045, 0.02) * gust * max(aPos.y - 0.8, 0.0) * 0.4;
    if (uMaterial == 6) p.xz += vec2(0.05, 0.02) * aAux * gust;
    vec4 w = uModel * vec4(p, 1.0);
    vWorld = w.xyz;
    vNormal = mat3(uModel) * n;
    gl_Position = uViewProj * w;
}
"""

    const val FRAGMENT = HEAD + AIR + """
in vec3 vWorld;
in vec3 vNormal;
in vec3 vColor;
in vec2 vFace;
in float vAux;
out vec4 frag;
uniform int uMaterial;
uniform vec3 uCamPos;
/** The size of the coins being drawn, to know where on its face a pixel is. */
uniform float uCoin;
float line(vec2 p, vec2 a, vec2 b) { vec2 q = p - a; vec2 d = b - a; return length(q - d * clamp(dot(q, d) / dot(d, d), 0.0, 1.0)); }
/** How far from the strokes of a rupee sign, on a face from -1 to 1. */
float rupee(vec2 p) {
    float d = min(line(p, vec2(-0.36, 0.52), vec2(0.38, 0.52)), line(p, vec2(-0.36, 0.24), vec2(0.38, 0.24)));
    vec2 q = p - vec2(-0.08, 0.24);
    d = min(d, q.x > 0.0 ? abs(length(q) - 0.28) : 9.0);
    d = min(d, line(p, vec2(-0.36, -0.04), vec2(-0.08, -0.04)));
    return min(d, line(p, vec2(-0.24, -0.04), vec2(0.28, -0.60)));
}
void main() {
    vec3 toEye = uCamPos - vWorld;
    vec3 v = normalize(toEye);
    vec3 n = normalize(vNormal);
    vec3 key = normalize(vec3(-0.55, 0.75, 0.62));
    vec3 keyColor = mix(vec3(1.50, 1.14, 0.72), vec3(0.80, 0.74, 0.70), uDry) * (1.0 + 0.25 * uGlow);
    vec3 back = normalize(vec3(0.45, 0.25, -0.85));
    vec3 backColor = mix(vec3(1.60, 0.82, 0.26), vec3(0.42, 0.28, 0.20), uDry);
    vec3 fill = mix(vec3(0.16, 0.30, 0.28), vec3(0.17, 0.17, 0.19), uDry);
    float edge = pow(1.0 - max(dot(n, v), 0.0), 3.0);
    vec3 c;
    if (uMaterial == 3 || uMaterial == 4 || uMaterial == 5) {
        if (vColor.z < 0.02 && uMaterial != 4) discard;
        // Gold: mostly mirrors what is around it.
        vec2 f = vFace / uCoin;
        float r = length(f);
        float face = step(0.001, r);
        float e = 0.05;
        float rim = smoothstep(0.80, 0.86, r) ;
        float sign_ = 1.0 - smoothstep(0.055, 0.10, rupee(f * 1.12));
        float gx = (1.0 - smoothstep(0.055, 0.10, rupee((f + vec2(e, 0.0)) * 1.12))) - sign_;
        float gy = (1.0 - smoothstep(0.055, 0.10, rupee((f + vec2(0.0, e)) * 1.12))) - sign_;
        n = normalize(n - face * 0.55 * vec3(gx, gy, 0.0));
        vec3 m = reflect(-v, n);
        vec3 around = air(m) * 1.3 + vec3(0.62, 0.60, 0.52) * smoothstep(-0.3, 0.9, m.y) + 0.10 + backColor * 0.5 * pow(max(dot(m, back), 0.0), 3.0);
        vec3 gold = mix(vec3(1.0, 0.56, 0.085), vec3(1.0, 0.72, 0.22), max(rim, sign_) * face);
        c = gold * (around + keyColor * (0.60 * max(dot(n, key), 0.0) + 2.6 * pow(max(dot(m, key), 0.0), 24.0)) + fill * 0.35);
        c *= 1.0 - 0.38 * face * (1.0 - rim) * (1.0 - sign_);
        if (uMaterial == 5) c *= 0.45 + 0.55 * smoothstep(0.0, 0.5, vWorld.y);
        c *= 1.0 - 0.35 * uDry;
    } else if (uMaterial == 2 || uMaterial == 7) {
        if (vColor.z < 0.02 && uMaterial == 2) discard;
        if (!gl_FrontFacing && uMaterial == 7) n = -n;
        vec3 green = mix(vec3(0.022, 0.150, 0.030), vec3(0.115, 0.310, 0.035), vColor.x * vColor.x);
        vec3 brown = mix(vec3(0.34, 0.13, 0.03), vec3(0.42, 0.25, 0.05), vColor.y);
        vec3 leaf = mix(green, brown, smoothstep(vColor.x * 0.75, vColor.x * 0.75 + 0.25, uDry));
        // Darker deep inside the crown.
        float inside = smoothstep(0.35, 2.1, length((vWorld - vec3(0.0, 2.9, 0.0)) * vec3(1.0, 1.15, 1.0)));
        inside = mix(1.0, 0.30 + 0.70 * inside, uMaterial == 2 ? 1.0 : 0.0);
        float lit = max(dot(n, key) * 0.75 + 0.25, 0.0);
        c = leaf * (keyColor * lit * 1.35 + fill * (0.75 + 0.45 * n.y)) * inside;
        c += leaf * backColor * (1.5 * pow(max(dot(n, back), 0.0), 1.5) + 0.7 * edge);
    } else {
        vec3 base = vColor;
        float shade = 1.0;
        if (uMaterial == 0) {
            float fine = noise(vWorld.xz * 6.0) * 0.6 + noise(vWorld.xz * 17.0) * 0.4;
            vec3 turf = mix(vec3(0.030, 0.105, 0.025), vec3(0.075, 0.150, 0.030), fine);
            vec3 rock = mix(vec3(0.10, 0.075, 0.060), vec3(0.24, 0.18, 0.14), noise(vec2(atan(vWorld.x, vWorld.z) * 7.0, vWorld.y * 5.0)) * 0.6 + fine * 0.4);
            base = mix(turf, rock, vAux);
        }
        if (uMaterial == 0 || uMaterial == 6) {
            base = mix(base, vec3(dot(base, vec3(0.9, 0.6, 0.3))) * vec3(1.25, 0.95, 0.50), uDry * 0.75);
            // The tree's shadow.
            vec2 s = vWorld.xz - vec2(0.35, -0.30);
            if (vAux < 0.99 || uMaterial == 6) shade = 0.42 + 0.58 * smoothstep(0.5, 2.6, length(s));
        }
        if (uMaterial == 1) {
            float bark = noise(vec2(atan(vWorld.x, vWorld.z) * 9.0, vWorld.y * 2.2)) * 0.6 + noise(vWorld.xy * 23.0) * 0.4;
            base *= 0.62 + 0.85 * bark;
            shade = 1.0 - 0.45 * smoothstep(1.6, 2.6, vWorld.y) * (1.0 - uDry);
        }
        float lit = uMaterial == 6 ? 0.55 : max(dot(n, key), 0.0);
        c = base * (keyColor * lit * 1.5 * shade + fill * (0.8 + 0.4 * n.y) * (0.5 + 0.5 * shade));
        c += base * backColor * 1.6 * max(dot(n, back), 0.0) + backColor * edge * 0.07;
        if (uMaterial == 6) c += base * backColor * vAux * 0.9;
    }
    c += backColor * 0.10 * uGlow * edge;
    frag = vec4(tone(c), 1.0);
}
"""
}
