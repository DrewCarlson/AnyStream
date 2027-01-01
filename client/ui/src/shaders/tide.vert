uniform lowp vec3 palette[10];
#include "geometry.glsl"

float crest(float x,vec3 q,float phase) {
    float a=x*0.006+phase;
    return view.y*(-0.07+layer*0.242)+(52.0+q.x*49.0)*sin(a)+24.0*sin(2.0*a+0.8)
        +(7.0+q.y*15.0)*sin(3.0*a+1.3)+0.85*sin(x*0.19+t);
}
void main() {
    vec2 sun=-view*vec2(0.31,0.29);
    if (kind==0.0) { circle(sun,178.0+22.0*bass,c(0),1.0); return; }
    if (kind==5.0) {
        circle((seed.zw*2.0-1.0)*view,(1.0+0.5*floor(part/2.0))*0.5,mod(part,2.0)==0.0?c(9):c(6),0.21);
        return;
    }
    vec3 q=audio(layer*3.0);
    float phase=t*0.69+layer*1.22;
    float x=view.x*(2.0*u-1.0);
    if (kind==1.0) plot(vec2(x,edge<0.0?crest(x,q,phase):view.y+1.0),palette[int(layer)+1],1.0);
    if (kind==2.0) {
        float d=idx*seed.z;
        float y=crest(x+d*0.42,q,phase);
        float top=max(crest(x,q,phase)+1.0,y+d+3.0+sin(x*0.04+phase)*idx*0.46);
        stroke(vec2(x,top),vec2(1.0,crest(x+d*0.42+1.0,q,phase)-y),idx<2.0?3.0:0.0,
            idx<2.0?c(6):c(7),idx<2.0?1.0:0.52-idx*0.022);
    }
    if (kind==3.0) {
        float z=sun.x+45.0*sin(t*2.0+seed.z*7.0+layer)+(seed.w-0.5)*(260.0-28.0*layer);
        float y=crest(z,q,phase)+seed.z*115.0;
        float end=z+6.0+hash(idx+28.0)*50.0;
        float mask=step(max(crest(end,q,phase)+4.0,crest((z+end)*0.5,q,phase)+3.0),y);
        line(vec2(z,y),vec2(end,y-3.0),1.0+hash(idx+7.0)*5.0,mod(idx,4.0)==0.0?c(6):c(0),mask);
    }
    if (kind==4.0) {
        float z=(seed.z*2.0-1.0)*view.x;
        float jump=(1.0-sin(z*0.006+phase))*0.5*(10.0+52.0*q.z)*seed.w;
        circle(vec2(z+sin(t*3.0+idx)*6.0,crest(z,q,phase)-jump),0.8+hash(idx+31.0)*2.6,layer==0.0?c(8):c(6),1.0);
    }
}
