"""What the app does with a call, in Python: the same as Languages.kt and SherpaRecognizer.kt, which come first if they differ."""
import re
from dataclasses import dataclass, field

import numpy as np
import sherpa_onnx

RATE, FRAME, PER_SECOND = 16_000, 320, 50
LONGEST, CLEAR, STREAMING_LAG = 15, 1, .2


@dataclass
class Word:
    text: str
    start: float
    end: float
    odds: list = field(default_factory=list)


def words(tokens, times, odds, offset=0.):
    out = []
    for i, (token, at) in enumerate(zip(tokens, times)):
        sure = [odds[i]] if i < len(odds) else []
        if not out or token[0] in "\u2581 ":
            out.append(Word(token.lstrip("\u2581 "), at + offset, at + offset, sure))
        else:
            out[-1].text += token
            out[-1].end = at + offset
            out[-1].odds += sure
    return [w for w in out if w.text]


class Model:
    def __init__(self, folder, spec, threads=1):
        files = {part: str(folder / f"{part}.int8.onnx") for part in ("encoder", "decoder", "joiner")} | {"tokens": str(folder / "tokens.txt")}
        self.streaming = spec["type"] == "ZIPFORMER2_STREAMING"
        self.lag = STREAMING_LAG if self.streaming else 0
        if self.streaming:
            self.recognizer = sherpa_onnx.OnlineRecognizer.from_transducer(
                **files, model_type="zipformer2", num_threads=threads, decoding_method="modified_beam_search", max_active_paths=4)
        else:
            self.recognizer = sherpa_onnx.OfflineRecognizer.from_transducer(**files, model_type="nemo_transducer", num_threads=threads)

    def hear(self, sound, stretches):
        """The words of a whole call."""
        if self.streaming:
            stream = self.recognizer.create_stream()
            stream.accept_waveform(RATE, np.concatenate([sound, np.zeros(2 * RATE, "float32")]))
            stream.input_finished()
            while self.recognizer.is_ready(stream):
                self.recognizer.decode_stream(stream)
            result = self.recognizer.get_result_all(stream)
            return words(result.tokens, result.timestamps, result.ys_probs)
        out = []
        for start, end in stretches:
            stream = self.recognizer.create_stream()
            stream.accept_waveform(RATE, np.concatenate([sound[int(start * RATE):int(end * RATE)], np.zeros(RATE // 2, "float32")]))
            self.recognizer.decode_stream(stream)
            # The app cannot see how sure an offline model is, so that is left out here too.
            for word in words(stream.result.tokens, stream.result.timestamps, [], start):
                word.start, word.end = min(word.start, end), min(word.end, end)
                out.append(word)
        return out


def speech_stretches(sound):
    """(start, end) in seconds of the speech between pauses."""
    count = len(sound) // FRAME
    energy = (sound[:count * FRAME].reshape(count, FRAME).astype("float64") ** 2).mean(1)
    level = 20 * np.log10(np.sqrt(energy) + 1e-6)
    background, loud = np.percentile(level, [10, 97])
    floor = max(loud - 42, min(background + 9, loud - 15) if background > -70 else -99, -62)
    runs = []
    for i in np.flatnonzero(level > floor):
        if runs and i - runs[-1][1] <= PER_SECOND * 3 // 10:
            runs[-1][1] = i
        else:
            runs.append([i, i])
    out = []
    for first, last in runs:
        if last - first + 1 < PER_SECOND // 5:
            continue
        start, end = max(0, first - PER_SECOND // 10), min(count, last + 1 + PER_SECOND // 10)
        window = PER_SECOND // 5
        while end - start > LONGEST * PER_SECOND:
            sums = np.convolve(energy[start + 8 * PER_SECOND:start + LONGEST * PER_SECOND], np.ones(window), "valid")
            cut = start + 8 * PER_SECOND + int(sums.argmin()) + window // 2
            out.append((start, cut))
            start = cut
        out.append((start, end))
    return [(a / PER_SECOND, b / PER_SECOND) for a, b in out]


def features(heard, spec, seconds):
    """What Evidence has weights for."""
    text = "".join(w.text for w in heard)
    letters = [c for c in text if c.isalpha()]
    foreign = sum(not re.match(f"[{spec['script']}]", c, re.I) for c in letters) / max(len(letters), 1)
    odds = [o for w in heard for o in w.odds]
    plain = [p for p in ("".join(c for c in w.text.lower() if c.isalpha()) for w in heard) if p]
    known = set(spec["common"].split())
    return dict(sure=max(np.mean(odds), -3) if odds else -.6, foreign=foreign, rate=sum(c.isalnum() for c in text) / seconds,
                common=sum(p in known for p in plain) / max(len(plain), 1), bias=1)


def points(heard, spec, seconds):
    return sum(spec["evidence"].get(name, 0) * value for name, value in features(heard, spec, seconds).items())


def choose_languages(heard, specs, lags, stretches):
    """For every stretch the words of the model with the most points. heard, specs and lags have one entry for each model."""
    if len(heard) < 2 or not stretches:
        return heard[0]
    starts = np.array([s for s, _ in stretches])

    def nearest(at):
        i = max(int(np.searchsorted(starts, at, "right")) - 1, 0)
        return i + 1 if i + 1 < len(stretches) and stretches[i + 1][0] - at < at - stretches[i][1] else i

    parts = [[[] for _ in stretches] for _ in heard]
    for m, said in enumerate(heard):
        for word in said:
            parts[m][nearest((word.start + word.end) / 2 - lags[m])].append(word)

    def best(i):
        able = [m for m in range(len(heard)) if parts[m][i]]
        return max(able, key=lambda m: points(parts[m][i], specs[m], stretches[i][1] - stretches[i][0])) if able else None

    clear = [best(i) if end - start >= CLEAR else None for i, (start, end) in enumerate(stretches)]
    out = []
    for i, (start, end) in enumerate(stretches):
        chosen = clear[i]
        if chosen is None:
            near = [j for j in range(max(0, i - 2), min(len(stretches), i + 3)) if clear[j] is not None]
            if near:
                chosen = clear[min(near, key=lambda j: max(stretches[j][0] - end, start - stretches[j][1]))]
            if chosen is None or not parts[chosen][i]:
                chosen = best(i)
        if chosen is not None:
            out += parts[chosen][i]
    return sorted(out, key=lambda w: w.start)
