# who-said-it accuracy by matched words, WhatsApp, from per-side turns
import json,glob,difflib,numpy as np
from zt import LINE,norm
R=[]
for p in sorted(glob.glob("many/wa*.txt"))+["many/extra.txt"]:
    f=p[5:9] in("wa01","wa03","wa04"); T=json.load(open(p[:-4]+".turns.json"))
    ref=[(w,(x[2]=="אני")!=f) for x in LINE.findall(open(p,encoding="utf-8-sig").read()) for w in norm(x[3])]; h=[(w,t[1]=="אני") for t in T for w in norm(t[2])]
    sm=difflib.SequenceMatcher(None,[w for w,_ in ref],[w for w,_ in h],autojunk=False); ok=[ref[a+i][1]==h[b+i][1] for a,b,n in sm.get_matching_blocks() for i in range(n)]
    R.append((np.mean(ok),len(ok))); print(p[5:12],f"{np.mean(ok):.0%}",len(ok))
r=np.array(R);print("ALL",np.average(r[:,0],weights=r[:,1]).round(3),int(r[:,1].sum()))
