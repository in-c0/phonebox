"""How far Carry is from the row it rides, frame by frame, from the recording alone. Phone pixels (1080 wide). follow.py <webm>...
Record on an emulator from the host (adb emu screenrecord): the recorder on the device drops frames. Settings, Carry sitting on a row, slow swipes.
The list is located by matching a whole screen of its text against a stitched reference, so jumps of any size are found."""
import sys, subprocess, numpy as np
W,H=540,1200
def run(src):
    raw=subprocess.run(["ffmpeg","-v","error","-i",src,"-fps_mode","passthrough","-vf",f"scale={W}:{H}","-f","rawvideo","-pix_fmt","rgb24","-"],capture_output=True).stdout
    f=np.frombuffer(raw,np.uint8).reshape(-1,H,W,3).astype(np.int16)
    txt=(f[:,420:1060,95:215].mean(3)<120).astype(np.float32)[:,:,::2]                       # words of the rows, below the pinned header
    def eye(a):
        m=(abs(a[...,0]-255)<9)&(abs(a[...,1]-247)<9)&(abs(a[...,2]-227)<12); m[:150]=0; m[:,:225]=0; ys=np.nonzero(m)[0]; return ys.max() if len(ys)>25 else np.nan
    e=np.array([eye(a) for a in f]); ref=txt[0]; off=0; n=ref.shape[0]; row=[]; refs=[(0,ref)]
    def match(a,b):                                                                          # b = a moved up by s
        best=(-1,0)
        for s in range(-420,421):
            x=a[max(0,s):n+min(0,s)]; y=b[max(0,-s):n+min(0,-s)]; d=x.sum()+y.sum(); v=2*(x*y).sum()/d if d>60 else 0
            if v>best[0]: best=(v,s)
        return best
    prev=None; bad=0
    for i in range(len(f)):
        if prev is not None and np.array_equal(txt[i],prev): row.append(row[-1]); continue
        v,s,o=max((*match(r,txt[i]),o) for o,r in refs); row.append(o+s if v>.6 else np.nan); bad+=v<=.6; prev=txt[i]
        if v>.6 and min(abs(o+s-q) for q,_ in refs)>200 and len(refs)<6: refs.append((o+s,txt[i]))
    row=np.array(row,float); still=np.r_[0,np.diff(row)]==0; err=(e+row)*2; err-=np.nanmedian(err[:15]); d=np.abs(np.diff(row))*2
    mv=np.r_[False,d>0]; x=np.abs(err[mv]); x=x[~np.isnan(x)]; v=d[d>0]
    fr=np.nanmax(np.c_[np.r_[v,v[-1]][:len(x)]],1) if len(v) else v
    end=[i for i in range(len(row)) if mv[i] and not mv[i+1:i+16].any()]; rest=[abs(err[min(len(err)-1,i+15)]) for i in end]
    print(f"{src.split('/')[-1]}: {len(x)} moving frames ({bad} unreadable), error median {np.median(x):.0f} p95 {np.percentile(x,95):.0f} max {x.max():.0f} px; row moves median {np.median(v):.0f} p95 {np.percentile(v,95):.0f} px a frame; after it stopped {np.nanmedian(rest):.0f} px")
for s in sys.argv[1:]: run(s)
