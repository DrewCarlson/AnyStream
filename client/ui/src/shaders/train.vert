uniform lowp vec3 palette[18];
#include "geometry.glsl"

void main() {
    vec2 s=view;
    vec3 dark=c(3);
    if (kind==0.0) {
        vec3 sky=mix(palette[int(idx)],palette[int(idx)+1],(edge+1.0)*0.5);
        float h=(s.y+70.0)*0.5;
        box(vec2(-s.x,-s.y+idx*h),vec2(2.0*s.x,h),sky,1.0);
    } else if (kind==1.0) {
        float stride=45.0+layer*17.0;
        float travel=t*(7.0+layer*14.0);
        float id=mod(idx+floor(travel/stride)+layer*1003.0,10000.0);
        float x=idx*stride-s.x-mod(travel,stride);
        float roof=35.0-(s.y*0.64+78.0)*hash(id)+layer*33.0;
        vec3 wall=mix(c(5),dark,0.26+layer*0.31);
        vec2 mast=vec2(x+9.0,roof-45.0);
        float beacon=mod(id,4.0)==0.0?1.0:0.0;
        if (part==0.0) box(vec2(x,roof),vec2(stride+1.0,max(0.0,62.0-roof)),wall,1.0);
        else if (part==1.0) line(mast,mast+vec2(0,45),3.0,wall,beacon);
        else if (part==2.0) circle(mast,2.0+2.0*treble,c(6),beacon);
        else {
            float k=part-3.0;
            float y=roof+14.0*floor(k/4.0);
            vec3 q=audio(mod(id,8.0)*1.33);
            float lit=ease((0.24+q.y*0.62-hash(mod(id,321.0)*197.0+k))/0.32);
            bool cool=mod(id,3.0)==0.0;
            box(vec2(x+6.0+mod(k,4.0)*stride*0.22,y+8.0),vec2(stride*0.11,5),
                cool?c(7):c(4),y<54.0?lit*(cool?0.78:0.87):0.0);
        }
    } else if (kind==2.0) {
        if (idx==0.0) box(vec2(-s.x,62),vec2(2.0*s.x,20),dark,1.0);
        else box(vec2(-s.x,82),vec2(2.0*s.x,s.y-82.0),mix(c(8),c(9),edge*0.5+0.5),1.0);
    } else if (kind==3.0) {
        float v=seed.z;
        float x=s.x-mod(seed.w*2.0*s.x+t*66.0,2.0*s.x);
        float shimmer=sin(27.0*v+t*3.0+x*0.02);
        vec2 p=vec2(x+shimmer*16.0,82.0+(s.y-82.0)*v);
        line(p,p+vec2(5.0+42.0*layer,0),1.0+4.0*v,palette[10+int(mod(idx,3.0))],
            (1.0-v)*(0.33+0.25*shimmer+0.19*bass));
    } else if (kind==4.0) {
        float x=idx*219.0-s.x-mod(t*130.0,219.0);
        if (part==0.0) box(vec2(x,81),vec2(22,s.y),dark,1.0);
        else line(vec2(x+10.0,136),vec2(x+10.0+(part==1.0?70.0:-70.0),77),11.0,dark,1.0);
    } else if (kind<=6.0) {
        float x=idx*182.0-s.x-mod(t*67.0,182.0);
        if (kind==5.0) {
            if (part==0.0) rounded(vec2(x,1),vec2(178,57),7.0,c(13),1.0);
            else box(vec2(x,42),vec2(178,9),c(14),1.0);
        } else {
            vec2 p=vec2(x+8.0+part*28.0,12);
            vec3 q=audio(abs(x+89.0)/38.0);
            float warmth=ease(0.08+0.82*q.x+0.2*q.y);
            vec3 light=mix(c(15),c(16),warmth);
            if (layer==0.0) rounded(p,vec2(23,24),3.0,dark,1.0);
            else if (layer==1.0) box(p+2.0,vec2(19,20),light,1.0);
            else if (layer==2.0) circle(p+vec2(12,13),4.0,dark,1.0);
            else if (layer==3.0) box(p+vec2(7,17),vec2(10,5),dark,1.0);
            else glow(p+10.0,38.0,light,warmth*0.53);
        }
    } else if (kind<=8.0) {
        float x=idx*410.0-s.x-mod(t*235.0,410.0);
        if (kind==8.0) {
            float sag=55.0+part*13.0;
            stroke(vec2(x+410.0*u,-173.0+part*17.0+sag*sin(u*pi)),
                vec2(410,pi*sag*cos(u*pi)),2.0,dark,1.0);
        } else if (part==0.0) line(vec2(x,-204),vec2(x,s.y),11.0,dark,1.0);
        else line(vec2(x-32.0,-174),vec2(x+32.0,-174),6.0,dark,1.0);
    } else {
        vec2 p=(s-mod(seed.zw*2.0*s+t*vec2(325,525),2.0*s))*vec2(1,-1);
        line(p,p+vec2(-9,15),1.4,c(17),0.16+treble*0.22);
    }
}
