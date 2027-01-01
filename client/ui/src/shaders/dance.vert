attribute vec4 item;
attribute vec4 seed;
uniform vec2 projection;
uniform vec3 bands[64];
uniform lowp vec3 palette[24];
varying lowp vec4 ink;

vec2 joint(float slot, vec2 position) {
    int i=int(slot)*2;
    vec3 p=vec3(position,1.0);
    return vec2(dot(bands[i],p),dot(bands[i+1],p));
}

void main() {
    vec2 p=joint(item.x,seed.xy);
    if (item.z>0.0) {
        vec2 tail=joint(item.y,seed.zw);
        // Hair (4) carries a wave offset from the torso (2). Roots follow the head.
        if (item.y==4.0) tail+=joint(2.0,seed.xy-vec2(0.0,166.0));
        p=mix(p,tail,item.z);
    }
    gl_Position=vec4(p*projection,0.0,1.0);
    ink=vec4(palette[int(item.w)],1.0);
}
