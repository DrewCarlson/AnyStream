uniform lowp vec3 palette[12];
#include "geometry.glsl"

vec2 orbit(float a) {
    vec2 p=rot(vec2(77.0*(sin(a)+2.0*sin(2.0*a)),72.0*(cos(a)-2.0*cos(2.0*a))),t*0.23);
    p.x*=min(1.45,view.x/360.0);
    return p;
}
// Walk out from the back of the trefoil in increasing depth order.
// 156 keys make three identical cycles. For 104 keys, 35*3 mod 104 is 1.
float keyIndex(float slot,float n,float phase) {
    float copies=n==156.0?3.0:1.0;
    float cycle=n/copies;
    float rank=floor(slot/copies);
    float back=cycle*(0.25-3.0*phase/tau);
    float start=floor(back+0.5);
    float delta=(back>start?1.0:-1.0)*(mod(rank,2.0)==0.0?-1.0:1.0)*ceil(rank*0.5);
    float k=mod(start+delta,cycle);
    return copies==3.0?k+mod(slot,3.0)*cycle:mod(k*35.0,n);
}
void main() {
    if (kind==0.0) {glow(vec2(0),440.0,c(0),0.6);return;}
    if (kind==1.0) {
        float a=idx*tau/100.0-t*0.48;
        circle(orbit(a)*1.36,2.0-sin(3.0*a),c(1),0.53);
        return;
    }
    float n=seed.z;
    float i=keyIndex(idx,n,t*0.33);
    float a=i*tau/n+t*0.33;
    vec3 q=audio(min(i,n-i)*0.43);
    vec2 p=orbit(a),d=orbit(a+0.01)-orbit(a-0.01);
    float z=0.5-0.5*sin(3.0*a);
    bool minorKey=mod(i,7.0)!=0.0 && mod(i,7.0)!=3.0;
    float span=(18.0+38.0*z)*(minorKey?0.69:1.0);
    vec2 axis=normal(d)*cos(3.0*a+t*0.7)+vec2(0.44,-0.8)*sin(3.0*a+t*0.7);
    vec2 hinge=p-axis*span;
    vec2 tip=p+axis*span*(1.0+q.x*0.8)-vec2(0,q.y*32.0);
    vec2 w=d*0.93*156.0/n;
    vec2 extrude=vec2(4,9.0+q.z*11.0);
    vec3 col=minorKey?mix(c(2),c(3),q.y):mix(c(4),c(5),q.x);
    vec3 shade=mix(c(6),col,0.32+0.68*z);
    if (part==0.0) facet(hinge-w,tip-w,tip-w+extrude,hinge-w+extrude,c(7),1.0);
    else if (part==1.0) facet(tip-w,tip+w,tip+w+extrude,tip-w+extrude,mix(c(8),shade,0.55),1.0);
    else if (part==2.0) facet(hinge-w,tip-w,tip+w,hinge+w,shade,1.0);
    else if (part==3.0) {
        vec2 lip=vec2(0,1.5+q.z*2.0);
        facet(tip-w,tip+w,tip+w+lip,tip-w+lip,c(9),0.5+0.5*z);
    } else if (mod(i,7.0)!=0.0) plot(view+1.0,shade,0.0);
    else {
        vec2 satellite=tip+axis*(22.0+45.0*q.z);
        if (part==4.0) line(tip,satellite,1.7,shade,1.0);
        if (part==5.0) glow(satellite,19.0,c(10),0.74);
        if (part==6.0) circle(satellite,3.0+4.0*q.x,c(11),1.0);
    }
}
