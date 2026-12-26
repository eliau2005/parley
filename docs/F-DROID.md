# F-Droid

Parley is one app with two builds. The one on the releases page is the default and is what every command here builds. The one
for F-Droid is made with `-Pparley.store=fdroid`, because F-Droid accepts only free software compiled from source.

| | GitHub (`src/github`) | F-Droid (`src/fdroid`) |
|---|---|---|
| Signing in to Google Drive | Google's library `play-services-auth` | Android's `AccountManager` |
| Updates | Parley's own, from the releases | F-Droid; `:update` is not in the app |
| sherpa-onnx | The author's compiled library | Compiled in `:sherpa` from the submodule `sherpa/source`, with ONNX Runtime from Maven Central |

Everything else, also all of the backup itself, is the same code.

## Signing in without Google's library
`AccountManager` is part of Android. It asks the Google account on the phone for a token, so Google Play services or microG
must be there, as for the other build, but Parley contains nothing of theirs. Google knows the app by its package name and
certificate, and the project, the client and the `drive.file` scope are the same. So there is nothing to set up in Google
Cloud, and a backup made by one build is seen by the other.

A browser sign-in (AppAuth) was considered and not taken: Google
[no longer supports](https://developers.google.com/identity/protocols/oauth2/native-app) sending the answer back to an Android
app that way, and its [policies](https://developers.google.com/identity/protocols/oauth2/policies) do not allow using the client
of another platform.

## One signature, so either can replace the other
Both builds have the same package name, version code and signing key. So F-Droid can update a Parley that was installed from
an APK, with all data kept. After that Android shows Parley's Google account to it again only once the user has chosen it, so
Drive backup asks to sign in one time.

This holds only while F-Droid publishes **our** file. It builds the tag itself, compares, and publishes ours when both are
the same ([reproducible builds](https://f-droid.org/docs/Reproducible_Builds/)); otherwise it skips the version. Never let it
sign Parley with a key of its own: those installs could not be updated from here, nor ours from there.

What keeps the build reproducible: one commit, one version of the NDK, CMake, JDK and Gradle, no path of the computer in the
native library (`sherpa/build.gradle.kts`), no build id and no debug symbols. Checked in December 2026: two builds in different
folders of one computer gave the same file. F-Droid's computer is the test that counts, and it built 0.8.0 exactly as
GitHub did. Signing keeps the alignment as built (`--alignment-preserved`), because F-Droid copies our signature onto its own file.

## What happens at a release
1. The Release workflow builds both, signs both after the approval, and attaches to the release, besides the normal files,
   `parley-X-fdroid.reference` (the APK for F-Droid) and `version.txt`.
2. F-Droid looks at `version.txt` regularly, sees the new version, adds it to its recipe, builds and compares it, and
   publishes. Nobody has to do anything. It usually takes some days.

**The file must not be called `.apk`.** Installed Parleys and the website take the only `.apk` of the newest release. With two of
them they would find none, and updates would stop for everyone.

## Building it here
```bash
git submodule update --init sherpa/source
sdkmanager "ndk;27.2.12479018" "cmake;3.31.6"
./gradlew -Pparley.store=fdroid :cloud:drive:testDebugUnitTest :app:assembleRelease
```
A new version of sherpa-onnx is raised in two places, and the build refuses when they differ: `sherpa` in
`gradle/libs.versions.toml`, and the submodule (`git -C sherpa/source fetch --tags && git -C sherpa/source checkout vX`).

## The first submission, once
1. Release a version with this in it.
2. Fill in `VERSION`, `CODE` and `FULL_COMMIT_HASH` in [the recipe](fdroid/app.parley.yml).
3. Fork [fdroiddata](https://gitlab.com/fdroid/fdroiddata), add it as `metadata/app.parley.yml`, and open a merge request
   with the *App inclusion* template. F-Droid's own CI builds it there and compares it with ours.

From then on the copy in fdroiddata is the real one, and F-Droid's bot keeps it up to date. The texts and pictures of the store
page come from `fastlane/metadata/android` here.
