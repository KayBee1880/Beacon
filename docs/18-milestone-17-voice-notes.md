# Milestone 17: Voice Notes (plan)

_2026-12-30, planned, not started_

Beacon sends text over Bluetooth and photos over Wi-Fi Direct. This milestone adds short voice notes: hold a button, speak, let go, and the note goes to the other phone. It starts once Milestone 16 is verified on both phones.

## 1. Why voice notes go over Bluetooth, not Wi-Fi Direct

Speech compresses very well. Recorded with the Opus codec at 16 kbit/s, mono, a voice note takes about 2 KB a second, so a 60 second note is about 120 KB. A photo is several hundred KB to a few MB.

Beacon's chat link already moves texts in pieces (D-100) of up to 509 bytes, one write per connection event. The test phones settle at a connection interval of 30 to 45 ms, which puts the ceiling near 11 to 17 KB a second. Writes wait for a response, and other traffic shares the link, so a realistic guess is 5 to 8 KB a second: a 60 second note in roughly 15 to 25 seconds, a 10 second note in 3 or 4. These figures are estimates, and the first task of the milestone is to measure them (section 7).

Sending over Bluetooth means a voice note goes whenever a text would. Wi-Fi Direct needs Wi-Fi on at both ends, a group to be hosted and joined, and one transfer at a time per phone (D-103), and it has been the least reliable part of the two-phone tests. Using it for voice notes would bring all of that along for files that don't need it.

## 2. What the person sees

- **Recording:** when the message box is empty, the send button becomes a microphone. Hold it to record; a timer and a red dot replace the text box. Let go to send. Slide left to cancel. A note under 1 second is discarded with a short hint ("Hold to record"), since that's almost always a mistaken tap.
- **Limit:** 60 seconds. At 50 seconds the timer turns amber; at 60 recording stops and the note is sent.
- **Permission:** the first press asks for the microphone, the same on demand way Add contact asks for the camera. If it's refused, a short line explains how to allow it in Settings, and the button keeps working as a hint.
- **The bubble:** a play/pause button, a progress bar and the note's length, with the same ticks as a text: a clock while sending, one tick once all of it has been written to the other phone, two ticks once the other phone confirms it has the whole note. Only one note plays at a time, and playback stops when the chat closes.
- **Receiving:** the bubble appears as soon as the first piece arrives, with "Receiving…", and becomes playable when the last piece is in and checked.
- **Out of range:** a note can be recorded with nobody connected. It waits on the clock and goes as soon as the chat connects, the same way a photo picked with no connection does (D-110). It doesn't go through the mesh (section 6).

## 3. Recording format (proposed D-113)

- **Android 10 and later** (both test phones): `MediaRecorder` with `OutputFormat.OGG` and `AudioEncoder.OPUS`, 16 kHz, mono, 16 kbit/s. Opus is built for speech at low rates.
- **Android 8 and 9** (minSdk 26): `OutputFormat.MPEG_4` with `AudioEncoder.AAC`, 16 kHz, mono, 24 kbit/s. Somewhat larger, still small.
- **Playback** uses `MediaPlayer`, which plays both formats on every supported version, so a note recorded on any phone plays on any other.
- The length shown in the bubble is read from the file with `MediaMetadataRetriever` when the bubble is first drawn, and kept in memory. Nothing new is stored in the database.

## 4. Sending in pieces (proposed D-114)

A voice note is a `Message` like a photo: the existing attachment columns hold its file name, type (`audio/ogg` or `audio/mp4`), size, SHA-256 hash and local path. A type starting with `audio/` is what makes it a voice note. **No database migration is needed**, which matters because the existing migrations have still never run on a real upgrade.

On the wire, two new frame types, both encrypted with the session key like every other frame:

- **Voice note start (0x09):** message id, type, total size, hash, and how many parts follow.
- **Voice note part (0x0A):** message id, part number, and up to 16 KB of the file.

Parts are 16 KB so each frame stays far below the 64 KB frame limit (`FrameReassembler.MAX_FRAME_BYTES`) and each D-100 chunk sequence stays short.

**Sender (`ChatConnection`):**
- The start frame goes first, then the parts. Each part is queued only when the previous one has been written, so a text typed during a long note goes out between two parts instead of waiting behind all of them.
- When the last part is written, the note is Sent (one tick).
- If the link ends part way, the note goes back to waiting. The next time the chat connects it's sent again from the start. Resuming from the last part would save a few seconds on a 60 second note, and isn't worth the extra state yet.
- Optionally, `requestConnectionPriority(CONNECTION_PRIORITY_HIGH)` while a note is going out shortens the connection interval and speeds it up. It costs battery, so whether to use it waits on the measurements.

**Receiver (`ChatGattServer`):**
- The start frame creates the row (Receiving) and opens `attachments/<id>.part`.
- Each part is appended in order. A part out of order, from another message, past the announced size, or for a note that never started, drops that note's partial file.
- After the last part, the hash is checked (as for photos, D-080). If it matches, the file is moved into place and the row becomes Received. Then the existing ack frame goes back with the message id, and the sender shows two ticks.
- A note sent again after a broken attempt starts over cleanly; a note already Received just gets its ack again.
- A start frame announcing more than 200 KB is refused, so a broken or hostile peer can't make a phone store a large file.

**Retries:** voice notes join the open chat's resend after it connects (D-101, D-102), oldest first, after the texts. The background retry coordinator keeps handling text only for now (D-086).

## 5. Privacy and storage

The audio is encrypted on the wire like everything else, and checked by hash on arrival. On the phone it's stored in Beacon's private storage, the same as photos today: Android keeps other apps out, but the file itself isn't encrypted the way the database is (Milestone 13). Encrypting attachment files at rest is a separate change that would cover photos and voice notes together, so it's listed as deferred.

## 6. Not in this milestone

- **Voice notes through the mesh:** envelopes are copied phone to phone and stored on each, up to 200 per phone (D-033). A 120 KB note would cost every phone in between real space, and slow every gossip round it's part of. Worth revisiting with a lower size cap or a separate limit for audio.
- **Resuming a broken transfer** from the last part received.
- **Playback speed, a waveform, and listened or unplayed markers.**
- **Encrypting attachment files at rest** (section 5).

## 7. Testing

**Measure first:** before the UI, a debug-only test sends a 120 KB dummy note between the two phones and logs how long it takes, with and without high connection priority. If it's much slower than section 1 estimates, the 60 second limit comes down.

**Unit tests (`.\gradlew testDebugUnitTest`):**
- Start and part frames survive encoding and decoding; a damaged or truncated frame is rejected.
- Splitting a file gives parts of at most 16 KB that join back to the same bytes, for sizes 0, 1, 16 KB, 16 KB plus 1 and 200 KB.
- The receiver's assembly: parts in order make the file; a missing, repeated or out of order part, the wrong hash, too many bytes, or an oversized start all drop it; a second start for the same id starts over.
- The open chat's resend list includes waiting voice notes after texts, and leaves out delivered ones and photos.
- The voice note test for a `Message` (an `audio/` type) is true only for voice notes.

**On two phones (S22 and LG G8):**
1. Record a 5 second note on each phone and send it. It plays on the other phone, and gets two ticks on the sender.
2. A 60 second note from the LG to the S22. Time it against the measurement.
3. Send a note and, while it's going, a text. The text arrives before the note finishes.
4. Turn Bluetooth off on the receiver half way through a note. The sender's note goes back to the clock, and after Bluetooth is back it goes again and plays.
5. Record a note with the other phone out of range. It goes when the chat connects.
6. Refuse the microphone permission, then allow it in Settings. Recording works without restarting Beacon.
7. Play one note, then start another: the first stops. Close the chat while playing: playback stops.

## 8. Decisions to record

- **D-113:** recording format (Opus on Android 10 and later, AAC before), 60 second limit, nothing new in the database.
- **D-114:** voice notes go over the Bluetooth chat link in 16 KB parts, not over Wi-Fi Direct, with the receiver checking the hash before it acks.
- **D-115:** voice notes stay out of the mesh for now.

## 9. Questions before starting

- Is 60 seconds the right limit, or should it wait for the measurement?
- Hold to record (release sends), or tap to start and tap to send? The plan uses hold, with slide to cancel.
- Should a note that has been waiting for a long time (say a day) still be sent when the chat next connects, or expire?
