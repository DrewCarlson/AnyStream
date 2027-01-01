uniform lowp vec3 palette[15];
#include "geometry.glsl"

vec2 mothAt(float f) { return view*vec2(0.53*sin(f*1.45),0.32*cos(f*2.13)); }
vec2 stalk(vec2 eye,float a,float f) {
    return eye*(1.0+1.55*f)+40.0*sin(7.0*f-t*2.0+idx)*f*dir(a+1.57);
}
void main() {
    vec2 moth=mothAt(t);
    if (kind==0.0) glow(moth,460.0,c(0),0.59);
    else if (kind==1.0) circle((seed.zw*2.0-1.0)*view,1.0+hash(idx+2.0)*2.0,c(1),0.55+0.35*sin(idx+t*2.0));
    else if (kind<=5.0) {
        float a=(idx+0.5+layer*0.25)*tau/seed.z+0.08*sin(t*0.6);
        vec3 q=audio((idx+layer*3.0)*0.72);
        float reach=layer==0.0?0.89:0.61+0.08*sin(4.0*a+t)-0.12*q.x;
        vec2 eye=view*reach*dir(a)+13.0*dir(t+idx);
        float r=(layer==0.0?22.0:40.0)*(1.0+0.22*q.y);
        vec3 col=palette[2+int(mod(idx,3.0))];
        if (kind==2.0) {
            vec2 p=stalk(eye,a,u);
            stroke(p,stalk(eye,a,u+0.001)-p,r*1.32,c(5),1.0);
        } else if (kind<5.0) {
            float v=part/19.0;
            circle(stalk(eye,a,v),r*(kind==3.0?0.62-0.47*v:0.55-0.44*v),kind==3.0?col:c(5),kind==3.0?0.68-v*0.55:1.0);
        } else {
            float aperture=1.0-(0.32+0.66*q.x)*ease(1.0-abs(sin(1.35*t-a*2.0))*7.0);
            vec2 pupil=eye+(moth-eye)/max(1.0,length(moth-eye))*r*0.34;
            if (part==0.0) circle(eye,r,col,1.0);
            if (part==1.0) circle(eye,r*0.92,c(6),1.0);
            if (part==2.0) circle(eye,r*0.84,c(7),1.0);
            if (part==3.0) circle(pupil,r*0.47,col,1.0);
            if (part==4.0) circle(pupil,r*(0.23+0.15*q.z),c(8),1.0);
            if (part==5.0) circle(pupil-vec2(0.14,0.16)*r,r*0.112,c(9),1.0);
            if (part>=2.0) gl_Position.y=mix(eye.y*projection.y,gl_Position.y,aperture);
        }
    } else if (kind==6.0) circle(mothAt(t-idx*0.013)+idx*0.32*dir(idx*0.7),5.0-idx*0.08,c(10),(1.0-idx/56.0)*0.83);
    else if (kind==7.0) glow(moth,106.0+28.0*bass,c(11),0.86);
    else if (kind==8.0) {
        vec2 tip=moth+vec2(idx*(32.0+14.0*sin(18.0*t)+16.0*treble),part==0.0?-36.0:24.0);
        vec2 control=tip+(edge<0.0?vec2(0,23):vec2(-idx*29.0,-8));
        plot(mix(mix(moth,control,u),mix(control,tip,u),u),part==0.0?c(12):c(13),1.0);
    } else circle(moth,7.0,c(14),1.0);
}
