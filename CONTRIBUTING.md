# Contributing

Open an issue before a large change, so that no work is wasted.

**Adding a language**, for calls or for the app itself, has [its own guide](docs/LANGUAGES.md).

1. Read the [rules that must always hold](docs/ARCHITECTURE.md#rules-that-must-always-hold). A change that breaks one is not
   merged, however useful it is.
2. Build and test: `tools/gradle.sh testDebugUnitTest :app:lintDebug`.
3. Open a pull request. Its title becomes the commit and the release note, so write it for the people who use the app:
   `feat: search by date`, `fix: keep playing when the screen turns off`. Kinds that users do not notice: `docs`, `ci`,
   `build`, `test`, `refactor`, `chore`.

**Never add real data**: no recordings, transcripts, names, phone numbers, e-mail addresses or Drive ids, also not in tests
and screenshots. Use invented ones, such as Dana, 052-1234567 and `me@example.com`. `tools/check-public.sh` finds common
slips.

Text on screen is in every language the app has (`values/` is English, `values-iw/` Hebrew, `values-de/` German), never only in one. If you do not know
one of them, say so in the pull request.
