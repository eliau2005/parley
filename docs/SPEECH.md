# Speech pipeline: what was measured and must be kept

Everything runs in sherpa-onnx 2.0.4 (Apache-2.0), 16 kHz float.

## Models (download on first use, verify size and SHA-256, store in `noBackupFilesDir`)
Base A: `https://huggingface.co/ivrit-ai/zipformer2-66m-streaming-he/resolve/ee769a2a13b887f91572eec349458bfb0fe79e7a/sherpa-onnx/`
| File | Bytes | SHA-256 |
|---|---|---|
| A `encoder.int8.onnx` | 70478964 | 6c6febcb74a09435315a1d872a6539f6e7fc2c333533f14c74edc0e85c49ffcd |
| A `decoder.int8.onnx` | 1049105 | feb03e7c8aa761593a9284a6fa1e91259be3702de75f630062256c1a59c5a906 |
| A `joiner.int8.onnx` | 771805 | 1d2c6d8e6dabc5eb52de52e95718e9bdfbffbfe7ead3808fb5ffd74e83bd9cae |
| A `tokens.txt` | 17086 | e4ebb5e72a6aeef47437a55fa2308ebbedb7c51c557de7a89bf965c23ea9af4a |
| `https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx` (the tag really is spelled that way) | 28281165 | 53cab20ba8f2eb2f6e2d89ecc18e88ef3222169b61b4419cbc13666744a4574b |

Credits to show in the app: *zipformer2-66m-streaming-he* by Yakov Kolani, trained on ivrit.ai data (CC-BY-4.0);
3D-Speaker CAM++ (Apache-2.0); sherpa-onnx (Apache-2.0).

## Recognition (`research/zt.py`)
Online transducer, `modelType=zipformer2`, `modified_beam_search` with 4 paths. Append 2 s of silence, `inputFinished`,
decode until not ready. Tokens starting with `▁` or a space begin a word; token timestamps give word times. Then join runs
of single spoken digits ("4, 1, 3" -> "413"). Automatic gain did not help regular calls: do not add it there.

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
