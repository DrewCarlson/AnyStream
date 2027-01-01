attribute vec4 item;
attribute vec4 seed;
uniform vec2 projection;
uniform mediump float pixels;
uniform float extent;
uniform float time;
uniform vec3 bands[64];
uniform lowp vec3 palette[7];
varying lowp vec4 ink;
varying mediump vec4 field;

vec3 delayed(float delay) {
    float t = clamp(delay, 0.0, 62.0);
    int i = int(t);
    return mix(bands[i], bands[i+1], fract(t));
}

vec2 diagonal(vec2 p) {
    return vec2(p.x - p.y, p.x + p.y) * 0.70710678;
}

float lane(float x, float l, float core, vec2 envelope) {
    vec3 q = delayed(abs(x) * 0.038);
    float wave = (13.0 + 34.0*q.y) * sin(0.016*x - time*2.3)
               + (9.0 + 12.0*q.z) * sin(0.033*x - time*1.7);
    return l + (core + 39.0) * envelope.x * sign(l) * exp(-abs(l)*0.0038)
             + envelope.y * (14.0 + 21.0*q.x) * sign(l) * sin(abs(l)*0.022 - time*2.0)
             + wave * (1.0 - envelope.x*0.94) * cos(l*0.008 + time*0.24)
             + (14.0 + 13.0*q.y) * (0.9 - 0.75*envelope.y) * sin(x*0.012 + l*0.019 + time);
}

float stroke(float width, float edge) {
    float offset = edge * (width + 0.6/pixels);
    field = vec4(offset, 0.0, 0.0, width);
    return offset;
}

vec2 disk(vec2 center, float radius, vec2 corner) {
    vec2 offset = corner * (radius + 1.0/pixels);
    field = vec4(offset, 0.0, radius);
    return center + offset;
}

void main() {
    float kind = item.x, index = item.y, part = item.z, edge = item.w;
    vec3 coal = palette[0], cream = palette[1], red = palette[2], dark = palette[3], peach = palette[4];
    float core = 81.0 + 31.0*bands[0].x;
    vec2 p;
    ink = vec4(cream, 1.0);
    if (kind < 1.5) {
        vec3 q = delayed(abs(index)*0.022);
        float width = 14.0 + 8.0*q.x;
        float x = seed.x, l = index, offset = 0.0;
        vec2 envelope = seed.yz;
        vec3 base = mix(red, dark, seed.w);
        if (kind > 0.5) {
            float u = fract(seed.x + time*(0.07 + 0.038*seed.y));
            x = (2.0*min(1.0, u + part*(0.006 + 0.031*q.z)) - 1.0)*extent;
            envelope = exp(-x*x / vec2(51000.0,146000.0));
            offset = (seed.z - 0.5)*width*1.4 + stroke(0.85, edge);
            ink.a = 0.18 + q.z*0.77;
        } else if (part < 0.5) {
            l += edge * width;
            float highlight = max(0.0, 1.0 - abs(x)/(extent*0.81));
            ink.rgb = mix(base, peach, (0.32 + 0.42*q.y)*highlight);
            field = vec4(edge*width, 0.0, 0.0, width);
        } else {
            l += width + 3.0 + (part-1.0)*2.6;
            offset = stroke(part < 1.5 ? 0.8 : 0.5/pixels, edge);
            ink = part < 1.5 ? vec4(cream,0.68) : vec4(base,0.7);
        }
        p = diagonal(vec2(x, lane(x,l,core,envelope) + offset));
    } else if (kind < 3.5) {
        float side = floor(index);
        float u = kind < 2.5 ? seed.x : fract(time*(0.18 + seed.w*0.11) + seed.z*0.618 + side*0.47);
        vec3 q = delayed(u*18.0);
        float angle = (part-0.5)*(1.0-u)*(1.68+0.26*q.y)*exp(-u*2.1);
        p = mix(core+53.0,extent,u) * vec2(cos(angle),sin(angle));
        p.y += (19.0+12.0*q.y)*sin(10.0*u-time*2.0+side)*sin(u*3.141593);
        if (kind < 2.5) {
            p.y += stroke(0.5/pixels, edge);
            ink.a = 0.14 + 0.12*bands[0].z;
        } else {
            float r = (2.0 + fract(index)*8.0 + 5.0*q.z)*smoothstep(0.0,1.0,u*10.0)*smoothstep(0.0,1.0,(1.0-u)*7.0);
            p = disk(p, edge < 0.5 ? r+1.0 : (edge > 1.5 ? r*0.55 : r), seed.xy);
            if (edge < 0.5) ink.rgb = coal;
            else if (edge < 1.5 && mod(seed.z,3.0) < 0.5) ink.rgb = red;
        }
        p = diagonal(p)*(1.0-2.0*side);
    } else if (kind < 4.5) {
        vec2 along = normalize(1.0/abs(projection));
        vec3 q = delayed(abs(index)*1.9+part*3.0);
        float u = index*111.0+part*51.0+22.0*sin(time*0.52+part);
        float r = 78.0+38.0*seed.w+27.0*q.y+11.0*cos(index+time);
        p = disk(edge*(along*u + vec2(-along.y,along.x)*seed.z), r+5.0, seed.xy);
        field.z = -1.0-part;
        ink = vec4(part < 0.5 ? cream : (part < 1.5 ? coal : dark), q.z);
    } else if (kind < 5.5) {
        float r = index < 0.5 ? core+48.0 : (index < 1.5 ? core+3.0 : core*0.57);
        ink.rgb = index < 0.5 ? coal : (index < 1.5 ? palette[5] : cream);
        p = disk(vec2(0.0),r,seed.xy);
        if (index > 2.5) {
            field.w = -core*0.37;
            ink.rgb = coal;
        }
    } else if (kind < 7.5) {
        vec3 q = delayed(min(index,120.0-index)*0.31);
        float tip = core+18.0+25.0*q.x+13.0*q.y+q.z*(7.0+seed.z*23.0);
        if (kind < 6.5) {
            bool major = mod(index,5.0) < 0.5;
            float offset = stroke(major ? 1.75 : 1.1, edge);
            p = seed.xy*mix(core+7.0,tip,part) + vec2(-seed.y,seed.x)*offset;
            if (!major) ink.rgb = mix(dark,peach,q.z);
        } else {
            p = disk(seed.xy*tip,1.5+q.z*2.0,vec2(part,edge));
        }
    } else {
        float r = index < 0.0 ? core+46.0 : core*(0.53+0.051*index);
        float width = index < 0.0 ? 1.0 : 0.575;
        vec2 direction = seed.xy;
        if (part >= 0.0) {
            float angle = radians(time*55.0+180.0*part+4.0*index+seed.z*(24.0+35.0*bands[0].y));
            direction = vec2(cos(angle),sin(angle));
            width = 0.95;
            if (mod(index,3.0) > 0.5) ink.rgb = red;
        } else if (index >= 0.0) ink = vec4(palette[6],0.17);
        p = direction*(r+edge*(width+1.0/pixels+r*0.002));
        field = vec4(p,r,width);
    }
    gl_Position = vec4(p*projection,0.0,1.0);
}
