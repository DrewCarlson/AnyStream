uniform lowp vec3 palette[13];
#include "geometry.glsl"

varying mediump vec4 lows;
varying mediump vec4 highs;
vec3 pool(vec2 d,float r) {
    float inv=1.0/(16.0+dot(d,d));
    return r*r*inv*vec3(1.0,-2.0*d*inv);
}
void main() {
    vec2 p=view*vec2(2.0*u-1.0,(idx+0.5+0.5*edge)*2.0/seed.z-1.0);
    vec2 center=vec2(min(view.x,590.0)*(0.39-0.245*bass+0.038*sin(t*0.95)),82.0*sin(t*0.76)*(1.0-0.62*bass));
    vec3 value=vec3(0);
    for (int j=0;j<2;++j) {
        float side=float(j)*2.0-1.0;
        float a=t*0.82+side*0.5;
        vec2 delta=p-side*center;
        value+=pool(delta,114.0+21.0*bass);
        value+=pool(delta-side*dir(a)*vec2(77,119),48.0+52.0*mid);
        value+=pool(delta+side*dir(a).yx*vec2(113,99),42.0+45.0*mid);
        for (int k=0;k<6;++k) {
            vec3 q=bands[k*3];
            vec2 offset=dir(a+float(k)*tau/6.0)*vec2(175.0+24.0*q.y,158);
            value+=pool(delta-side*offset,8.0+hash(float(k)+1.0)*11.0+17.0*q.z);
        }
    }
    plot(p,c(0),1.0);
    field.xyz=value;
    lows=vec4(bass,bands[5].x,bands[10].x,bands[15].x);
    highs=vec4(treble,bands[5].z,bands[10].z,bands[15].z);
}
