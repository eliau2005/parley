"""Finds the weights of Evidence for a model, against the models of the other languages, whose weights stay as they are.

python weights.py --fit en en he      after prepare.py; prints Evidence for CallLanguages.kt
"""
import argparse, json
from concurrent.futures import ProcessPoolExecutor

import numpy as np
import soundfile as sf

from languages import LANGUAGES, MODELS, model_of, models_for
from measure import model
from prepare import WORK
from speech import features, points

# Whoever speaks one of the languages that are already there must not lose by a new one: a stretch of theirs that goes to the
# new model costs this many times as much as one of the new language that goes to an old model.
CARE = 8


def hear(job):
    clip, names, codes = job
    sound, rate = sf.read(WORK / clip["file"], dtype="float32")
    seconds = len(sound) / rate
    heard = {name: model(name).hear(sound, [(0, min(seconds, 15.))]) for name in names}
    return model_of(clip["language"], codes), {
        name: (features(w, MODELS[name], seconds), points(w, MODELS[name], seconds)) if w else None for name, w in heard.items()}


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("codes", nargs="+")
    parser.add_argument("--fit", required=True, help="the language whose model gets new weights")
    options = parser.parse_args()
    names = sorted(models_for(options.codes))
    new = LANGUAGES[options.fit]["model"]
    clips = [c for c in json.loads((WORK / "clips.json").read_text(encoding="utf8")) if c["language"] in options.codes]
    with ProcessPoolExecutor(6) as pool:
        heard = list(pool.map(hear, [(c, names, options.codes) for c in clips]))

    # Where one side heard nothing, there is nothing to weigh.
    rows = [(c["use"], c["language"], right == new, found[new][0], max(found[n][1] for n in names if n != new and found[n]))
            for c, (right, found) in zip(clips, heard) if found[new] and any(found[n] for n in names if n != new)]
    # How sure it was can only be weighed where the model tells, and common words only where there is a list.
    use = [f for f in ("sure", "foreign", "rate", "common") if (f != "sure" or model(new).streaming) and (f != "common" or MODELS[new]["common"])]
    x = np.array([[r[3][f] for f in use] + [1] for r in rows])
    offset = np.array([r[4] for r in rows])
    y = np.array([r[2] for r in rows], float)
    fit = np.array([r[0] == "fit" for r in rows])
    scale = np.append(x[fit][:, :-1].std(0) + 1e-9, 1)
    cost = np.where(y > 0, 1, CARE)
    w = np.zeros(x.shape[1])
    for _ in range(20_000):
        p = 1 / (1 + np.exp(-np.clip(x[fit] / scale @ w - offset[fit], -50, 50)))
        slope = (x[fit] / scale).T @ (cost[fit] * (p - y[fit])) / cost[fit].sum() + .01 * np.append(w[:-1], 0)
        w -= .5 * slope
    w = np.round(w / scale, 2)
    print(f"Evidence for {new}: " + ", ".join(f"{name} = {value}" for name, value in zip([*use, "bias"], w)))
    won = x @ w > offset
    for part, chosen in (("fitted on", fit), ("not seen before", ~fit)):
        print(part + ": " + ", ".join(
            f"{code} {100 * won[(some := chosen & np.array([r[1] == code for r in rows]))].mean():.0f}% to {new} ({some.sum()} clips)" for code in options.codes))


if __name__ == "__main__":
    main()
