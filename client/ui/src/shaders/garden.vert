uniform lowp vec3 palette[4];
#include "geometry.glsl"

vec2 petal(float a,vec3 q) {
    float v=seed.z;
    float r=142.0+62.0*sin(7.0*a+t+v*5.0)+46.0*q.x+32.0*cos(3.0*a-t)+13.0*q.z*sin(21.0*a);
    return r*dir(a+t*0.14+v*0.54)+(43.0+23.0*q.y)*dir(-6.0*a+v*4.0);
}
void main() {
    if (kind==0.0) glow(vec2(0),360.0,c(0),0.48);
    else if (kind==1.0) {
        vec3 q=audio(seed.z*24.55);
        vec2 p=petal(u*tau,q);
        stroke(p,petal(u*tau+0.002,q)-p,mod(idx,8.0)==0.0?1.6:0.0,mix(c(1),c(2),seed.z),0.65);
    } else glow(125.0*dir(t*0.14+idx*tau/7.0),64.0,c(3),0.25+treble*0.25);
}
