attribute vec4 item;
attribute vec4 seed;
uniform vec2 projection;
uniform mediump float pixels;
uniform float time;
uniform vec3 bands[64];
varying lowp vec4 ink;
varying mediump vec4 field;
varying mediump float mode;
const float tau = 6.283185307;
const float pi = 3.141592654;
#define view (1.0/abs(projection))
#define t time
#define bass bands[0].x
#define mid bands[0].y
#define treble bands[0].z
#define kind item.x
#define idx item.y
#define part item.z
#define layer item.w
#define u seed.x
#define edge seed.y
#define c(n) palette[n]

float ease(float v) { return smoothstep(0.0,1.0,v); }
// Keep integer seeds and products exactly representable across GPU math libraries.
float hash(float n) {
    float x=mod(mod(n,65536.0)*157.0+113.0,4096.0);
    return fract(x*(x+1.0)/8192.0);
}
vec3 audio(float delay) {
    float d = clamp(delay,0.0,62.0);
    int k = int(d);
    return mix(bands[k],bands[k+1],fract(d));
}
vec2 dir(float angle) { return vec2(cos(angle),sin(angle)); }
vec2 rot(vec2 p,float angle) {
    vec2 d=dir(angle);
    return mat2(d.x,d.y,-d.y,d.x)*p;
}
vec2 normal(vec2 v) { return vec2(-v.y,v.x)*inversesqrt(max(0.00001,dot(v,v))); }
void plot(vec2 p,vec3 rgb,float alpha) {
    gl_Position=vec4(p*projection,0.0,1.0);
    ink=vec4(rgb,clamp(alpha,0.0,1.0));
    mode=0.0;
    field=vec4(0.0);
}
void box(vec2 p,vec2 size,vec3 rgb,float alpha) {
    plot(p+vec2(u,edge*0.5+0.5)*size,rgb,alpha);
}
void rounded(vec2 p,vec2 size,float r,vec3 rgb,float alpha) {
    box(p,size,rgb,alpha);
    field=vec4((vec2(u*2.0-1.0,edge)*size)*0.5,size*0.5-r);
    mode=4.0+r;
}
void circle(vec2 p,float r,vec3 rgb,float alpha) {
    vec2 d=vec2(u*2.0-1.0,edge)*(r+1.0/pixels);
    plot(p+d,rgb,alpha);
    mode=1.0;
    field=vec4(d,0.0,r);
}
void glow(vec2 p,float r,vec3 rgb,float alpha) {
    vec2 d=vec2(u*2.0-1.0,edge);
    plot(p+d*r,rgb,alpha);
    mode=2.0;
    field.xy=d;
}
void stroke(vec2 p,vec2 tangent,float width,vec3 rgb,float alpha) {
    float w=max(0.5/pixels,width*0.5);
    float a=edge*(w+0.6/pixels);
    plot(p+normal(tangent)*a,rgb,alpha);
    mode=1.0;
    field=vec4(a,0.0,0.0,w);
}
void line(vec2 a,vec2 b,float width,vec3 rgb,float alpha) {
    stroke(mix(a,b,u),b-a,width,rgb,alpha);
}
void ring(vec2 p,float r,float width,vec3 rgb,float alpha) {
    vec2 d=dir(u*tau)*(r+edge*(width*0.5+1.0/pixels+r*0.006));
    plot(p+d,rgb,alpha);
    mode=1.0;
    field=vec4(d,r,width*0.5);
}
void facet(vec2 a,vec2 b,vec2 d,vec2 e,vec3 rgb,float alpha) {
    plot(edge<0.0?mix(a,b,u):mix(e,d,u),rgb,alpha);
}
void triangle(vec2 a,vec2 b,vec2 d,vec3 rgb,float alpha) {
    plot(u<0.5 ? (edge<0.0?a:b) : d,rgb,alpha);
}
