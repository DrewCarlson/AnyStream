uniform lowp vec3 palette[6];
#include "geometry.glsl"

vec2 arm(float v,float r,vec3 q) {
    return vec2(seed.z*r*0.76*(1.0-0.5*v)+v*34.0*sin(9.0*v-3.0*t+idx*0.3)
        +v*13.0*cos(24.0*v-4.0*t+idx),v*(150.0+95.0*seed.w+30.0*q.y));
}
vec2 bell(float a,float r,vec3 q) {
    float v=seed.z;
    return vec2(r*sin(v*1.7)*cos(a),-85.0*(1.0-v*v)*(1.0+0.27*q.x)+v*(12.0*sin(a)+5.0*cos(a*9.0+t*3.0)));
}
void main() {
    if (kind==0.0) { glow(vec2(0,-150),550.0,c(0),0.55); return; }
    if (kind==1.0) {
        vec2 p=vec2((seed.w*2.0-1.0)*view.x,view.y-mod(seed.z*2.0*view.y+t*(9.0+seed.z*22.0),2.0*view.y));
        circle(p,0.5+part*2.0,c(1),0.15+seed.z*treble);
        return;
    }
    vec3 q=audio(layer*2.0);
    vec2 center=vec2((layer-1.0)*view.x*0.6+20.0*sin(t+layer),
        (view.y>view.x?(layer-1.0)*165.0:0.0)-85.0+42.0*cos(0.8*t+layer*3.0)-22.0*q.x);
    float angle=radians(12.0*sin(t*0.6+layer*3.0));
    float scale=layer==1.0?1.2:0.74;
    vec3 col=palette[2+int(layer)];
    float r=85.0-15.0*q.x;
    if (kind==2.0) glow(center,155.0*scale,col,0.15+0.35*q.y);
    if (kind==3.0) {
        vec2 p=arm(u,r,q);
        stroke(center+rot(p,angle)*scale,rot(arm(u+0.002,r,q)-p,angle),
            (mod(idx,4.0)==0.0?2.8:1.0)*scale,col,0.35+0.25*cos(idx*2.0));
    }
    if (kind==4.0) {
        vec2 p=bell(u*tau,r,q);
        stroke(center+rot(p,angle)*scale,rot(bell(u*tau+0.01,r,q)-p,angle),
            mod(idx,6.0)==0.0?1.6*scale:0.0,col,0.32+seed.z*seed.z*0.45);
    }
    if (kind==5.0) circle(center+rot(vec2(cos(seed.z*tau)*r*seed.w,-65.0*seed.w+8.0),angle)*scale,
        part*(1.7+q.z*3.0)*scale,c(5),0.65);
}
