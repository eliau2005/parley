# Parley

Android app that keeps a searchable, readable library of recorded phone and messenger calls. It transcribes on the
phone, can back up to the user's own Google Drive, and can free space on the phone while keeping every call one tap away.

Recordings are made by another app: JemRec (by default `Recordings/JemRec/yyyyMMdd_HHmmss_in|out[_app][_caller].ogg`), SKVALEX or
the recorder of Samsung or vivo phones; [their folders and file names](RECORDERS.md). Parley never records. In Drive it touches only its own files, marked with `parley_*` properties, in its own folder: under the
`drive.file` scope, other apps of the same Google Cloud project could be visible to it, and it must never change theirs.

## Rules that must always hold
1. **Nothing is deleted from the phone except by the user in the Free up space screen.** `SpaceManager` in `:cloud:drive`
   is the only caller of `MediaStore.createDeleteRequest`, and nothing in Parley calls `ContentResolver.delete` or
   `File.delete` on a recording. No worker, schedule, setting or notification may reach it.
   Transcript export replaces only its own `….parley.json` files in the folder the user chose, and removes none.
2. A file may be offered for removal only after a **live** check that Drive holds it, not trashed, with equal size and MD5.
3. A row in the library is never dropped because its audio left the phone. Its transcript stays.
4. Drive backup is optional. Everything except cloud features works without a Google account, and offline.
5. Voiceprints and API keys never leave the phone, are excluded from Android backup, and are never logged.
   Names, numbers and transcript text are never logged either. Transcripts are written outside the app's private storage only
   where the user says so: automatic export first says that other apps can read them there, and backup sends them to Drive only
   after the user chose that. The choice is recordings alone at first. Reading them back from Drive needs no such choice.
6. Gemini is off by default. Connecting it says plainly that call audio is sent to Google and may be used for training, and sends
   nothing. Calls go there without a tap for each only after the user has chosen which, and agreed again.
7. An update is installed only by the user's tap, and Android asks again. Nothing is offered that is not newer, signed
   like the installed app and identical to what GitHub published. The check sends nothing about the user.
   Turning it off, in Settings or in the banner that shows a new version, also ends the banner.
8. English is the source language (`values/`), and every translation is complete. Hebrew (`values-iw/`) is right-to-left. German (`values-de/`) says “du”.

## Modules
| Module | Holds | May depend on |
|---|---|---|
| `:core:domain` | Models and the interfaces between modules. No logic. | – |
| `:core:data` | Room catalogue and search, settings, scan for recordings, call log, contacts | domain |
| `:cloud:drive` | Google authorization, Drive client, backup worker, Free up space, streaming | domain |
| `:speech` | Models, decoding, recognition, speaker identification, Gemini, transcription worker | domain |
| `:update` | Checking, downloading and verifying a newer release from GitHub, handing it to Android's installer | domain |
| `:app` | Compose UI, navigation, player, transcript export, wiring (`AppGraph`) | all |

`-Pparley.store=fdroid` makes the build for F-Droid: another way to sign in to Google, `:sherpa` compiled here, and no
`:update`. Everything else is the same. [Why and how](F-DROID.md).

Modules talk only through `:core:domain` interfaces. Wiring is by constructor: `:app` has one `AppGraph`, no DI framework.
Each module exposes one entry point (`DataModule`, `DriveModule`, `SpeechModule`, `UpdateModule`), including its WorkManager
`WorkerFactory`; `:app` joins them in a `DelegatingWorkerFactory`.

## Background work
- A `MediaStore` content trigger and a 15-minute periodic scan (owned by `:app`) call `RecordingRepository.scan()`, then
  `TranscriptionController.onNewRecordings`, and `BackupController.backUpNow` when backup is on.
- A scan that finds a call still being written looks again a minute later: its end may come while no trigger is armed.
- Workers handle one recording at a time, check `isStopped`, and save after each, so being stopped loses at most one.

## Transcripts in Drive
`TranscriptBackup` in `:cloud:drive` keeps one file per transcript, in [the format of the export](TRANSCRIPT-FILES.md), next to the
recording. `TranscriptRestore` brings files back: when an account is connected, once a day, and when the user asks in Settings.

**A file is replaced only by a phone that has seen the very version it replaces.** Several phones can share a Drive, so an MD5 that
differs does not say who is right. For each transcript Parley remembers the version in Drive that it last read or wrote
(`DriveMemory.transcripts`). While Drive still has it, a difference is a change made on this phone, and is sent. Any other version is
read first, and `TranscriptFiles.whoWins` decides. Should that memory be lost, the files are only read again.

| The phone's transcript | Drive's | What happens |
|---|---|---|
| None | Any | Restored |
| Not changed since the phone last saw Drive | Changed by another phone | Drive's is taken, unless that would replace corrections by a version without any: then each side keeps its own |
| Corrected | Not corrected | The phone's stays, and replaces the file |
| Not corrected | Corrected | Drive's is taken |
| Corrected | Corrected in another way | The phone keeps its own and puts it in a new file. The other file stays in Drive |
| Not corrected, and never compared with Drive | Not corrected | Drive's is taken: what is here was made without knowing of it |
| Made again since | Also made again | The later one |

A new phone therefore cannot put a transcript of its own over a corrected one, whatever runs first. Three more things keep the
work from being done twice:
- The restore comes before anything else in a run, and before calls that are only in Drive join the library. Such a call is added
  in one database step with its transcript, so nothing can queue it in between. A transcript without a recording becomes a call
  without audio, and gets the audio if its recording turns up later.
- `TranscriptRepository.restore` and `save` name the transcript they expect to replace. A correction made during the restore, and a
  transcript restored while the same call is being transcribed, both stay.
- `DriveMemory.restorePending` stays set until everything has been read, so that any later run finishes what was cut short.

Learned words are not applied to a restored transcript, and are not in Drive themselves. Neither are voiceprints.

## Transcript export
`TranscriptExport` in `:app` keeps a JSON file of every transcript in a folder the user chose; [the format](TRANSCRIPT-FILES.md)
is a promise to other apps. Each run compares the whole library with a ledger of what was written, so no change has to be reported
to it exactly: a change only schedules a run, and a run that failed or was stopped is made up for by the next one.

## The recordings folders
There can be several, one for each recorder, and all are read in the same scan. A file that is in two of them is one call.

JemRec can save to any folder picked in Android's folder picker, also on a memory card. It creates the file there through
Android's own storage provider, so the file is a normal one and reaches `MediaStore` like those in `Recordings/JemRec`.
Parley therefore keeps each chosen folder as a path and a volume, and reads it through `MediaStore`:
- The picker only names the folder. Its access is not kept, so there is no second permission that can be lost, and every
  recording has a `MediaStore` address, which the content trigger, playback, sharing and `createDeleteRequest` rely on.
- What `MediaStore` does not hold is refused when picked: other apps' storage such as a cloud drive, USB drives and hidden
  folders. A folder with a `.nomedia` file looks empty in `MediaStore`; the file
  itself can be seen, also in the folders above and inside, so the app then says which folders it has to go from.
- Folders read before are remembered. Nothing new is taken from them, but calls in the library keep their audio there,
  and find it again after a card was out or `MediaStore` was rebuilt.
- The folders inside it belong to it. SKVALEX has one for each direction.
- SKVALEX's files are not in `MediaStore` until something asks for it, so a scan first has Android look at the chosen folders
  (`MediaScannerConnection`). Not at the top of the storage, where that would go through everything.
- A folder that is not there, or whose card is out, has no files: its calls stay in the library without audio until it is
  back. A failed query or a missing permission changes nothing.

## Speech pipeline
Prototype and measurements: `research/*.py` and `docs/SPEECH.md`.

## Known limits
- Two recorders that record the same call make two calls of it: nothing in the files says that they are one.
- A call's id is its file name. A recorder that renames its files, as SKVALEX does by default when a contact changes, makes a second
  call of it, and the first stays without audio.
- Two phones backing up to one Drive can each have a recording with the same id (recorded in the same second, in the same
  direction) but with different audio. Both files stay in Drive; the library shows only one of them.
