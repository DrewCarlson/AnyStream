precision mediump float;
uniform lowp vec3 palette[13];
uniform mediump float pixels;
varying mediump vec4 field;
varying mediump vec4 lows;
varying mediump vec4 highs;
float sampleBand(vec4 values,float v) {
    return v<1.0?mix(values.x,values.y,v):(v<2.0?mix(values.y,values.z,v-1.0):mix(values.z,values.w,v-2.0));
}
vec3 ramp(float v) {
    vec3 rgb=palette[0];
    for (int i=1;i<10;++i) rgb=mix(rgb,palette[i],clamp(v-float(i)+1.0,0.0,1.0));
    return rgb;
}
void main() {
    float raw=log(max(0.001,field.x)/0.197)/log(1.166);
    float delay=clamp((25.0-raw)*0.12,0.0,3.0);
    float level=raw-log(1.0-0.084*sampleBand(lows,delay))/log(1.166);
    float high=sampleBand(highs,delay);
    float nearest=floor(level+0.5);
    vec3 rgb=level<0.0?palette[12]:ramp(min(25.0,floor(level))*0.36);
    if (nearest>=0.0 && nearest<=25.0) {
        float width=max(0.0001,length(field.yz)/max(0.001,field.x)/log(1.166)/pixels);
        float d=abs(level-nearest)/width;
        rgb=mix(rgb,palette[10],0.62*clamp(1.0-d,0.0,1.0));
        if (mod(nearest,4.0)==1.0) {
            float line=clamp(0.5+(0.45+1.5*high)*pixels-d,0.0,1.0);
            rgb=mix(rgb,palette[11],line*(0.17+0.8*high));
        }
    }
    gl_FragColor=vec4(rgb,1.0);
}
