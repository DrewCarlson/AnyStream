precision mediump float;
varying lowp vec4 ink;
varying mediump vec4 field;
uniform mediump float pixels;
uniform lowp vec3 palette[7];

// Fold the triangle into one sextant, then round the nearest edge.
float playMark(vec2 p, float r) {
    vec2 q = vec2(abs(p.y), p.x - 0.01 * r);
    float side = 0.77 * r;
    q -= vec2(side, -0.57735027 * side);
    if (q.x + 1.7320508 * q.y > 0.0) {
        q = 0.5 * vec2(q.x - 1.7320508 * q.y, -1.7320508 * q.x - q.y);
    }
    q.x -= clamp(q.x, -2.0 * side, 0.0);
    return -length(q) * sign(q.y) - 0.18 * r;
}

void main() {
    if (field.z < 0.0) {
        // One disk per scallop. Find the closest printed ring analytically.
        float dist = length(field.xy);
        float radius = field.w - 5.0;
        float k = clamp(floor((dist/radius - 0.17)/0.105 + 0.5), 0.0, 7.0);
        float line = mod(k,3.0) < 0.5 ? 1.15 : 0.5;
        float delta = abs(dist - radius*(0.17 + k*0.105)) - line;
        vec3 stroke = field.z > -1.5 ? palette[3] : (field.z > -2.5 ? palette[1] : palette[4]);
        float ring = clamp(0.5 - delta*pixels, 0.0, 1.0)*(0.39 + 0.5*ink.a);
        float center = clamp(0.5 + (6.0 + 8.0*ink.a - dist)*pixels, 0.0, 1.0);
        vec3 base = mix(ink.rgb, stroke, max(ring,center));
        vec3 color = mix(palette[0],base,clamp(0.5 + (radius-dist)*pixels,0.0,1.0));
        gl_FragColor = vec4(color, clamp(0.5+(field.w-dist)*pixels,0.0,1.0));
        return;
    }
    float d = field.w < 0.0 ? playMark(field.xy, -field.w)
                            : abs(length(field.xy) - field.z) - field.w;
    float coverage = clamp(0.5 - d * pixels, 0.0, 1.0);
    gl_FragColor = vec4(ink.rgb, ink.a * coverage);
}
