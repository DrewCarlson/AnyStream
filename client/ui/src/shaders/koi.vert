uniform lowp vec3 palette[7];
#include "geometry.glsl"

vec2 pathAt(float v) {
    float a=idx*tau/seed.z+t*0.52-v*0.56;
    float r=0.63+0.14*sin(idx*4.0+t+v)+0.073*bass;
    return view*r*vec2(cos(a),sin(2.0*a+0.32*sin(t)));
}
void main() {
    if (kind==0.0) { glow(vec2(-150,-220),740.0,c(0),0.56); return; }
    if (kind==1.0) {
        float v=fract(t*0.36+seed.z);
        ring(view*(vec2(seed.w,layer)*2.0-1.0),(90.0+part*12.0)*v,1.4,c(1),(1.0-v)*(0.08+treble*0.66));
        return;
    }
    float v=part/50.0;
    vec3 col=palette[2+int(mod(idx,3.0))];
    vec2 p=pathAt(v);
    vec2 d=pathAt(v+0.02)-p;
    vec2 n=normal(d);
    p+=n*(v*v*(10.0+28.0*mid)*sin(6.0*t-8.0*v+idx));
    vec2 last=pathAt(v+0.02)+normal(pathAt(v+0.04)-pathAt(v+0.02))*(pow(v+0.02,2.0)*(10.0+28.0*mid)*sin(6.0*t-8.0*(v+0.02)+idx));
    float w=3.0+17.0*pow(max(0.0,sin((0.25+0.75*v)*pi)),2.0)*(1.0+0.2*mid);
    if (kind==2.0) line(p,p+n*layer*34.0+d*5.0,10.0,col,0.72);
    else if (kind==3.0) {
        bool stripe=(part>=18.0 && part<=24.0)||(part>=33.0 && part<=36.0);
        if (layer==1.0) line(p,last,2.0*w,stripe?c(5):col,1.0);
        else circle(p,w,stripe?c(5):col,1.0);
    } else circle(p+n*layer*9.0,2.6,c(6),1.0);
}
