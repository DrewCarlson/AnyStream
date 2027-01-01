uniform lowp vec3 palette[5];
#include "geometry.glsl"

void main() {
    float cy=35.0;
    vec3 gold=c(3);
    if (kind==0.0) { glow(vec2(0,cy),420.0,c(4),0.7); return; }
    if (kind==1.0) {
        vec2 grid=vec2(idx+0.5*layer,layer*0.8660254);
        float r=length(grid)*seed.z;
        float a=atan(grid.y,grid.x);
        vec3 q=audio(r*2.75);
        float blade=pow(0.5+0.5*cos(5.0*a-r*0.55+t*0.91),2.0);
        float fade=1.0-pow(r/16.0,3.0);
        float h=5.0+fade*(12.0+73.0*q.x+blade*(13.0+101.0*q.y));
        float dx=seed.z*17.5*1.73205, dy=seed.z*17.5*0.91;
        vec2 p=vec2(grid.x*dx,layer*dy+cy-h);
        vec2 l=p+vec2(-dx*0.48,dy*0.315),right=p+vec2(dx*0.48,dy*0.315);
        vec2 front=p+vec2(0,dy*0.64),back=p-vec2(0,dy*0.64);
        float lit=min(1.0,q.x*0.8+blade*q.y*0.72);
        vec3 top=mix(c(0),mix(c(1),c(2),lit),fade*(0.23+0.77*lit));
        vec3 surface=mix(top,gold,q.z*fade*0.59);
        if (part==2.0) facet(l,front,right,back,surface,1.0);
        else if (part==3.0) triangle(l,back,vec2(l.x,p.y-dy*0.315),surface,1.0);
        else if (part==4.0) triangle(right,vec2(right.x,p.y-dy*0.315),back,surface,1.0);
        else if (part<7.0) {
            bool left=part==0.0||part==5.0;
            vec2 a1=left?l:front, a2=left?front:right;
            vec2 down=vec2(0,part<2.0?h:1.4);
            vec3 wall=mix(c(0),top,left?0.46:0.16);
            facet(a1,a2,a2+down,a1+down,part<2.0?wall:mix(top,gold,fade*(0.19+q.z*0.77)),1.0);
        } else {
            float spark=ease((q.z*0.59-seed.w)/0.28);
            vec2 star=p-vec2(0,q.z*fade*(23.0+74.0*hash(layer+idx*798.0)));
            if (part==7.0) line(p,star,1.0,gold,fade*0.32*spark);
            else circle(star,1.0+2.0*q.z,gold,spark);
        }
    } else {
        vec2 center=vec2(0,cy-160.0-44.0*bass);
        float radius=37.0+19.0*bass;
        vec2 apex=center-vec2(0,radius*1.3),bottom=center+vec2(0,radius*1.3);
        float a=idx*tau/6.0+t*0.74;
        vec2 p=center+radius*vec2(1,0.33)*dir(a);
        vec2 q=center+radius*vec2(1,0.33)*dir(a+tau/6.0);
        float opacity=step(0.0,sin(a+tau/12.0));
        float f=0.5+0.5*cos(a+tau/12.0);
        if (kind==2.0) glow(center,150.0,c(2),0.23+0.45*bass);
        if (kind==3.0) line(bottom,vec2(0,cy-30.0),1.5,gold,0.5);
        if (kind==4.0) triangle(apex,p,q,mix(c(2),gold,f),opacity);
        if (kind==5.0) triangle(bottom,p,q,mix(c(1),c(2),f),opacity);
        if (kind==6.0) line(p,q,1.4,gold,opacity);
        if (kind==7.0) line(apex,p,1.0,gold,opacity);
    }
}
