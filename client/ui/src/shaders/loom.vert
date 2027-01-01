uniform lowp vec3 palette[7];
#include "geometry.glsl"

vec2 threadAt(float f,float j,float k) {
    float a=f*9.0+t*0.78+j*tau/4.0;
    vec3 q=audio(abs(f-0.5)*54.0);
    return vec2((f*2.0-1.0)*view.x,(132.0+60.0*q.x)*sin(a)+46.0*sin(f*14.0-t)
        +k*(4.0+3.0*q.y)*sin(a*2.0+t*0.6));
}
void main() {
    if (kind==0.0) { glow(vec2(0),440.0,c(0),0.57); return; }
    float f=idx*0.01;
    float angle=f*9.0+t*0.78;
    // Choose the nearest thread to the back of the braid, then alternate sides.
    float rear=(pi-angle)*4.0/tau;
    float first=floor(rear+0.5);
    float side=rear>first?1.0:-1.0;
    float j=mod(first+side*(part==1.0?1.0:(part==2.0?-1.0:part==3.0?2.0:0.0)),4.0);
    float z=0.5+0.5*cos(angle+j*tau/4.0);
    vec3 col=mix(c(1),palette[2+int(j)],0.28+0.72*z);
    if (kind==1.0) line(threadAt(f,j,layer),threadAt(f+0.01,j,layer),1.5,col,0.6);
    else {
        if (mod(idx+j*2.0,5.0)!=0.0) { plot(view+1.0,col,0.0); return; }
        vec3 q=audio(abs(f-0.5)*54.0);
        float r=(7.0+15.0*z)*(1.0+0.53*q.y);
        vec2 p=threadAt(f,j,0.0)+vec2(0,3.0*sin(idx+t*2.0));
        if (kind==2.0) glow(p,r*2.2,col,0.21+0.3*q.z);
        if (kind==3.0) { circle(p,r,col,1.0); mode=3.0; }
        if (kind==4.0) circle(p-vec2(0.3,0.45)*r,r*(0.11+q.z*0.12),c(6),0.82);
    }
}
