# Speech pipeline: what was measured and must be kept

Everything runs in sherpa-onnx 2.0.4 (Apache-2.0), 16 kHz float.

## Languages and models
`CallLanguages` in `:core:domain` is the one list of languages: for each its model, with addresses at a fixed revision, sizes,
SHA-256, licence and credit. The app downloads only the models of the languages the user chose, plus CAM++ for telling voices
apart, checks size and SHA-256, and keeps them in `noBackupFilesDir`. Setup, settings, credits, downloads and the instructions
for Gemini all read the list, and `CallLanguagesTest` checks every entry.

| Language | Model | Kind | Download, with CAM++ |
|---|---|---|---|
| English | Parakeet TDT 110M int8, NVIDIA (CC-BY-4.0) | `NEMO_TRANSDUCER` | 165 MB |
| Hebrew | zipformer2-66m-streaming-he int8, Yakov Kolani, trained on ivrit.ai data (CC-BY-4.0) | `ZIPFORMER2_STREAMING` | 101 MB |
| German | Parakeet Ultra int8, Moondream, from NVIDIA's Parakeet TDT 0.6B v3 (CC-BY-4.0) | `NEMO_TRANSDUCER` | 700 MB |
| English and Hebrew | | | 237 MB |
| English and German | Parakeet Ultra alone | | 700 MB |
| All three | | | 772 MB |

A model may hear a language that has a model of its own (`alsoHears`). Whoever chose both then gets only the one that hears both.

`ZIPFORMER2_STREAMING` hears a call as it goes, in parts of up to five minutes, as described next. `NEMO_TRANSDUCER` gets speech
cut at pauses of 0.3 s into stretches of at most 15 s. **It must never get a long recording at once:** on the phone 226 s took
1.9 GB, 15 s about 330 MB. Parakeet Ultra is larger: about 1.35 GB at its peak on a laptop, with the same short stretches.

## Recognition (`research/zt.py`)
Online transducer, `modelType=zipformer2`, `modified_beam_search` with 4 paths. Append 2 s of silence, `inputFinished`,
decode until not ready. Tokens starting with `▁` or a space begin a word; token timestamps give word times. Then join runs
of single spoken digits ("4, 1, 3" -> "413"). Automatic gain did not help regular calls: do not add it there.

## More than one language
With one language its model is used directly. With more, every model hears the whole call, and each stretch of speech keeps the words
of one of them: the one with the most points (`Evidence`, `chooseLanguages`). Points are for how sure the model was, where
sherpa-onnx tells (not for offline models on Android), and for letters per second, letters in a foreign script and
common words. Stretches under a second go with their neighbour. Languages that are heard by one model are not told apart, as
there is nothing to choose. The call menu can transcribe a call again in one language.

The weights are a logistic regression, fitted on 261 public Hebrew and 290 English clips in telephone quality, with mistakes about
Hebrew counting eight times. Word error rate in percent, on calls put together from other clips of the same public sources
(FLEURS, Knesset committees, AMI):

| Call | Only Hebrew chosen | Only English chosen | Both chosen |
|---|---|---|---|
| Hebrew, spontaneous | 25.5 | - | 25.6 |
| Hebrew, read | 25.3 | - | 25.5 |
| English, spontaneous | 92.9 | 23.9 | 27.6 |
| English, read | 63.9 | 37.5 | 38.5 |
| Both, spontaneous | 59.8 | 59.3 | 26.1 |

So whoever speaks only English on the phone does better with only English chosen. The level that counts as speech was chosen on these
calls, so expect a little less on others. The two kinds of speech differ too much to say which language is recognised better.

### German
Compared on 240 clips (46 minutes) in telephone quality, in stretches as the app cuts them. Free speech is from the European
Parliament (VoxPopuli, CC0), read speech from FLEURS. Word error rate in percent, and the most memory the
process took on a laptop:

| Model, int8 | Files | Free speech | Read | Memory |
|---|---|---|---|---|
| **Parakeet Ultra** | 672 MB | **9.7** | **6.4** | 1.36 GB |
| Parakeet Redux, int4 | 388 MB | 10.0 | 11.5 | 0.74 GB |
| Parakeet primeline, tuned for German | 671 MB | 10.6 | 8.1 | 1.37 GB |
| FastConformer German, NVIDIA | 136 MB | 10.9 | 7.5 | 0.48 GB |
| Parakeet TDT 0.6B v3, NVIDIA | 672 MB | 11.8 | 7.1 | 1.37 GB |

Ultra was chosen for accuracy. FastConformer is the one to go to if its size, memory or speed turns out to be a problem. TinyASR was
not measured, because sherpa-onnx 2.0.4 cannot run it. NVIDIA trained on other parts of VoxPopuli, so real calls will come out worse than
this, for every model here.

Ultra also hears English, and better than the English model, so it does both for those who chose both. Two models in the same
script were measured first: German speech then lost 10 to 12 words in a hundred to the English model.
Its weights against the Hebrew model were fitted on 237 clips of German and English and 83 of Hebrew. The whole table is in
[LANGUAGES.md](LANGUAGES.md#5-what-the-pull-request-must-show): Hebrew calls lose about 1 in a hundred when German is chosen too, and German calls 0.5 to 1 beside Hebrew.

Not measured for German: a phone (speed, memory, battery), real calls, dialects, and Austrian or Swiss speech.

### Limits
Not measured: real calls, two models for languages in the same script beyond the above, and battery. A word of one language inside a
sentence of the other often comes out wrong. More in [ENGLISH.md](ENGLISH.md).

## Who is speaking
**First decide the layout from the audio, never from the file name alone.** Regular calls are one mix copied to both
channels: the difference between channels is codec noise. Messenger calls have truly separate channels. Use the
correlation of the two channels (regular ≈ 1.0, messenger −0.24…0.04): separate when < 0.9. (A
peak threshold on the difference got 16 of 26 regular calls wrong.)

**Separate channels** (`research/wt2.py`, PCT=88 MAR=3; 95% of matched words on the right side): the right channel holds only
the other party. The left is the user's microphone plus a delayed (~36 ms) echo of the right. Estimate the echo level,
mute left frames explained by echo, level each side, recognise each channel on its own, drop left words that match a right
word within 0.7 s (similarity ≥ 0.5), merge by time. Clean left-only speech is where the user's voiceprint is learned.

**One mix** (`research/emb.py`, `research/vid.py`; ~92% of matched words): CAM++ embeddings on 1.5 s windows every 0.4 s over speech;
score = similarity to the user's voiceprint minus similarity to the other party's; refine both for up to 6 rounds;
smooth with Viterbi (scale 12, switch cost 0.5). Start the other party from their stored voiceprint, else from the windows least
like the user. Each word takes the label of the nearest window.

**Learning:** the user's voiceprint starts from messenger calls and is updated by confident calls only; a sample far from the
others (median similarity ≤ 0.4) is rejected (one of eight real samples was somebody else on the user's side). One voiceprint per
party key. Without a user voiceprint yet, still separate the two voices but label them UNKNOWN rather than guess, and re-label
later once it is learned. Similarities are stored per contributing recording so a swapped call can be unlearned.

## Pixel 10 Pro XL, two mid cores
Recognition 22× real time, CAM++ 11×. About 2% battery for 55 minutes of calls. More than two threads is slower.

## Gemini (optional, user's own key)
Free quota is counted per model per day. Chain: `gemini-3.8-flash` → `gemini-3.6-flash`
(`gemini-3-flash-preview` returned broken timestamps: leave it out, and `gemini-3.5-flash`, because Google passes it on to
`gemini-3.6-flash`). The transcript names the model that `modelVersion` says has answered. On 429 skip that model until its quota resets (midnight
Pacific). `streamGenerateContent?alt=sse`, JSON schema output, `maxOutputTokens` 65536, thinking level low, safety BLOCK_NONE,
read timeout 75 s; finish reasons SAFETY/OTHER/… are retryable, MAX_TOKENS is an error. Prompt and parsing:
`GeminiEngine` and `GeminiAnswer`. Speaker labels for a mix come from our own voice
identification, not from Gemini's guess of who is the user.

### Which calls it gets
A key alone serves only “Improve with Gemini”, one call at a time. `Settings.geminiEnabled` lets it work by itself, on the calls that
`Settings.geminiRule` fits: chosen people (by `partyKey`), a minimum or maximum length, or both together. `mayAskGemini` decides, again
right before any audio leaves the phone. Calls that do not fit are transcribed on the phone, and wait for its model if that is not
there, without holding up those that Gemini may get. Audio that is only in Drive needs its separate switch as well.

### A model chosen by the user
Automatic is the chain above. A chosen model is the only one asked: no other Gemini model steps in, because it may cost more.
- **Out of quota**: as with the chain, the phone transcribes calls without a transcript, and the rest wait for the quota.
- **Refused** (404, 402, a 429 with `limit: 0`, `FAILED_PRECONDITION`, or a 400 saying the model does not do this): not asked again
  until the user chooses anew. The phone transcribes calls without a transcript; others keep theirs. Settings and the call say why.
- **Replaced**: Google answers some retired names with another model at that model's price. `modelVersion` in the answer shows
  it. That one transcript is kept under the name of the model that made it, and then it counts as refused.

The list comes from `GET /v1beta/models` with the user's key, at most once a day, and is kept for when there is no internet
(`GeminiCatalogue`). It has no field for modalities, and being listed does not mean that the key may use a model. So specialised
models are left out by name, and so are `gemini-transcribe-1` (drops parts of calls), the `latest` names and those that Google
already answers with another model. Checked against Google's documentation on 2026-12-25.

## Can the recogniser learn from what it transcribes? (measured 2026-12-24, 25 regular calls, leave-one-out)
Hotwords in the beam search, chosen only from the other calls. Disagreement with Gemini's transcript:
no vocabulary 35.1%; 250 frequent words from Parley's own transcripts 34.6%; 108 words it had missed 34.9% (35.3% at
twice the weight); contact names 35.1%. Too small to be worth it. Training on its own output would also teach it its own mistakes, and
sherpa-onnx cannot train on the phone. What can teach it is the user's corrections, which Parley does not collect yet.

## English and mixed calls
The models compared, the numbers and the recommendation: [ENGLISH.md](ENGLISH.md).
