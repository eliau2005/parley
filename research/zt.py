"""Transcribe calls with the Hebrew Zipformer under several settings; compare words with the Gemini transcript."""
import sys, re, glob, json, time, os, numpy as np, sherpa_onnx as s
from concurrent.futures import ProcessPoolExecutor
LINE = re.compile(r"^\s*\[(\d+):(\d\d)\]\s*(?:(אני|הצד השני|דובר \d+)\s*:)?\s*(.*)$", re.M)
def norm(t): return re.sub(r"[^\w\s]", "", t.replace("־", " ").replace("-", " ")).split()
def dist(r, h):
    d = list(range(len(h) + 1))
    for i, a in enumerate(r, 1):
        p, d[0] = d[0], i
        for j, b in enumerate(h, 1): p, d[j] = d[j], min(d[j] + 1, d[j-1] + 1, p + (a != b))
    return d[-1]
R = {}
def rec(mode):
    if mode not in R:
        kw = dict(decoding_method="modified_beam_search", max_active_paths=8 if mode == "beam8" else 4) if mode.startswith("beam") else {}
        R[mode] = s.OnlineRecognizer.from_transducer(tokens="zip/tokens.txt", encoder="zip/encoder.int8.onnx", decoder="zip/decoder.int8.onnx",
            joiner="zip/joiner.int8.onnx", model_type="zipformer2", num_threads=1, **kw)
    return R[mode]
def level(a, win=8000, target=0.08, maxg=8):
    """Slow automatic gain: lifts the quiet side."""
    n = len(a)//win + 1; e = np.array([np.sqrt((a[i*win:(i+1)*win]**2).mean() + 1e-10) if len(a[i*win:(i+1)*win]) else 1e-5 for i in range(n)])
    e = np.convolve(np.pad(e, 1, "edge"), [.25, .5, .25], "valid"); g = np.where(e > .003, np.clip(target/e, .5, maxg), 1)
    return np.clip(a*np.interp(np.arange(len(a)), np.arange(n)*win + win/2, g), -1, 1).astype("f4")
def words(a, mode):
    r = rec(mode); st = r.create_stream(); st.accept_waveform(16000, np.r_[a, np.zeros(32000, "f4")].astype("f4")); st.input_finished()
    while r.is_ready(st): r.decode_stream(st)
    tk, ts = r.tokens(st), r.timestamps(st); out = []
    for t, x in zip(tk, ts):
        if t.startswith("▁") or t.startswith(" ") or not out: out.append([t.lstrip("▁ "), x, x])
        else: out[-1][0] += t; out[-1][2] = x
    return [w for w in out if w[0]]
def job(x):
    p, mode = x; a = np.fromfile(p[:-4] + ".ogg.f32", "<f4").reshape(-1, 2); t = time.time()
    m = a.mean(1)
    if "level" in mode: m = level(m)
    w = words(m, mode.split("+")[0])
    return p, mode, w, time.time()-t, len(a)/16000
if __name__ == "__main__":
    pat, modes = sys.argv[1], sys.argv[2].split(",")
    ps = sorted(glob.glob(f"many/{pat}*.txt")); lim = float(sys.argv[3]) if len(sys.argv) > 3 else 1e9
    ps = [p for p in ps if os.path.getsize(p[:-4]+".ogg.f32")/128000 < lim]; T = {}; C = {}
    with ProcessPoolExecutor(8) as ex:
        for p, mode, w, tk, d in ex.map(job, [(p, m) for p in ps for m in modes]):
            json.dump(w, open(p[:-4] + f".{mode}.json", "w"), ensure_ascii=False)
            ref = norm(" ".join(x[3] for x in LINE.findall(open(p, encoding="utf-8-sig").read()))); hyp = norm(" ".join(x[0] for x in w))
            if len(ref) < 20: continue
            e = dist(ref, hyp); T.setdefault(mode, []).append((e, len(ref), len(hyp), tk, d)); C.setdefault(p[5:10], []).append(f"{mode} {e/len(ref):.0%}")
    for k, v in C.items(): print(k, *v)
    for m, v in T.items():
        v = np.array(v).sum(0); print(f"{m}: disagreement {v[0]/v[1]:.1%}, words {int(v[2])} vs gemini {int(v[1])}, {v[4]/v[3]:.0f}x realtime/thread")
