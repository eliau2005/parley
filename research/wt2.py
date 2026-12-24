import sys,glob,json,re,numpy as np
from concurrent.futures import ProcessPoolExecutor
from zt import words,norm,dist,LINE,level
import os,difflib
PCT=float(os.environ.get('PCT','75')); MAR=float(os.environ.get('MAR','4'))
def split(a):
    """right = other side; left = mic with a delayed echo of right. Returns (mine, theirs) with the echo muted."""
    L,R=a[:,0].copy(),a[:,1]; n=320; f=len(a)//n; db=lambda x:20*np.log10(np.sqrt((x[:f*n].reshape(f,n)**2).mean(1))+1e-6)
    l,r=db(L),db(R); r=np.maximum.reduce([np.roll(r,k) for k in range(0,6)])   # echo + short room tail
    act=r>np.percentile(r,97)-25; g=np.percentile((l-r)[act],PCT) if act.sum()>50 else -99
    keep=(l>r+g+MAR)&(l>np.percentile(l,97)-30); k=np.convolve(keep,np.ones(5),"same")>=2; k=np.convolve(k,np.ones(15),"same")>0
    m=np.convolve(np.repeat(k,n).astype("f4"),np.ones(160)/160,"same"); L[:f*n]*=m[:f*n]; L[f*n:]=0
    return L,R.copy(),g
def job(p):
    a=np.fromfile(p[:-4]+".ogg.f32","<f4").reshape(-1,2); L,R,g=split(a); rw=words(level(R),"greedy"); lw=words(level(L),"greedy"); sim=lambda x,y:difflib.SequenceMatcher(None,x,y).ratio(); busy=lambda t:any(b-.35<=t<=e+.35 for _,b,e in rw)
    lw=[w for w in lw if not any(abs(w[1]-v[1])<.7 and sim(w[0].strip(",.?!"),v[0].strip(",.?!"))>=.5 for v in rw)]
    W=[(w,"אני") for w in lw]+[(w,"הצד השני") for w in rw]; W.sort(key=lambda x:x[0][1])
    T=[];
    for (t,b,e),k in W:
        if T and T[-1][1]==k and b-T[-1][3]<1.5: T[-1][2]+=" "+t; T[-1][3]=e
        else: T.append([b,k,t,e])
    ref=LINE.findall(open(p,encoding="utf-8-sig").read()); flip=p[5:9] in("wa01","wa03","wa04"); bag={}
    for w in("אני","הצד השני"):
        q=w if not flip else {"אני":"הצד השני","הצד השני":"אני"}[w]
        r=norm(" ".join(x[3] for x in ref if x[2]==q)); h=norm(" ".join(t[2] for t in T if t[1]==w)); bag[w]=(dist(r,h),len(r),len(h))
    mono=json.load(open(p[:-4]+".greedy.json")) if 0 else words(level(a.mean(1)),"greedy"); r=norm(" ".join(x[3] for x in ref))
    return p,g,bag,(dist(r,norm(" ".join(x[0] for x in mono))),len(r)),T
if __name__=="__main__":
    ps=[p for p in sorted(glob.glob("many/wa*.txt"))+["many/extra.txt"]]; A=np.zeros(2);M=np.zeros(2)
    with ProcessPoolExecutor(7) as ex:
        for p,g,b,m,T in ex.map(job,ps):
            print(p[5:12],f"echo {g:.0f}dB",{k:f"{v[0]}/{v[1]} (heard {v[2]})" for k,v in b.items()},f"per-side {sum(v[0] for v in b.values())/max(1,sum(v[1] for v in b.values())):.0%} vs mono {m[0]/m[1]:.0%}"); A+=[sum(v[0] for v in b.values()),sum(v[1] for v in b.values())]; M+=m
            json.dump(T,open(p[:-4]+".turns.json","w"),ensure_ascii=False)
    print(f"ALL per-side (incl. who said it) {A[0]/A[1]:.1%}  mono text only {M[0]/M[1]:.1%}")
    for t in json.load(open("many/extra.turns.json"))[8:40]: print(f"[{int(t[0]//60)}:{int(t[0]%60):02}] {t[1]}: {t[2]}")
