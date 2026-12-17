#version 300 es
precision highp float;
uniform vec2 uResolution;
uniform vec2 uOrigin;
uniform float uScale;
// 3 vec4s per eye: center/size, gaze/tilt/upper, lower/curvature/tension/intensity.
uniform vec4 uLeft[3];
uniform vec4 uRight[3];
out vec4 fragColor;
struct Eye { vec2 center; vec2 size; vec2 gaze; float tilt; float upperOpen; float lowerOpen; float curvature; float tension; float intensity; };
Eye unpackEye(vec4 a, vec4 b, vec4 c) { return Eye(a.xy,a.zw,b.xy,b.z,b.w,c.x,c.y,c.z,c.w); }
mat2 rot(float a) { float c=cos(a),s=sin(a); return mat2(c,-s,s,c); }
float fillShape(float d) { float aa=max(fwidth(d),0.0004); return 1.0-smoothstep(-aa,aa,d); }
// Geometry and pupil treatment from the owner's approved Shadertoy iteration.
vec3 drawEye(vec2 uv, Eye e) {
    vec2 p=rot(e.tilt)*(uv-e.center); p/=max(e.size,vec2(0.001));
    float x=p.x;
    float arch=sqrt(max(0.0,1.0-x*x));
    float muscle=max(0.0,1.0-x*x);
    float spine=e.curvature*muscle;
    float upper=spine+arch*e.upperOpen*(1.0-0.15*x)-e.tension*0.012*arch;
    float lower=spine-arch*e.lowerOpen+e.tension*0.008*arch;
    float d=max(max(p.y-upper,lower-p.y),abs(x)-1.0)*min(e.size.x,e.size.y);
    float body=fillShape(d);
    vec2 q=(p-e.gaze)/vec2(0.25,0.43);
    float pupilD=(length(q)-1.0)*min(e.size.x,e.size.y)*0.25;
    float pupil=fillShape(pupilD)*smoothstep(0.07,0.20,e.upperOpen+e.lowerOpen);
    vec3 ivory=vec3(1.0,0.968,0.89);
    vec3 color=ivory*body*(1.0-pupil);
    color+=ivory*exp(-max(d,0.0)*95.0)*0.025*(1.0-body);
    return color*e.intensity;
}
void main() {
    vec2 uv=(gl_FragCoord.xy-uOrigin)/max(uScale,1.0);
    vec3 color=drawEye(uv,unpackEye(uLeft[0],uLeft[1],uLeft[2]))+drawEye(uv,unpackEye(uRight[0],uRight[1],uRight[2]));
    fragColor=vec4(clamp(color,0.0,1.0),1.0);
}
