uniform lowp vec3 palette[6];
#include "geometry.glsl"

vec2 filament(float f,float v) {
    bool upper=part>0.0;
    vec3 q=audio(v*11.0+(upper?0.0:3.0));
    float arch=max(0.0,sin(f*pi));
    float spread=0.57+0.37*bass+0.045*sin(t*2.4);
    float feather=sin(17.0*v-3.0*f+t*1.5)*q.y;
    float reach=upper?266.0-145.0*v+16.0*feather:192.0-149.0*v+12.0*feather;
    float height=upper?-206.0+204.0*v:104.0+111.0*v;
    float z=arch*(reach+41.0*cos(f*pi)+19.0*q.y);
    float lift=arch*(height+(upper?-87.0:58.0)*cos(f*pi)+14.0*sin(6.0*f+t+v*5.0)*q.y);
    return vec2(layer*(9.0+z*min(1.55,view.x/278.0)*spread),lift+(upper?-21.0:18.0));
}
vec2 antenna(float v) {
    return vec2(layer*(6.0+86.0*v*v+13.0*v*sin(6.0*v+t)),-51.0-v*(105.0+29.0*mid));
}
void main() {
    if (kind==0.0) glow(vec2(0),410.0,c(4),0.8);
    else if (kind==1.0) {
        vec2 p=vec2((seed.z*2.0-1.0)*view.x+12.0*sin(idx+t),view.y-mod(seed.w*2.0*view.y+t*(14.0+17.0*seed.z),2.0*view.y));
        circle(p,0.6+1.6*part,c(3),0.08+(0.22+0.4*treble)*layer);
    } else if (kind==2.0) {
        float width=min(1.55,view.x/278.0);
        if (idx==0.0) glow(vec2(layer*142.0*width,-65),235.0,c(0),0.1+0.13*bass);
        else glow(vec2(layer*91.0*width,112),157.0,c(1),0.19+0.11*mid);
    } else if (kind<=6.0) {
        float v=seed.z;
        vec3 q=audio(v*11.0+(part>0.0?0.0:3.0));
        vec3 col=mix(part>0.0?c(2):c(1),part>0.0?c(0):c(3),0.5+0.5*cos(v*tau+t*0.41));
        if (kind==3.0) {
            vec2 p=filament(u,v);
            stroke(p,filament(u+0.001,v)-filament(u-0.001,v),seed.w,col,
                seed.w>2.0?0.15:(seed.w>0.0?0.95:0.46+0.52*(1.0-v)));
        } else if (kind==6.0) {
            float f=0.23+0.088*idx+u*0.07;
            vec2 p=filament(f,u);
            stroke(p,filament(f+0.00007,u+0.001)-p,0.0,c(5),0.3+0.38*treble);
        } else {
            float phase=fract(t*(0.22+0.08*seed.w)+idx*0.618);
            vec2 p=filament(phase,v);
            float strength=max(0.0,sin(phase*pi));
            float r=(1.1+4.0*hash(idx+8.0)*q.z)*strength;
            if (kind==4.0) glow(p,5.0+r*3.0,col,0.62*strength);
            else circle(p,r,c(3),0.45+0.54*q.z);
        }
    } else if (kind==7.0) stroke(antenna(u),antenna(u+0.001)-antenna(u),1.7,c(0),0.8);
    else if (kind==8.0) {
        vec2 p=vec2(0,idx*10.0);
        float r=11.0-abs(idx)*0.77+6.0*bass;
        if (part==0.0) glow(p,r*2.4,c(3),0.24);
        else circle(p,r,mix(c(1),c(3),1.0-abs(idx)*0.08),1.0);
    } else glow(vec2(0),42.0+48.0*bass,c(3),0.55);
}
