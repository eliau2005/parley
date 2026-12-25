# Can Parley transcribe English, and calls that mix both languages?

Measured 2026-12-25. Nothing in the app has changed.

**Recommendation: two models.** Keep today's Hebrew model as it is and offer NVIDIA Parakeet TDT 110M as an optional English
download, choosing the language for each stretch of speech. No single model we found keeps today's Hebrew accuracy, has
usable English, a suitable licence and a size that fits a phone. Before building it, the speed and memory have to be
measured on a phone.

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

Whisper tiny sent none of these 140 Hebrew clips to the English model, but needs another 104 MB. The probability rule needs no download, but took
3% of the spontaneous Hebrew clips for English. Hebrew must not get worse, so with that rule the English model should run only
on calls the user marks as English or mixed, or after a stricter check over the whole call.

### Speed and memory

Laptop (Core i7-1260P, two threads, 286 s of speech), **not a phone**. Use it only to compare the models with each other.

| | Download | Speed | Memory added when loaded | Peak memory of the test process |
|---|---|---|---|---|
| Today's model | 72 MB | 14x real time | 137 MB | 215 MB |
| v4 | 72 MB | 13x | 140 MB | 214 MB |
| Parakeet 110M int8 | 136 MB (108 MB packed) | 15x | 226 MB | 431 MB |
| Whisper tiny int8, language only | 104 MB | 25x | 137 MB | 433 MB |

Today's model runs at 22x on a Pixel 10 Pro XL ([SPEECH.md](SPEECH.md)). Parakeet costs about the same per second on the laptop, so running
both over a whole call would roughly double recognition time. That is an estimate, not a phone measurement.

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

- **Download:** 136 MB more, only for those who turn English on (about 100 MB today). The only int8 copy found is a `.tar.bz2` on the
  sherpa-onnx releases page. `ModelStore` fetches single files, so Parley must either unpack it or publish the files itself with credit.
- **Recognition:** Parakeet is an offline model in sherpa-onnx (`OfflineRecognizer`, `nemo_transducer`), which has a Kotlin API. It
  needs a second recogniser beside `SherpaRecognizer`, and speech cut at pauses instead of parts of up to five minutes.
- **Choosing and joining:** decide per stretch, then merge both models' words by time before speakers are assigned.
- **Settings and text:** a second, optional model set, a language choice, left-to-right lines in a transcript, credits, and the
  recogniser's name in each transcript.
- **First step:** measure Parakeet's speed, memory and battery on a phone. Stop there if they are poor.

## How it was measured

sherpa-onnx 2.0.4 for Python, int8 files. Zipformers as in the app: `modified_beam_search`, 4 paths, 2 s of silence at the end.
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
