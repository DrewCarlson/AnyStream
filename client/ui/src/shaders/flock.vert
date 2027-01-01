uniform lowp vec3 palette[2];
#include "geometry.glsl"

void main() {
    if (kind==0.0) { circle(vec2(0,-32),129.0+21.0*bass,c(0),1.0); return; }
    float v=fract(seed.z+t*0.076);
    float a=tau*v;
    vec3 q=audio(v*19.0);
    vec2 p=vec2((v*2.0-1.0)*view.x,98.0*sin(a+t*0.84)+(26.0+58.0*q.y)*cos(2.0*a-t)
        +(seed.w-0.5)*(114.0+170.0*q.x+95.0*sin(a-t))+30.0*sin(t*2.0+idx));
    vec2 wing=(4.0+part*8.0)*dir(-0.45+sin(idx+t*(7.0+seed.z*3.0))*(0.7+0.55*q.z));
    line(p,p+vec2(kind==1.0?-wing.x:wing.x,-wing.y),1.9,c(1),0.55+0.45*layer);
}
