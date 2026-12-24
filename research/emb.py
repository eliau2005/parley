import sys,glob,json,numpy as np,sherpa_onnx as s,time
from concurrent.futures import ProcessPoolExecutor
M={"campp":"dia/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx","eres2":"dia/3dspeaker_speech_eres2netv2_sv_zh-cn_16k-common.onnx","wesp":"dia/wespeaker_en_voxceleb_resnet34_LM.onnx"}; X={}
def E(m,a):
    if m not in X: X[m]=s.SpeakerEmbeddingExtractor(s.SpeakerEmbeddingExtractorConfig(model=M[m],num_threads=1))
    st=X[m].create_stream(); st.accept_waveform(16000,a); st.input_finished(); v=np.array(X[m].compute(st)); return v/np.linalg.norm(v)
def job(x):
    p,m=x; a=np.fromfile(p,"<f4").reshape(-1,2); t=time.time()
    if "/reg" in p:
        a=a.mean(1).astype("f4"); n=1600; f=len(a)//n; e=20*np.log10(np.sqrt((a[:f*n].reshape(f,n)**2).mean(1))+1e-6); act=e>np.percentile(e,95)-28; T=[];V=[]
        for i in range(0,f-15,4):
            if act[i:i+15].mean()>=.55: T.append((i*.1+.75)); V.append(E(m,a[i*n:(i+15)*n]))
        np.savez(p[:-8]+f".{m}.npz",t=T,v=V)
    else:   # WhatsApp: your clean voice = left while right is silent
        n=1600; f=len(a)//n; e=20*np.log10(np.sqrt((a[:f*n].reshape(f,n,2)**2).mean(1))+1e-6); q=e-np.percentile(e,97,axis=0)
        k=(q[:,0]>-15)&(q[:,1]<-25); y=a[:f*n,0].reshape(f,n)[k].ravel()[:16000*20]
        np.savez(p[:-8]+f".{m}.npz",v=E(m,y) if len(y)>48000 else np.zeros(1))
    return m,time.time()-t,len(a)/16000
if __name__=="__main__":
    c={}
    with ProcessPoolExecutor(8) as ex:
        for m,t,d in ex.map(job,[(p,m) for p in glob.glob("many/reg*.f32")+glob.glob("many/wa*.f32") for m in sys.argv[1].split(",")]): c.setdefault(m,[]).append((t,d))
    for m,v in c.items(): v=np.sum(v,0); print(m,f"{v[0]:.0f}s cpu for {v[1]:.0f}s audio")
