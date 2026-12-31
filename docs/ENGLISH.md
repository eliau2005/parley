# Can Parley transcribe English, and calls that mix both languages?

Measured 2026-12-25, before Parley had English or German. It has since been built, with both languages as equals and another way to choose between
them: [SPEECH.md](SPEECH.md#more-than-one-language).

**Recommendation: two models.** Keep today's Hebrew model as it is and offer NVIDIA Parakeet TDT 110M as an optional English
download, choosing the language for each stretch of speech. No single model we found keeps today's Hebrew accuracy, has
usable English, a suitable licence and a size that fits a phone. On a Pixel 10 Pro XL Parakeet is about twice as fast as today's
model, as long as it gets short stretches of speech.

## Results

Word error rate in percent, lower is better. All audio was cut to 300-3400 Hz, resampled to 8 kHz and passed through Opus at
16 kbit/s, to resemble a call. It is not real call audio.

| Speech (clips, minutes) | Today's model | v4, one model | Parakeet 110M |
|---|---|---|---|
| Hebrew, read (90, 12) | **22.9** | 28.8 | - |
| Hebrew, spontaneous, Knesset committees (132, 23) | **25.2** | 30.3 | - |
| English, read (80, 13) | 70.6 | 57.0 | **10.6** |
| English, spontaneous, meetings (160, 9) | 90.0 | 59.7 | **22.1** |
| English with single Hebrew words (50, 5) | 69.6 | 48.2 | **18.8** |
| Hebrew sentences with names or terms in Latin letters (39, 8) | **60.6** | 63.0 | - |
| Hebrew and English sentences in turn (30, 19) | 45.9 | **40.7** | 45.8 |

- v4's Hebrew is worse by 3.5 to 8.5 points on read speech and 3.6 to 6.8 on spontaneous speech (95% bootstrap intervals).
- v4's version for whole files (`wise85-offline`) was also worse on Hebrew: 25.7 read, 29.0 spontaneous. It failed on the long joined
  clips, so that row has no number for it.
- Today's model already writes some English, because it was fine-tuned from an English one, but not usably.
- For the Latin-letter row, today's model wrote 42 of 107 Latin words exactly and v4 wrote 49. Many of the rest are foreign names,
  often written in Hebrew letters, which counts as an error. **No option here solves English terms inside a Hebrew sentence.**

### Choosing the language

On separate clips, not used to pick the threshold (70 + 70 Hebrew, 50 + 120 English). The last column is the
"sentences in turn" set again, cut at pauses into 209 stretches (median 3.5 s), each given to one model.

| Rule | Hebrew read | Hebrew spontaneous | English read | English spontaneous | Languages in turn |
|---|---|---|---|---|---|
| Today's model only | 19.2 | 26.1 | 67.9 | 87.7 | 40.7 |
| English if Parakeet's mean token log-probability > -0.3 | 19.2 | 27.8 | 8.3 | 26.5 | 14.2 |
| English if Whisper tiny says English | 19.2 | 26.1 | 8.3 | 32.0 | **13.9** |

The probability is not in sherpa-onnx's Kotlin API for offline models, so on Android another rule is needed.
Whisper tiny sent none of these 140 Hebrew clips to the English model, but needs another 104 MB. The probability rule needs no download, but took
3% of the spontaneous Hebrew clips for English. Hebrew must not get worse, so with that rule the English model should run only
on calls the user marks as English or mixed, or after a stricter check over the whole call.

### Speed and memory

**Pixel 10 Pro XL**, Android 17, sherpa-onnx 2.0.4 command-line programs, two threads on mid cores. The phone was in use by other apps,
charging over USB and warm (37.7 °C). Loading time is not included.

| | Download | Speed | Peak memory of the test process |
|---|---|---|---|
| Today's model, five clips of 12-16 s | 72 MB | 15x real time | 208 MB |
| Today's model, one 226 s recording | | 13x | 217 MB |
| Parakeet 110M int8, the same five clips | 136 MB (108 MB packed) | **34x** | 308-330 MB |
| Parakeet 110M int8, the same 226 s recording | | 12x | **1,857 MB** |
| Whisper tiny int8, language only | 104 MB | 0.5 s for a 15 s clip | 309 MB |

- The five clips were run three times for each model, with nearly equal results. The long recording was run once for Parakeet.
- **Parakeet must get short stretches.** It reads a whole recording at once, so its memory grows steeply with length.
- Whisper pads every clip to 30 s, so it should cost about the same half second for a 3 s stretch. Asking it about every stretch would
  therefore take longer than recognising the speech. A few longer samples per call would be enough to tell whether a call has English.
- On 80 of the spontaneous English clips Parakeet made 23.4% errors on the phone and 23.0% on the laptop: practically the same.
- [SPEECH.md](SPEECH.md) gives 22x for today's model, measured differently. Compare speeds only within this table.
- Battery was not measured, because the phone was charging. Neither was a run inside the app.

On a laptop (Core i7-1260P, two threads, 286 s of speech) today's model and v4 ran at 14x and 13x with the same memory, so v4 would cost
nothing extra.

## Candidates

| Model | Languages | Licence | Outcome |
|---|---|---|---|
| [zipformer2-66m-streaming-he](https://huggingface.co/ivrit-ai/zipformer2-66m-streaming-he) | Hebrew | CC-BY-4.0 | Today's model |
| [zipformer2-he-personal-v4](https://huggingface.co/ttv20/zipformer2-he-personal-v4), `wise90-c64` | Hebrew with English terms | CC-BY-4.0 | Measured. Same architecture, size and tokens, so it would be a swap of files. Tuned on one person's recordings; its author reports gains on those, which did not carry over here |
| [zipformer2-he-personal-v6](https://huggingface.co/ttv20/zipformer2-he-personal-v6) | Hebrew, English | Its notice says non-commercial research: part of the training data is restricted | Not measured: licence |
| [Parakeet TDT 110M](https://huggingface.co/nvidia/parakeet-tdt_ctc-110m) | English | CC-BY-4.0 | Measured. Also used by [ShizuTalk](https://github.com/yogevx/ShizuTalk) beside the same Hebrew model |
| [Nemotron 3.5 ASR 0.6B](https://huggingface.co/nvidia/nemotron-3.5-asr-streaming-0.6b) | 40 locales | OpenMDW-1.1 | Not measured: about 475 MB, and NVIDIA lists Hebrew among the languages that need fine-tuning first |
| [EmbeddingGemma 2 ASR](https://huggingface.co/MaorB/embeddinggemma-2-asr-hebrew-english-streaming) | Hebrew, English | Apache-2.0 on the card, over a Google base model | Not measured: PyTorch only, no sherpa-onnx version. Its card reports 5.8% on Hebrew podcasts and 4.0% on LibriSpeech. **The one to watch** |

The user who asked did not name a model; v4, v6 and EmbeddingGemma 2 ASR all fit the description.

## What it would cost in the app

- **Download:** 136 MB more, only for those who turn English on (about 100 MB today). sherpa-onnx publishes the int8 files packed in a
  `.tar.bz2`, but [a copy](https://huggingface.co/punitd/sherpa-onnx-nemo-parakeet_tdt_transducer_110m-en-36000-int8) on Hugging Face has the same files one
  by one, with equal SHA-256, which `ModelStore` can fetch as it is.
- **Recognition:** Parakeet is an offline model in sherpa-onnx (`OfflineRecognizer`, `nemo_transducer`), which has a Kotlin API. It
  needs a second recogniser beside `SherpaRecognizer`, and speech cut at pauses into stretches of about 15 s, not parts of up to
  five minutes: see the memory above.
- **Choosing and joining:** decide per stretch, then merge both models' words by time before speakers are assigned.
- **Settings and text:** a second, optional model set, a language choice, left-to-right lines in a transcript, credits, and the
  recogniser's name in each transcript.
- **Still to measure:** battery, and both models loaded together inside the app.

## How it was measured

Accuracy: sherpa-onnx 2.0.4 for Python on a laptop, int8 files. Zipformers as in the app: `modified_beam_search`, 4 paths, 2 s of silence at the end.
Parakeet: greedy search. The Hebrew model is the revision the app pins; v4 is revision `fc1af70a`.
Punctuation, case, vowel points and hesitations were ignored, and every run of number words or digits counted as one equal token.

- Read Hebrew and English, and the Latin-letter set: [FLEURS](https://huggingface.co/datasets/google/fleurs) (CC-BY-4.0).
- Spontaneous Hebrew: [Knesset Committees Panel](https://huggingface.co/datasets/knesset-asr/knesset-committees-panel) (CC-BY-SA-4.0). Its references are
  edited protocols, so the true error rate is lower than shown.
- Spontaneous English: [AMI](https://huggingface.co/datasets/edinburghcstr/ami) headset recordings (CC-BY-4.0).
- English with Hebrew words: [Bamba Bench](https://huggingface.co/datasets/Hebrish/Bamba-Bench) (CC-BY-4.0), one speaker.
- "In turn": FLEURS sentences joined with 0.4 s pauses. **This is artificial**: the speaker changes with the language.

Limits: the samples are small. No openly downloadable, licensed recording of spontaneous Hebrew conversation with English in it was
found, so that case is untested. The Hebrew models may have been trained on some of the same Knesset recordings.
