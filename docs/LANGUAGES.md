# Adding a language

There are two kinds, and neither needs the other:

- [**A language of calls**](#a-language-of-calls): Parley transcribes calls in it. Needs a speech model and measurements.
- [**A language of the app**](#a-language-of-the-app): Parley's own screens are in it. Needs a translation, and no programming.

If you only want to ask for one, [open a language request](https://github.com/eliau2005/parley/issues/new?template=language.yml).
If you want to add one, open the request too and say so there, so that no two people do the same work.

## A language of calls

### 1. Find a model
It has to run in [sherpa-onnx](https://k2-fsa.github.io/sherpa/onnx/pretrained_models/index.html), as one of the kinds the app knows:

| `ModelType` | What it is |
|---|---|
| `ZIPFORMER2_STREAMING` | A streaming Zipformer2 transducer from icefall |
| `NEMO_TRANSDUCER` | An offline NeMo transducer, such as Parakeet TDT or FastConformer |

Another kind needs code in `SherpaRecognizer.kt` as well. Say so in the request first.

- **Files:** an int8 `encoder`, `decoder` and `joiner`, and `tokens.txt`, each at an address of its own. An archive does not work.
- **Address:** on Hugging Face at a full commit, `…/resolve/<40 characters>/…`, never `main`. The app refuses a file whose SHA-256 is
  not the one in the list, so a file that changes would stop everybody's downloads.
- **Licence:** CC BY 4.0, Apache 2.0 or MIT. Not one that forbids commercial use, asks people to sign in, or is missing.
- **Size:** everybody who chooses the language downloads it. English is 137 MB, Hebrew 72 MB and German 672 MB, without the 28 MB for telling voices apart.
- **Several languages in one model** are fine: each gets an entry with the same `SpeechModelInfo` object, and it is downloaded once.
  Parley does not work out which of them is spoken, so the model has to do that by itself.

### 2. Measure it
The scripts are in [`research/languages`](../research/languages). They download the models and public recordings, make them sound like a
phone call, put calls together from them, and transcribe those as the app does. You need Python 3.12, ffmpeg and about 1 GB of disk for each pair of languages. Each step takes a
few minutes.

```bash
cd research/languages
python3 -m venv work/env && work/env/bin/pip install -r requirements.txt
work/env/bin/python prepare.py en he
work/env/bin/python measure.py en he
```

Add your language to `languages.py`, and its code to the commands. [FLEURS](https://huggingface.co/datasets/google/fleurs) has read
speech in 102 languages. People on the phone do not read aloud, so look for conversation too, and add a function for it to
`prepare.py`, like the ones for English and Hebrew.

**Use only public recordings whose licence allows it. Never your own calls, or anybody else's, and never commit recordings.**

### 3. Find the weights
When somebody chooses several languages, every model hears the whole call, and each stretch of speech keeps the words of the model
with the most points. `Evidence` says what gives points. The weights are found from the clips, not chosen by hand:

```bash
work/env/bin/python weights.py --fit xx xx en he
```

It fits the new model against those that are already there, whose weights stay as they are. Sending speech of an existing language
to the new model costs eight times as much as the opposite, so that a new language does not spoil the others. Then it says how
often each language went to the new model, also for clips it was not fitted on. Put the weights in `languages.py`, and run
`measure.py` with all the languages.

- `commonWords` are about 150 of the most common words, in lower case and without punctuation. They matter most for a language that
  shares its script with another.
- `sure` works only for `ZIPFORMER2_STREAMING`. sherpa-onnx does not tell Android how sure an offline model is.
- **Two models in the same script are hard to tell apart.** English and German were measured: German calls got 10 to 12 more words in a
  hundred wrong. If the new model also hears the other language at least as well, name it in `alsoHears` (`also_hears` in
  `languages.py`), and whoever chose both gets only the new model. `weights.py` and `measure.py` take that into account.

### 4. Add the entry
One entry in [`CallLanguages.kt`](../core/domain/src/main/java/app/parley/core/CallLanguages.kt), and nothing else. Setup, settings,
downloads, credits and the instructions for Gemini read it from there, and Android knows the language's name. Sizes and checksums:

```bash
cd work/models/<model> && stat -c '%s %n' * && sha256sum *
```

Give the model a `folder` of its own. Then run `tools/gradle.sh :core:domain:testDebugUnitTest`: `CallLanguagesTest` finds most slips. Add
the model to [the notices](../THIRD_PARTY_NOTICES.md) and your results to [SPEECH.md](SPEECH.md).

### 5. What the pull request must show
Title: `feat: transcribe calls in <language>`. In the text:

1. Links to the model, its licence and the recordings you measured on.
2. The whole table that `measure.py` prints, with your language **and every one that is already there**.
3. What `weights.py` prints, both lines of percentages.
4. A call transcribed by the app on a real phone: which phone, how long the call was and how long it took. Use a public recording,
   or one in which everybody agreed, and do not attach it.
5. What you did not measure, and what comes out badly. Say it plainly: people choose by it.

There is no fixed limit for errors, because the recordings differ too much between languages. As a guide, these are the languages
there are now, in percent of words, from these scripts:

| Calls | Minutes | en | he | de | en + he | en + de | he + de | en + he + de |
|---|---|---|---|---|---|---|---|---|
| en, spontaneous | 4 | 25.2 | 91.9 | 16.6 | 28.9 | 16.6 | 16.6 | 16.6 |
| en, read | 9 | 42.4 | 74.2 | 38.7 | 42.9 | 38.7 | 38.2 | 38.2 |
| he, spontaneous | 11 | 99.9 | 28.6 | 99.8 | 28.9 | 99.8 | 30.1 | 30.1 |
| he, read | 9 | 99.9 | 25.8 | 99.9 | 25.8 | 99.9 | 26.7 | 26.7 |
| de, spontaneous | 9 | 99.7 | 99.8 | 10.8 | 99.7 | 10.8 | 11.3 | 11.3 |
| de, read | 11 | 100.1 | 99.4 | 6.1 | 99.9 | 6.1 | 7.0 | 7.0 |
| en + he + de, spontaneous | 24 | 82.3 | 69.8 | 47.3 | 54.8 | 47.3 | 19.1 | 19.1 |
| en + he + de, read | 29 | 82.5 | 71.5 | 52.4 | 62.6 | 52.4 | 32.1 | 32.1 |

Calls that mix only English and Hebrew: 26.2 spontaneous and 45.1 read with both chosen.

These clips are not the ones behind the table in [SPEECH.md](SPEECH.md#more-than-one-language), so the numbers differ a little. A few
minutes of speech give a rough figure: do not read anything into a difference of one or two. English loses 4 in spontaneous calls
when Hebrew is chosen too, unless German is as well, whose model does English then. The weights lean towards Hebrew on purpose: see step 3.

What decides is whether the result is useful to read and search, and that **calls in the other languages do not get worse** by more
than about one word in a hundred when yours is chosen too.

## A language of the app

1. Copy `app/src/main/res/values/strings.xml` to `app/src/main/res/values-xx/strings.xml`, with your language's code, and translate the
   texts. Leave out those with `translatable="false"`.
2. Add it to `AppLanguage` in `core/domain/src/main/java/app/parley/core/Repositories.kt`, and to `localeFilters` in
   `app/build.gradle.kts`, with the same code.
3. Run `tools/gradle.sh :app:testDebugUnitTest --tests '*StringsTest'`. It finds missing texts, wrong arguments and missing plural forms.

- **Arguments** such as `%1$s` stay as they are, and may move within the sentence.
- **Plurals** need every form your language has for whole numbers, which may be more or fewer than in English.
- **Words, not letters:** say what the text means in the way people say it, short enough for a button. The English is plain on purpose.
- **Dates, numbers and names of languages** come from Android and need no translation.
- **Right to left** works by itself. Look at the screens anyway: add your language to `variants()` in `ScreenshotTest`, run it, and see
  `app/build/screenshots`.

Title: `feat: Parley in <language>`. Add two or three screenshots, and say whether you speak it as a first language. A second person who
does should read it before it is merged. Whoever changes a text later may not know your language, and will ask you in the pull request.
