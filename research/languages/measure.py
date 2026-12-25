"""Word error rates of calls put together from the test clips, for every choice of languages.

python measure.py en he      after prepare.py; prints a table for the pull request
"""
import json, re, sys, unicodedata
from concurrent.futures import ProcessPoolExecutor
from functools import lru_cache
from itertools import combinations

import numpy as np
import soundfile as sf

from languages import LANGUAGES, MODELS
from prepare import WORK
from speech import RATE, Model, choose_languages, speech_stretches

PAUSE = np.zeros(RATE // 2, "float32")


@lru_cache(None)
def model(name):
    return Model(WORK / "models" / name, MODELS[name])


@lru_cache(None)
def spoken_numbers():
    parts = [r"\d+"]
    for language in LANGUAGES.values():
        prefixes = language.get("number_prefixes", "")
        parts += [(f"[{prefixes}]{{0,2}}" if prefixes else "") + word for word in language.get("numbers", "").split()]
    return re.compile("|".join(f"(?:{p})" for p in parts))


FILLERS = {word for language in LANGUAGES.values() for word in language.get("fillers", "").split()}


def plain(text):
    """Without what models may write differently: case, punctuation, vowel points, hesitations, and how a number is written."""
    text = unicodedata.normalize("NFKC", text).lower()
    text = re.sub(r"[\u0591-\u05c7'\"’‘“”״׳`]", "", text)
    text = re.sub(r"(?<=\d)[,.](?=\d)", "", text)
    out = []
    for word in re.sub(r"[^\w\s]|_", " ", text).split():
        if word in FILLERS:
            continue
        word = "<number>" if spoken_numbers().fullmatch(word) else word
        if word != "<number>" or out[-1:] != [word]:
            out.append(word)
    return out


def errors(said, heard):
    """(edits, words said)"""
    said, heard = plain(said), plain(heard)
    row = list(range(len(heard) + 1))
    for i, a in enumerate(said, 1):
        before, row[0] = row[0], i
        for j, b in enumerate(heard, 1):
            before, row[j] = row[j], min(row[j] + 1, row[j - 1] + 1, before + (a != b))
    return row[-1], len(said)


def calls(clips, codes):
    """name -> list of calls, each a list of clips. A mixed call changes the language with every clip."""
    out = {}
    for code in codes:
        for kind in ("spontaneous", "read"):
            found = [c for c in clips if c["language"] == code and c["kind"] == kind and c["use"] == "test"]
            if found:
                out[f"{code}, {kind}"] = [found[i:i + 10] for i in range(0, len(found), 10)]
    if len(codes) > 1:
        for kind in ("spontaneous", "read"):
            sides = [out.get(f"{code}, {kind}", []) for code in codes]
            if all(sides):
                turns = [clip for group in zip(*[[c for call in side for c in call] for side in sides]) for clip in group]
                out[f"{' + '.join(codes)}, {kind}"] = [turns[i:i + 10] for i in range(0, len(turns), 10)]
    return out


def measure(job):
    """(choice of languages, edits, words) for one call."""
    call, choices = job
    sound = np.concatenate([part for clip in call for part in (sf.read(WORK / clip["file"], dtype="float32")[0], PAUSE)])
    stretches = speech_stretches(sound)
    names = sorted({LANGUAGES[code]["model"] for choice in choices for code in choice})
    heard = {name: model(name).hear(sound, stretches) for name in names}
    said = " ".join(clip["text"] for clip in call)
    out = []
    for choice in choices:
        # Languages may share a model, and then there is nothing to choose between them.
        used = list(dict.fromkeys(LANGUAGES[code]["model"] for code in choice))
        kept = choose_languages([heard[n] for n in used], [MODELS[n] for n in used], [model(n).lag for n in used], stretches)
        out.append((choice, *errors(said, " ".join(w.text for w in kept))))
    return out


def main(codes):
    clips = json.loads((WORK / "clips.json").read_text(encoding="utf8"))
    choices = [(code,) for code in codes] + [c for n in range(2, len(codes) + 1) for c in combinations(codes, n)]
    print("| Calls | Minutes |" + "".join(f" {' + '.join(c)} |" for c in choices))
    print("|---|---|" + "---|" * len(choices))
    with ProcessPoolExecutor(6) as pool:
        for name, some in calls(clips, codes).items():
            total = {choice: np.zeros(2) for choice in choices}
            for result in pool.map(measure, [(call, choices) for call in some]):
                for choice, edits, count in result:
                    total[choice] += edits, count
            minutes = sum(clip["seconds"] for call in some for clip in call) / 60
            print(f"| {name} | {minutes:.0f} |" + "".join(f" {100 * e / n:.1f} |" for e, n in total.values()), flush=True)


if __name__ == "__main__":
    main(sys.argv[1:] or list(LANGUAGES))
