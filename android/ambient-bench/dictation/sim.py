"""Desktop reproduction of the dictation path with the phone's models (whisper base-q5_1, Silero v6.2.0).
Ports Segmenter (old = 0.2.9, new = 0.2.10) and SpeechSpans; VAD and Whisper are the same whisper.cpp v1.9.6 calls."""
import numpy as np, soundfile as sf, subprocess, sys, math, re
R=16000; import os; W=os.environ['WHISPER_CLI']; M=os.environ['WHISPER_MODEL']; V=os.environ['VAD_MODEL']  # clips: s0/s1/s3.wav (16 kHz mono Korean sentences) next to this file
PROMPT='자비스, 클로드, 지피티, 메타.'
def load(p,db):
    a,_=sf.read(p,dtype='float32'); return a*(10**(db/20)/max(np.sqrt((a**2).mean()),1e-9))
def pink(n,db,seed):
    rng=np.random.default_rng(seed); w=np.fft.rfft(rng.normal(size=n)); f=np.arange(len(w)); f[0]=1; a=np.fft.irfft(w/np.sqrt(f),n)
    return (a/np.sqrt((a**2).mean())*10**(db/20)).astype('float32')
def segment(x,new):
    START,END,MAX,MIN,FLOOR,RISE=8.0,0.8,15,0.35,-62.0,0.03
    bg=None; ins=False; sil=0; cur=[]; out=[]; pre=np.zeros(0,'float32')
    for i in range(0,len(x)-1599,1600):
        b=x[i:i+1600]; db=10*math.log10((b**2).mean()+1e-12)
        if bg is None: bg=max(db,FLOOR) if new else db
        if not ins:
            if db>=bg+START: ins=True; sil=0; cur=[pre[-4800:]]
            else:
                bg=0.7*bg+0.3*db if db<bg else 0.98*bg+0.02*db
                if new: bg=max(bg,FLOOR)
        pre=np.concatenate([pre,b])[-4800:]
        if not ins: continue
        cur.append(b); sil=sil+0.1 if db<bg+5 else 0
        if new and db>bg: bg+=(db-bg)*RISE
        n=sum(len(c) for c in cur)
        if sil>=END or n>=R*MAX:
            seg=np.concatenate(cur); ins=False
            if len(seg)>=R*MIN: out.append((i/R,seg))
    return out
def probs(seg):
    sf.write('tmp.wav',(np.clip(seg,-1,1)*32767).astype('int16'),R,subtype='PCM_16')
    o=subprocess.run(['./vadprobs',V,'tmp.wav'],capture_output=True,text=True).stdout.split()
    return np.array([float(v) for v in o])
def trim(seg,p):
    sp=(p>0.5).sum()*(len(seg)/len(p))/R
    if len(p)==0 or sp<0.25: return None,sp
    per=len(seg)/len(p); raw=[]; i=0
    while i<len(p):
        if p[i]>0.5:
            j=i
            while j+1<len(p) and p[j+1]>0.5: j+=1
            raw.append([int(i*per),int((j+1)*per)]); i=j+1
        else: i+=1
    out=[]
    for a,b in raw:
        a=max(a-4000,0); b=min(b+4000,len(seg))
        if out and a-out[-1][1]<=9600: out[-1][1]=max(out[-1][1],b)
        else: out.append([a,b])
    parts=[]
    for k,(a,b) in enumerate(out):
        if k: parts.append(np.zeros(3200,'float32'))
        parts.append(seg[a:b])
    return np.concatenate(parts),sp
def whisper(seg,sns):
    sf.write('w.wav',(np.clip(seg,-1,1)*32767).astype('int16'),R,subtype='PCM_16')
    pos=(len(seg)*50+15999)//16000+64; ac=min(max(((pos+63)//64)*64,512),1500); mt=min(len(seg)*12//16000+24,224)
    a=[W,'-m',M,'-l','ko','-nt','-np','-t','2','--prompt',PROMPT,'-f','w.wav','-ac',str(ac),'-nf']+(['-sns'] if sns else [])
    return ' '.join(subprocess.run(a,capture_output=True,text=True).stdout.split())
def old_gate(sp,dur): return sp>=0.3 and (sp>=1.5 or sp/dur>=0.15)
if __name__=='__main__':
    for name,noise_db in [('quiet room, noise suppressor gating (-50 dB room noise)',-50),('louder room (-42 dB)',-42)]:
        n=R*40; x=pink(n,noise_db,7); x[:R*2]*=0.003   # 2 s gated to near-silence, then ordinary room noise
        for t,(f,db) in {6:('s3.wav',-27),14:('s1.wav',-27),24:('s0.wav',-27)}.items():
            s=load(f,db); x[R*t:R*t+len(s)]+=s
        print(f'\n## {name}: speech at 6 s ("뭐야?"), 14 s ("이거 왜 이렇게 안 돼?"), 24 s ("회의 … 예약은 하지 마.")')
        for label,new in [('0.2.9',False),('0.2.10',True)]:
            print(f'[{label}]')
            for t,seg in segment(x,new):
                dur=len(seg)/R; p=probs(seg)
                if new:
                    sp_seg,sp=trim(seg,p)
                    if sp_seg is None: print(f'  cut ends {t:5.1f}s len {dur:4.1f}s speech {sp:.2f}s -> skipped'); continue
                    print(f'  cut ends {t:5.1f}s len {dur:4.1f}s speech {sp:.2f}s -> whisper on {len(sp_seg)/R:.1f}s: "{whisper(sp_seg,False)}"')
                else:
                    sp=(p>0.5).sum()*(len(seg)/len(p))/R
                    if not old_gate(sp,dur): print(f'  cut ends {t:5.1f}s len {dur:4.1f}s speech {sp:.2f}s -> skipped (no speech)'); continue
                    print(f'  cut ends {t:5.1f}s len {dur:4.1f}s speech {sp:.2f}s -> whisper on {dur:.1f}s: "{whisper(seg,False)}"')
