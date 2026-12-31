# Parley

An Android app for reading, searching and keeping your recorded calls.

- **Transcribes calls on the phone** in the languages you choose, today Hebrew, English and German, and shows who said what. No server,
  no account.
- **Search** names, numbers and everything that was said. Tap a line to hear it.
- **Backs up to your own Google Drive**, if you want: recordings, transcripts or both. It can then free space on the phone: a call
  whose recording is backed up stays in the library and plays from Drive. Nothing is ever deleted from the phone unless you ask for it in the Free up space screen.
- **Restores on a new or a second phone**: connect the same Google account, and the recordings and transcripts in Drive join the
  library, with your corrections and who said what.
- **Exports transcripts as JSON files**, if you want, to a folder on the phone where [other apps can use
  them](docs/TRANSCRIPT-FILES.md).
- The app itself is in English, Hebrew and German. Android 13 or later, 64-bit ARM.

**Parley does not record calls.** It reads the recordings that JemRec makes in `Recordings/JemRec`,
and those in other folders that you add in Settings, made by JemRec, by [Call Recorder - SKVALEX](docs/RECORDERS.md#skvalex)
or by the recorder built into [Samsung](docs/RECORDERS.md#samsung) and [vivo](docs/RECORDERS.md#vivo) phones. [Two recorders](docs/RECORDERS.md#two-recorders) can be read at once.

<p>
  <img src="site/screens/call-en-light.webp" width="230" alt="A call shown as a conversation, with the player below">
  <img src="site/screens/library-search-en-light.webp" width="230" alt="Searching all calls for one word">
  <img src="site/screens/settings-en-light.webp" width="230" alt="Settings, with the Google Drive backup">
</p>

The calls in these pictures are invented.

[Website](https://eliau2005.github.io/parley/) · [Privacy policy](https://eliau2005.github.io/parley/privacy/) ·
[F-Droid](https://f-droid.org/packages/app.parley/) · [Releases](https://github.com/eliau2005/parley/releases)

## Install
From [F-Droid](https://f-droid.org/packages/app.parley/), which also brings the updates, a few days after they are released here. Or from GitHub:

1. Download `parley-….apk` from the [latest release](https://github.com/eliau2005/parley/releases/latest) on the phone.
2. Open it and allow the browser or file app to install it when Android asks.

Installed from GitHub, Parley looks for a newer release when it opens and once a day (this can be turned off), shows it in the library, and installs one only after you tap and Android
asks you. New versions are also announced in the [Telegram channel](https://t.me/ParleyAndroid). Your calls, transcripts and settings stay.

To check a download: `gh attestation verify parley-0.1.0.apk --repo eliau2005/parley` proves that it was built from this
repository, and the release shows its SHA-256.

## Privacy
Everything stays on the phone except what you turn on:

| What | Sent to | When |
|---|---|---|
| Recordings, transcripts or both, with name, number and time | Your own Google Drive | Backup is on (off at first). Only recordings, until you choose otherwise. Parley can see only files it made itself. |
| The audio of calls | Google Gemini, with your own key | you send a call to it, or chose which calls it gets by itself (none at first). With a free key, Google may use it for training. Calls that are only in Drive need a second switch. |
| Nothing about you; like any download, it shows your IP address | GitHub, Hugging Face | The speech models of your languages once, and a look for updates when Parley opens, at most once an hour, and once a day |

Transcripts can also be written as files to a folder you choose (off at first). They stay on the phone, but every app with
access to that folder can read them.

There are no analytics, no ads and no server of ours. Voiceprints never leave the phone. The
[privacy policy](https://eliau2005.github.io/parley/privacy/) has the details.

## Recording calls and the law
The rules for recording calls differ by country, and in some places by state. Some require everyone on the call to agree.
Knowing and following the rules that apply to you, also for keeping and sharing recordings and transcripts, is your
responsibility. This is not legal advice.

## Help add a language
Parley should work in as many languages as possible. [The guide](docs/LANGUAGES.md) says how to add one: a language that calls are
transcribed in, or a translation of the app, which needs no programming. Or
[ask for a language](https://github.com/eliau2005/parley/issues/new?template=language.yml).

## Build
JDK 21 and an Android SDK with platform 37.0.
```bash
tools/gradle.sh testDebugUnitTest :app:lintDebug
tools/gradle.sh :app:assembleDebug
```
Drive backup works only in a build that Google knows by its signature. For your own, see
[Google Cloud](docs/GOOGLE-CLOUD.md#for-a-fork). Everything else works without that.

- [Architecture, and the rules that must always hold](docs/ARCHITECTURE.md)
- [Speech: how it works and what was measured](docs/SPEECH.md)
- [Transcript files: the format for other apps](docs/TRANSCRIPT-FILES.md)
- [Contributing](CONTRIBUTING.md) · [Security](SECURITY.md) · [Releasing](docs/RELEASING.md)

## Credits
English speech recognition: [Parakeet TDT 110M](https://huggingface.co/nvidia/parakeet-tdt_ctc-110m) by NVIDIA,
[CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). German speech recognition, and English for those who chose both: [Parakeet Ultra](https://huggingface.co/moondream/parakeet-ultra) by
Moondream, made from NVIDIA’s Parakeet TDT 0.6B v3, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Hebrew speech recognition: [zipformer2-66m-streaming-he](https://huggingface.co/ivrit-ai/zipformer2-66m-streaming-he) by
Yakov Kolani, trained on ivrit.ai data, [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). Telling voices apart:
3D-Speaker CAM++. Running them on the phone: sherpa-onnx. See [third-party notices](THIRD_PARTY_NOTICES.md).

## Licence
[Apache-2.0](LICENSE). The speech models have their own licences, see above.

Parley is not affiliated with JemRec, SKVALEX, Samsung, vivo, Google or the messengers whose calls it can show.
