# Transcript files: the format for other apps

Parley can write a transcript as a JSON file: by hand from the menu of a call (**Export as JSON file**), or by itself after
every transcription, into a folder the user chooses (Settings, **Export transcripts automatically**, off at first). This
page describes the files, so that another app can rely on them.

The backup to Google Drive writes the same format when the user chose to back up transcripts. There the name is that of the
recording's copy in Drive, followed by `.parley.json`. Parley reads those files back on another phone, or after it was installed
again: [Restoring from Drive](#restoring-from-drive).

## Example
`20261224_143205_in_whatsapp.ogg.parley.json`, UTF-8:
```json
{
  "format": "parley-transcript",
  "version": 1,
  "recording": {
    "id": "20261224_143205_in_whatsapp.ogg",
    "fileName": "20261224_143205_in_whatsapp.ogg",
    "startedAt": "2026-12-24T14:32:05+02:00",
    "durationMs": 94000,
    "direction": "incoming",
    "app": "whatsapp",
    "otherParty": {
      "name": "Dana",
      "number": null
    }
  },
  "transcript": {
    "engine": "on_device",
    "model": "zipformer2-66m-he",
    "createdAt": "2026-12-24T12:40:00Z",
    "edited": true,
    "segments": [
      { "speaker": "other", "startMs": 800, "endMs": 2410, "text": "היי, מה נשמע?" },
      { "speaker": "me", "startMs": 2900, "endMs": 4000, "text": "הכול טוב.", "original": "הכול טור." }
    ]
  }
}
```

## Fields
Every field is always there, except `original`. Only `name` and `number` can be `null`: the other party is not known, or only in
part.

| Field | Meaning |
|---|---|
| `format` | Always `parley-transcript` |
| `version` | Version of this format, a whole number. See [What may change](#what-may-change) |
| `recording.id` | Identifies the call. Unique, and never changes |
| `recording.fileName` | Name of the original recording. **Use this to find the audio** |
| `recording.startedAt` | Start of the call, ISO 8601 with the offset from UTC |
| `recording.durationMs` | Length of the recording in milliseconds |
| `recording.direction` | `incoming` or `outgoing`, or `unknown` when neither the recorder nor the call log told it |
| `recording.app` | `phone` for a regular call, or `whatsapp`, `whatsapp_business`, `telegram`, `viber`, `signal`, `messenger`, `google_meet`, `google_voice`, `zoom`, `microsoft_teams`, `other` |
| `recording.otherParty` | Contact’s `name`, and `number` with `+` and a country code, or as people write it locally (`052…`): always so in Israel, elsewhere only when its country is not clear |
| `transcript.engine` | `on_device`, or `gemini` when the user had it transcribed by Google Gemini |
| `transcript.model` | The model's name, for information |
| `transcript.createdAt` | When the call was transcribed, in UTC. Correcting the text does not change it |
| `transcript.edited` | `true` when the user corrected at least one line by hand |
| `transcript.segments` | What was said, in order of time. At least one |
| `segments[].speaker` | See below |
| `segments[].startMs`, `endMs` | Milliseconds from the start of the recording. Segments can overlap when both sides speak |
| `segments[].text` | The text as Parley shows it, with the user's corrections |
| `segments[].original` | Only in a line that the user corrected: what the engine wrote there. Files written before this field was added do not have it, also where `edited` is `true` |

Speakers:
- `me`: the owner of the phone. `other`: the other party.
- `voice_1`, `voice_2`: two voices were told apart, but it is not known yet which one is the owner's.
- `unknown`: the voices could not be told apart.

## The files in the folder
- The name is the recording's file name followed by `.parley.json`. The file that the user names by hand can have any name, so
  trust what is inside it.
- A file is replaced when its content changes: the text is corrected, the speakers are changed or become known, the contact
  changes, or the call is transcribed again. This usually takes a few seconds, but Android can delay it.
- A new version is first written as `….parley.json.part` and then renamed. Ignore `.part` files. For a moment between the two
  there can be no file. In the rare folder whose app cannot rename, the file is written in place; if it is not valid
  JSON, read it again a little later.
- A call in which nothing was said gets no file.
- Parley does not read the files in this folder back, and changes made to them are lost when it writes them again.
- Parley never removes a file, except to put a newer one in its place. A file that you delete comes back only when its
  transcript changes, when the folder itself was gone for a while, or when export is turned off and on again.

## Restoring from Drive
Only the files that Parley's own backup made in Drive are read, and they are held to the rules for every reader:
- A higher `version`, or an `engine` that this Parley does not know, needs a newer Parley. The file is left exactly as it is, and
  no other is made beside it.
- A file that is not whole, or is about another call than Drive says, is left as it is too. If the phone has a transcript of that
  call, it goes into a new file.
- Unknown fields are ignored. An unknown `app` or `direction` reads as `other` or `unknown`, an unknown `speaker` as `unknown`.
- Where `edited` is `true` and no line has `original`, every line counts as corrected, so that nothing automatic replaces the text.

Which version stays when the phone and Drive have different ones is in [the architecture](ARCHITECTURE.md#transcripts-in-drive).

## What may change
Within one `version`, fields are only added, and `direction`, `app`, `engine` and `speaker` can get new values. **Ignore fields you do not
know, and accept values you do not know.** A field is never removed, renamed or given another meaning without a higher
`version`; refuse a version higher than you support.

In the code the format is `TranscriptFile.kt`, and `ExportTest` compares it with an example like the one above.
