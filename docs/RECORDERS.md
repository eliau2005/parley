# Call recorders

Parley reads the calls in the folders listed in Settings under **Storage**, and in the folders inside them. A file is
taken for a call by its name, so a recorder's file names must keep their usual pattern.

| Recorder | Usual folder | File name | Direction of the call |
|---|---|---|---|
| JemRec | `Recordings/JemRec` | `20261217_152834_in_whatsapp_Dana.ogg` | In the name |
| SKVALEX | `Documents/voix` | `incoming/[Dana]_[+972521234567]_2026-12-17_15-28-34.opus` | The `incoming` or `outgoing` folder |
| Samsung | `Recordings/Call` | `Call recording Dana_261217_152834.m4a` | From the phone's call log |
| vivo | `Recordings/Record/Call` | `Dana_20261217_152834.m4a` | From the phone's call log |

JemRec makes OGG files. SKVALEX files can be OGG, Opus, M4A, MP3, WAV, FLAC, AAC or AMR, Samsung files M4A or AMR, and vivo files M4A, MP3 or WAV.
When neither the recorder nor the call log tells the direction, the call is shown without one.

## Two recorders
Add a folder for each recorder with **Add a folder** in Settings. For example, `Recordings/Call` for the regular calls that a Samsung
phone records, and `Recordings/JemRec` for the WhatsApp calls that JemRec records. All calls are in one library. The cross beside a
folder takes it out again, and the calls already in Parley stay.

Let each recorder record different calls. When both record the same call, it appears twice, because each makes a file of its own.

## SKVALEX
Checked with version 3.8.2 on Android 16.

1. **Delete the file `.nomedia`** in SKVALEX's folder, and in `incoming` and `outgoing` if they have one, with a file app that shows hidden files. SKVALEX puts one in every folder
   it is given, and it hides the recordings from Android's index, which is where Parley finds them. It did not come back
   after later calls.
2. In SKVALEX, under Settings, Folders and Files, leave **Pattern** as it is and turn off **Auto-rename files**. Parley knows a
   call by its file name: when the file is renamed, the call appears a second time, and the first one stays without audio.
3. In Parley, add the folder that holds `incoming` and `outgoing`, such as `Documents/voix`.

SKVALEX does not tell Android of a new file, so Parley asks Android to look whenever it looks for calls itself: when it opens, on
Look again, and about every 15 minutes. A new call can therefore take that long to appear.

Messenger calls recorded by SKVALEX are shown as phone calls, since its usual file name does not say which app it was.

## Samsung
Add `Recordings/Call`. Allow Parley to read the call log: the file name has no direction. The names were not checked on
a Samsung phone. If your calls are not found, please open an issue with a file name, with the person's name and number changed.

## vivo
Add `Recordings/Record/Call`. Allow Parley to read the call log: the file name has no direction. Other apps name their files the
same way, so Parley takes such a file for a call only when it is directly in a folder named `Call`. Voice memos in
`Recordings/Record` are left out.
