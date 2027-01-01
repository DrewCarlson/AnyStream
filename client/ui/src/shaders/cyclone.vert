uniform lowp vec3 palette[7];
#include "geometry.glsl"

void main() {
    vec3 q=audio(layer*1.2);
    float r=26.0*pow(1.23,layer)*(1.0+0.13*q.x);
    float a=t*0.32+layer*0.35+0.42*sin(layer*0.42+t)+q.y*0.23+idx*tau/seed.z;
    vec3 col=palette[int(mod(floor(idx/2.0)+layer,6.0))];
    vec2 tip=part==0.0?1.56*dir(a+0.38+q.z*0.13):1.13*dir(a+0.29);
    triangle(r*dir(a),r*tip,r*dir(a+tau/seed.z),mix(col,c(6),0.52*part),step(r,length(view)*1.04));
}
