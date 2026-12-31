"""Downloads models and public test speech, and gives the speech the quality of a phone call.

python prepare.py en he      writes work/models and work/clips.json
"""
import csv, json, random, re, subprocess, sys, tarfile, urllib.request
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import pyarrow.parquet as pq
import soundfile as sf

from languages import FILES, LANGUAGES, MODELS

WORK = Path(__file__).parent / "work"
DATA = "https://huggingface.co/datasets/"
CLIPS = 60  # of each kind, for fitting and again for testing


def download(url, to):
    if not to.exists():
        to.parent.mkdir(parents=True, exist_ok=True)
        part = to.with_name(to.name + ".part")
        with urllib.request.urlopen(url) as answer, part.open("wb") as out:
            while block := answer.read(1 << 20):
                out.write(block)
        part.rename(to)
    return to


def usable(text):
    """Digits can be read in more than one way, so the reference would not say what was said."""
    return not re.search(r"\d", text)


def fleurs(folder, count):
    """Read sentences. The two halves share no sentence."""
    base = f"{DATA}google/fleurs/resolve/main/data/{folder}/"
    rows = list(csv.reader(download(base + "dev.tsv", WORK / "raw" / f"{folder}.tsv").open(encoding="utf8"), delimiter="\t", quoting=csv.QUOTE_NONE))
    random.shuffle(rows)
    chosen = {}
    for number, file, text, *_ in rows:
        if usable(text):
            chosen.setdefault(number, (file, text.strip('"').replace('""', '"')))
    chosen = dict(list(chosen.values())[:count])
    clips = []
    with tarfile.open(download(base + "audio/dev.tar.gz", WORK / "raw" / f"{folder}.tar.gz")) as tar:
        for member in tar:
            name = Path(member.name).name
            if name in chosen:
                clips.append((tar.extractfile(member).read(), chosen[name]))
    return clips


def ami(count):
    """English meetings, from the microphone of whoever speaks (CC-BY-4.0)."""
    rows = pq.read_table(download(DATA + "edinburghcstr/ami/resolve/main/ihm/test-00000-of-00004.parquet", WORK / "raw" / "ami.parquet")).to_pylist()
    rows = [r for r in rows if len(r["text"].split()) >= 6 and usable(r["text"])]
    return [(r["audio"]["bytes"], r["text"]) for r in random.sample(rows, count)]


def knesset(count):
    """Committees of the Israeli parliament (CC-BY-SA-4.0). The references are edited protocols, which leave out slips of the tongue."""
    base = DATA + "knesset-asr/knesset-committees-panel/resolve/main/"
    rows = pq.read_table(download(base + "panel_plan.parquet", WORK / "raw" / "knesset.parquet")).to_pylist()
    rows = [r for r in rows if r["part"] != "train" and 6 <= r["duration_s"] <= 16 and r["quality"] >= .93 and not re.search(r"[\dA-Za-z]", r["text"])]
    rows = random.sample(rows, count)
    with ThreadPoolExecutor(8) as pool:
        files = pool.map(lambda r: download(base + "panel_audio/" + r["filename"], WORK / "raw" / r["filename"]), rows)
        return [(f.read_bytes(), r["text"]) for f, r in zip(files, rows)]


def voxpopuli_de(count):
    """German speeches and answers in the European Parliament (CC0). Mostly free speech, but to an audience and not on the phone."""
    rows = pq.read_table(download(DATA + "facebook/voxpopuli/resolve/main/de/test-00000-of-00001.parquet", WORK / "raw" / "voxpopuli-de.parquet"),
                         columns=["audio", "normalized_text"]).to_pylist()
    rows = [r for r in rows if len(r["normalized_text"].split()) >= 6 and usable(r["normalized_text"])]
    return [(r["audio"]["bytes"], r["normalized_text"]) for r in random.sample(rows, count)]


def like_a_call(sound, to):
    """300-3400 Hz at 8 kHz through a speech codec at 16 kbit/s, then the 16 kHz that the models take."""
    to.parent.mkdir(parents=True, exist_ok=True)
    ffmpeg = ["ffmpeg", "-v", "error", "-y"]
    coded = subprocess.run([*ffmpeg, "-i", "-", "-ac", "1", "-af", "highpass=f=300,lowpass=f=3400,aresample=8000", "-c:a", "libopus",
                            "-b:a", "16k", "-application", "voip", "-f", "ogg", "-"], input=sound, capture_output=True, check=True).stdout
    subprocess.run([*ffmpeg, "-i", "-", "-ar", "16000", "-ac", "1", str(to)], input=coded, check=True)


def main(codes):
    for code in codes:
        name = LANGUAGES[code]["model"]
        for file in FILES:
            download(MODELS[name]["base"] + file, WORK / "models" / name / file)
    clips = []
    for code in codes:
        language = LANGUAGES[code]
        # Seeded for each language, so that measuring another one beside it does not change its clips.
        random.seed(code)
        kinds = {"read": fleurs(language["fleurs"], 2 * CLIPS)}
        if language.get("spontaneous"):
            kinds["spontaneous"] = globals()[language["spontaneous"]](2 * CLIPS)
        for kind, found in kinds.items():
            def convert(item):
                i, (sound, text) = item
                file = WORK / "clips" / f"{code}-{kind}-{i}.wav"
                if not file.exists():
                    like_a_call(sound, file)
                return dict(language=code, kind=kind, use="fit" if i % 2 else "test", file=str(file.relative_to(WORK)), text=text,
                            seconds=sf.info(file).duration)
            with ThreadPoolExecutor(6) as pool:
                clips += pool.map(convert, enumerate(found))
            print(f"{code} {kind}: {len(found)} clips")
    (WORK / "clips.json").write_text(json.dumps(clips, ensure_ascii=False, indent=1), encoding="utf8")


if __name__ == "__main__":
    main(sys.argv[1:] or list(LANGUAGES))
