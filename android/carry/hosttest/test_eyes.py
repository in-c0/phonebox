import ctypes as C, os, math
from pathlib import Path
from PIL import Image,ImageDraw
os.environ['EGL_PLATFORM']='surfaceless'
E=C.CDLL('libEGL.so.1'); G=C.CDLL('libGLESv2.so.2')
I=C.c_int; U=C.c_uint; F=C.c_float; V=C.c_void_p; P=C.POINTER
def bind(lib,name,r,*a):
    f=getattr(lib,name);f.restype=r;f.argtypes=a;return f
display=bind(E,'eglGetDisplay',V,V)(None)
major=I();minor=I();assert bind(E,'eglInitialize',U,V,P(I),P(I))(display,C.byref(major),C.byref(minor))
assert bind(E,'eglBindAPI',U,U)(0x30A0)
attrs=(I*13)(0x3033,1,0x3040,0x40,0x3024,8,0x3023,8,0x3022,8,0x3021,8,0x3038)
config=V();n=I();assert bind(E,'eglChooseConfig',U,V,P(I),P(V),I,P(I))(display,attrs,C.byref(config),1,C.byref(n)) and n.value
W,H=540,360
surface=bind(E,'eglCreatePbufferSurface',V,V,V,P(I))(display,config,(I*5)(0x3057,W,0x3056,H,0x3038))
ctx=bind(E,'eglCreateContext',V,V,V,V,P(I))(display,config,None,(I*3)(0x3098,3,0x3038))
assert bind(E,'eglMakeCurrent',U,V,V,V,V)(display,surface,surface,ctx)
create=bind(G,'glCreateShader',U,U); source=bind(G,'glShaderSource',None,U,I,P(C.c_char_p),P(I)); compile=bind(G,'glCompileShader',None,U)
def shader(typ,src):
    s=create(typ); b=C.c_char_p(src.encode()); source(s,1,C.byref(b),None);compile(s)
    ok=I();bind(G,'glGetShaderiv',None,U,U,P(I))(s,0x8B81,C.byref(ok))
    if not ok.value:
        buf=C.create_string_buffer(4096);bind(G,'glGetShaderInfoLog',None,U,I,P(I),V)(s,4096,None,buf);raise Exception(buf.value)
    return s
vs=shader(0x8B31,'#version 300 es\nlayout(location=0) in vec2 p; void main(){gl_Position=vec4(p,0.,1.);}')
fs=shader(0x8B30,(Path(__file__).resolve().parents[1] / 'src/main/assets/eyes.frag').read_text())
p=bind(G,'glCreateProgram',U)();attach=bind(G,'glAttachShader',None,U,U);attach(p,vs);attach(p,fs);bind(G,'glLinkProgram',None,U)(p)
ok=I();bind(G,'glGetProgramiv',None,U,U,P(I))(p,0x8B82,C.byref(ok));assert ok.value
bind(G,'glUseProgram',None,U)(p)
loc=lambda name: bind(G,'glGetUniformLocation',I,U,C.c_char_p)(p,name.encode())
bind(G,'glUniform2f',None,I,F,F)(loc('uOrigin'),W/2,H*.54)
bind(G,'glUniform1f',None,I,F)(loc('uScale'),1.28*min(W,H))
vao=U();bind(G,'glGenVertexArrays',None,I,P(U))(1,C.byref(vao));bind(G,'glBindVertexArray',None,U)(vao)
vbo=U();bind(G,'glGenBuffers',None,I,P(U))(1,C.byref(vbo));bind(G,'glBindBuffer',None,U,U)(0x8892,vbo);data=(F*6)(-1,-1,3,-1,-1,3)
bind(G,'glBufferData',None,U,C.c_ssize_t,V,U)(0x8892,C.sizeof(data),data,0x88E4)
bind(G,'glEnableVertexAttribArray',None,U)(0);bind(G,'glVertexAttribPointer',None,U,I,U,C.c_ubyte,I,V)(0,2,0x1406,0,0,None)
bind(G,'glViewport',None,I,I,I,I)(0,0,W,H)
def pose(s,u,l,c,intensity,x=0,y=0,w=1,h=1,gx=None,gy=.12,tilt=None,tension=0):
    return [s*.155+x,y,.116*w,.132*h,-s*.12 if gx is None else gx,gy,-s*.06 if tilt is None else tilt,u,l,c,tension,intensity]
def rest(s):return pose(s,.035,.0252,-.22,.45,gx=0,gy=0)
def ready(s):return pose(s,1,.72,0,1)
def lerp(a,b,t):t=max(0,min(1,t));t=t*t*(3-2*t);return [x+(y-x)*t for x,y in zip(a,b)]
def wake(s,t):
    t-=135 if s>0 else 0
    a=rest(s); sq=a.copy();sq[1]=-.016;sq[2]*=1.2;sq[3]*=.8;sq[7]=sq[8]=.015;sq[10]=.55
    pk=pose(s,.32,.20,-.12,.65,w=1.04,h=.93,gx=-s*.2,gy=.04,tilt=-s*.14)
    r=ready(s);st=r.copy();st[1]+=.025;st[2]*=.82;st[3]*=1.38;st[5]+=.18;st[6]+=s*.08
    rc=r.copy();rc[1]-=.008;rc[2]*=1.12;rc[3]*=.85;rc[5]-=.12
    if t<=0:return a
    if t<140:return lerp(a,sq,t/140)
    if t<350:return lerp(sq,pk,(t-140)/210)
    if t<520:return lerp(pk,st,(t-350)/170)
    if t<740:return lerp(st,rc,(t-520)/220)
    return lerp(rc,r,(t-740)/240)
def close(s,t):
    a,b=ready(s),rest(s); t=max(0,min(1,t/120));p=lerp(a,b,t)
    p[7]=lerp(a,b,min(1,t*1.6))[7];p[8]=lerp(a,b,max(0,min(1,(t-.14)/.86)))[8];p[10]+=.35*(1-abs(2*t-1));return p
def render(a,b):
    for name,vals in [('uLeft[0]',a),('uRight[0]',b)]:
        bind(G,'glUniform4fv',None,I,I,P(F))(loc(name),3,(F*12)(*vals))
    bind(G,'glDrawArrays',None,U,I,I)(4,0,3)
    buf=(C.c_ubyte*(W*H*4))();bind(G,'glReadPixels',None,I,I,I,I,U,U,V)(0,0,W,H,0x1908,0x1401,buf)
    assert bind(G,'glGetError',U)()==0
    return Image.frombytes('RGBA',(W,H),bytes(buf)).transpose(Image.Transpose.FLIP_TOP_BOTTOM).convert('RGB')
frames=[('Asleep',rest),('Wake 250ms',lambda s:wake(s,250)),('Wake 500ms',lambda s:wake(s,500)),('Wake 700ms',lambda s:wake(s,700)),('Ready',ready),('Closing 45ms',lambda s:close(s,45)),('Closing 90ms',lambda s:close(s,90)),('Closed',lambda s:close(s,120))]
sheet=Image.new('RGB',(W*4,(H+28)*2),'#161616');d=ImageDraw.Draw(sheet)
for i,(label,fn) in enumerate(frames):
    img=render(fn(-1),fn(1));assert img.getbbox() is not None
    x=(i%4)*W;y=(i//4)*(H+28);sheet.paste(img,(x,y));d.text((x+12,y+H+5),label,fill='white')
out=Path(__file__).resolve().parents[1] / 'build/face/eyes-gles.png';out.parent.mkdir(parents=True,exist_ok=True);sheet.save(out)
assert render(rest(-1),rest(1)).tobytes()==render(close(-1,120),close(1,120)).tobytes()
print('PASS: GLES3 shader compile/link/render; 8 frames; closed endpoints pixel-identical')
