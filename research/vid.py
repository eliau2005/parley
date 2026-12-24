"""Who said each word: owner voiceprint learned from WhatsApp, contact voiceprint learned call by call."""
import numpy as np,glob,json,re,sys
from zt import LINE,norm
M=sys.argv[1]; un=lambda v:v/(np.linalg.norm(v)+1e-9)
wa={p:np.load(p)["v"] for p in sorted(glob.glob(f"many/wa*.{M}.npz"))}; wa=[v for v in wa.values() if v.size>1]
G=np.array([[a@b for b in wa] for a in wa]); keep=np.median(G,1)>.4; own0=un(np.mean([v for v,k in zip(wa,keep) if k],0)); print(M,"whatsapp samples",len(wa),"kept",int(keep.sum()))
def viterbi(s,sw):   # s: log-odds owner per window
    n=len(s); D=np.zeros((n,2)); B=np.zeros((n,2),int); e=np.c_[-s/2,s/2]; D[0]=e[0]
    for i in range(1,n):
        for k in (0,1):
            c=[D[i-1,j]-(sw if j!=k else 0) for j in (0,1)]; B[i,k]=int(np.argmax(c)); D[i,k]=max(c)+e[i,k]
    o=[int(D[-1].argmax())]
    for i in range(n-1,0,-1): o.append(B[i,o[-1]])
    return np.array(o[::-1])
def run(learn,seedc,sw=2.0,scale=12,verbose=False):
    own=own0.copy(); ow=6.0; con={}; res=[]
    for p in sorted(glob.glob("many/reg??.txt")):
        z=np.load(p[:-4]+f".{M}.npz"); t,V=z["t"],z["v"]
        if len(t)<6: continue
        txt=open(p,encoding="utf-8-sig").read(); num=re.search(r"מספר טלפון: (\S+)",txt); num=num[1] if num else p
        so=V@own; prior=con.get(num) if seedc else None
        c=prior[0] if prior is not None else un(V[np.argsort(so)[:max(3,len(t)//5)]].mean(0)); o=own
        for _ in range(6):
            s=scale*(V@o-V@c); lab=viterbi(s,sw)
            if lab.sum()<3 or (1-lab).sum()<3: break
            o=un(own*1.0+un(V[lab==1].mean(0))*.8); c2=un(V[lab==0].mean(0)); c=un(c2+(prior[0]*.7 if prior is not None else 0))
        W=json.load(open(p[:-4]+".greedy.json")); who=[lab[np.argmin(abs(t-(b+e)/2))] for _,b,e in W]; flip=p[5:10] in("reg12","reg23")
        ref=[(w,(x[2]=="אני")!=flip) for x in LINE.findall(txt) if x[2] in("אני","הצד השני") for w in norm(x[3])]
        hyp=[(w,k) for (w0,_,_),k in zip(W,who) for w in norm(w0)]
        if learn and lab.sum()>=5 and (V[lab==1]@own).mean()>.3: own=un(own*ow+un(V[lab==1].mean(0))); ow=min(ow+1,20)
        if (1-lab).sum()>=5:
            q=un(V[lab==0].mean(0)); con[num]=(un(con[num][0]*con[num][1]+q),con[num][1]+1) if num in con else (q,1)
        if not ref: continue
        import difflib
        sm=difflib.SequenceMatcher(None,[w for w,_ in ref],[w for w,_ in hyp],autojunk=False); ok=[ref[a+i][1]==bool(hyp[b+i][1]) for a,b,n in sm.get_matching_blocks() for i in range(n)]
        res.append((np.mean(ok),len(ok),p[5:10],prior is not None))
    r=np.array([(a,n) for a,n,*_ in res])
    if verbose: print("  "+" ".join(f"{n}{'*' if k else ''}:{a:.0%}" for a,_,n,k in res))
    return np.average(r[:,0],weights=r[:,1]),np.median(r[:,0]),int(r[:,1].sum())
print("owner print only       ",run(0,0)); print("+ learns owner         ",run(1,0)); print("+ learns owner+contacts",run(1,1,verbose=True))
for sw in (1,3,5): print("switch",sw,run(1,1,sw))
