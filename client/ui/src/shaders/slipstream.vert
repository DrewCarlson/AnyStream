uniform lowp vec3 palette[5];
#include "geometry.glsl"

vec2 gate(float v,float a) {
    float z=v*v;
    return vec2(140.0*sin(t*0.8+v*3.0),73.0*cos(t+v*4.0))*(1.0-z)
        +(9.0+z*max(view.x,view.y)*1.44)*dir(a+v*1.5+(0.24+0.32*mid)*sin(t+4.0*v));
}
void main() {
    if (kind==0.0) {
        vec2 p=gate(u,idx*tau/12.0);
        stroke(p,gate(u+0.001,idx*tau/12.0)-p,1.3,c(0),0.55);
    } else if (kind==2.0) glow(gate(0.0,0.0),82.0+55.0*bass,c(4),0.35+0.48*treble);
    else {
        float v=fract(seed.z+t*0.32);
        vec3 q=audio(v*18.0);
        vec2 p=gate(v,part*tau/6.0);
        float w=0.4+v*(2.0+q.x*8.0);
        if (layer==2.0) circle(p,v*(3.0+q.z*7.0),c(3),1.0);
        else line(p,gate(v,(part+1.0)*tau/6.0),layer==0.0?w*4.0:w,
            mod(part,3.0)==0.0?c(1):c(2),layer==0.0?0.12:0.42+0.56*v);
    }
}
