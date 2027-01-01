uniform lowp vec3 palette[3];
#include "geometry.glsl"

// The fill only has to erase folds where this row overtakes the preceding
// one. Everything farther down is already the clear color.
float heightAt(float x,float v) {
    vec3 q=audio(v*56.21);
    float z=x+0.32*sin(t*0.92-4.0*v);
    return view.y*(-0.34+v*1.3)-exp(-z*z*5.0)*(37.0+119.0*q.x+
        64.0*q.y*sin(10.0*x-7.0*v+t)+23.0*q.z*cos(42.0*x+5.0*v))+13.0*sin(8.0*x+12.0*v+t);
}

void main() {
    float x=u*2.0-1.0;
    float v=seed.z;
    vec3 q=audio(v*56.21);
    float z=x+0.32*sin(t*0.92-4.0*v);
    float amp=exp(-z*z*5.0);
    vec3 a=vec3(10.0*x-7.0*v+t,42.0*x+5.0*v,8.0*x+12.0*v+t);
    float peak=37.0+119.0*q.x+64.0*q.y*sin(a.x)+23.0*q.z*cos(a.y);
    float y=view.y*(-0.34+v*1.3)-amp*peak+13.0*sin(a.z);
    vec2 p=vec2(x*view.x,y);
    if (kind==0.0) {
        // Analytic slope avoids evaluating the entire ridge a second time.
        float slope=amp*(10.0*z*peak-640.0*q.y*cos(a.x)+966.0*q.z*sin(a.y))+104.0*cos(a.z);
        float w=mod(idx,3.0)==0.0?1.0+q.z:0.5/pixels;
        float d=edge*(w+0.6/pixels);
        plot(p+normal(vec2(view.x,slope))*d,mix(c(0),c(1),v),1.0);
        field=vec4(d*pixels,0.0,0.0,w*pixels+0.5);
    } else {
        if (edge>0.0) p.y=max(y,heightAt(x,seed.w))+4.0;
        plot(p,c(2),0.84);
        field.w=1.0;
    }
}
