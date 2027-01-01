uniform lowp vec3 palette[8];
#include "geometry.glsl"

vec2 plume(float x,float v,vec3 q,float r) {
    float z=x*view.x*1.42;
    if (kind==7.0) {
        float depth=exp(-x*x*12.0);
        float ripple=sin(x*9.0+t*1.7+v*4.0)*(8.0+16.0*q.y);
        return vec2(z,(v-0.5)*(13.0+depth*(32.0+32.0*q.x))+depth*(r*0.32+8.0)+ripple);
    }
    float bend=r+14.0+v*(32.0+54.0*q.y);
    float ratio=abs(z)/bend;
    float arc=bend*sqrt(max(0.0,1.0-ratio*ratio*0.55))*ease((1.35-ratio)*2.4);
    float curl=sin(x*9.0+v*5.0-t*2.0)*(8.0+q.y*16.0);
    float height=arc*(0.74+0.26*ease(1.25-ratio))+curl+v*31.0+5.0*sin(t*2.0+v*14.0+x*6.0);
    return vec2(z,height*(layer>0.0?0.84:-1.0));
}
vec4 gradient(float x) {
    float f=clamp(x/0.88,-1.0,1.0)*2.0;
    vec4 ice=vec4(c(1),1.0),hot=vec4(c(2),1.0),white=vec4(c(3),1.0);
    if (f<-1.0) return mix(vec4(c(5),0.05),ice,f+2.0);
    if (f<0.0) return mix(ice,white,f+1.0);
    if (f<1.0) return mix(white,hot,f);
    return mix(hot,vec4(c(6),0.08),f-1.0);
}
void main() {
    float r=90.0+48.0*bass;
    float angle=radians(-12.0+6.0*sin(t*0.29));
    if (kind==0.0) glow(vec2(0),460.0,c(0),0.48+0.21*mid);
    else if (kind==1.0) {
        float d=134.0+seed.w*view.x*1.23;
        vec2 p=d*dir(seed.z*tau+t*(0.009+4000.0/(d*d*d)));
        circle(p,0.42+part*1.32,mod(idx,3.0)==0.0?c(3):c(1),0.17+layer*(0.38+0.45*treble));
    } else if (kind==2.0) {
        if (idx==0.0) glow(-r*dir(angle),265.0+59.0*mid,c(1),0.43);
        else glow(r*dir(angle),257.0+47.0*mid,c(2),0.39);
    } else if (kind==3.0) {
        vec3 q=audio(idx*1.6);
        ring(vec2(0),r+6.0+idx*16.5,1.0+q.x*3.0,c(4),(1.0-idx/8.0)*(0.04+0.21*q.x));
    } else if (kind==4.0 || kind==7.0) {
        bool disk=kind==7.0;
        float v=seed.z,x=u*2.0-1.0;
        vec3 q=audio(v*(disk?10.0:15.0));
        vec2 p=plume(x,v,q,r);
        vec2 tangent=plume(x+0.002,v,q,r)-p;
        vec4 color=gradient(x);
        float w=disk?(mod(idx,3.0)==0.0?2.0+q.z:0.0):(mod(idx,4.0)==0.0?2.4+q.z*1.3:0.0);
        float a=disk?0.17+0.6*seed.w:(1.0-v*0.84)*(0.37+0.6*seed.w)*(layer<0.0?1.0:0.57);
        if (part>0.0) { w=disk?20.0:15.0; a=disk?0.08:a*0.13; }
        stroke(rot(p,angle),rot(tangent,angle),w,color.rgb,color.a*a);
    } else if (kind==5.0) {
        if (idx==0.0) circle(vec2(0),r,c(7),1.0);
        else if (idx<7.0) ring(vec2(0),r,idx*4.0,c(2),0.36/idx);
        else ring(vec2(0),r,1.6+treble*2.0,c(3),1.0);
    } else if (kind==6.0) {
        float a=idx*tau/130.0+t*0.38;
        vec3 q=audio((1.0+sin(a))*4.0);
        float f=0.32+0.68*seed.z;
        line((r+3.0)*dir(a+angle),(r+5.0+f*(5.0+21.0*q.z))*dir(a+angle+0.013),1.4,c(3),f);
    } else {
        float x=fract(seed.z+t*(0.09+0.24*seed.w))*2.0-1.0;
        float d=exp(-x*x*12.0);
        vec2 p=vec2(x*view.x*1.42,d*r*0.34+(part-0.5)*(61.0+38.0*mid)+12.0*sin(9.0*x+t*1.7));
        line(rot(p,angle),rot(p+vec2(3.0+16.0*layer,-x*d*4.0),angle),0.7+treble,c(3),0.18+0.67*treble);
    }
}
