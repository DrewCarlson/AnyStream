precision mediump float;
varying lowp vec4 ink;
varying mediump vec4 field;

void main() {
    gl_FragColor=vec4(ink.rgb,ink.a*clamp(field.w-abs(field.x),0.0,1.0));
}
