precision mediump float;
uniform mediump float pixels;
varying lowp vec4 ink;
varying mediump vec4 field;
varying mediump float mode;
void main() {
    float coverage=1.0;
    if (mode==3.0) {
        vec2 d=field.xy/field.w;
        float v=length(d+vec2(0.29,0.41))/1.54;
        vec3 color=mix(vec3(1.0,0.98,0.93),ink.rgb,min(1.0,v*3.0));
        color=mix(color,vec3(0.02,0.09,0.14),clamp(1.0-abs(v*3.0-2.0),0.0,1.0));
        gl_FragColor=vec4(color,clamp(0.5+(field.w-length(field.xy))*pixels,0.0,1.0));
        return;
    }
    if (mode>3.5) {
        vec2 d=abs(field.xy)-field.zw;
        coverage=0.5+(mode-4.0-length(max(d,0.0)))*pixels;
    } else if (mode>1.5) {
        coverage=1.0-length(field.xy);
    } else if (mode>0.5) {
        coverage=0.5+(field.w-abs(length(field.xy)-field.z))*pixels;
    }
    gl_FragColor=vec4(ink.rgb,ink.a*clamp(coverage,0.0,1.0));
}
