# Milestone 17: Voice Notes

_2026-12-30, planned; 2026-12-31, design and code written, not yet built or run on the phones_

Beacon sends text over Bluetooth and photos over Wi-Fi Direct. This milestone adds short voice notes: hold a button, speak, let go, and the note goes to the other phone. Decisions D-115 to D-117 record what was decided; section 9 has the answers to the questions this plan started with.

## 1. Why voice notes go over Bluetooth, not Wi-Fi Direct

Speech compresses very well. Recorded with the Opus codec at 16 kbit/s, mono, a voice note was expected to take about 2 KB a second, so a 60 second note about 120 KB. Measured, it's about 3.4 KB a second, about 205 KB for 60 seconds, because Android's Ogg writer adds its own overhead (section 7). A photo is several hundred KB to a few MB.

Beacon's chat link already moves texts in pieces (D-100) of up to 509 bytes, one write per connection event. The test phones settle at a connection interval of 30 to 45 ms, which puts the ceiling near 11 to 17 KB a second. Writes wait for a response, and other traffic shares the link, so a realistic guess is 5 to 8 KB a second: a 60 second note in roughly 15 to 25 seconds, a 10 second note in 3 or 4. These figures are estimates, and the first task of the milestone is to measure them (section 7).

Sending over Bluetooth means a voice note goes whenever a text would. Wi-Fi Direct needs Wi-Fi on at both ends, a group to be hosted and joined, and one transfer at a time per phone (D-103), and it has been the least reliable part of the two-phone tests. Using it for voice notes would bring all of that along for files that don't need it.

## 2. What the person sees

- **Recording:** when the message box is empty, the send button becomes a microphone. Hold it to record; a timer and a red dot replace the text box. Let go to send. Slide left to cancel. Slide up to lock: the recording carries on without holding, with a bin to throw it away and Send to send it. A note under 1 second is discarded with a short hint ("Hold to record, let go to send"), since that's almost always a mistaken tap. With TalkBack, a tap starts a locked recording and a second tap sends it. Leaving Beacon while recording drops a held note and sends a locked one.
- **Limit:** 60 seconds. At 50 seconds the timer turns amber; at 60 recording stops and the note is sent.
- **Permission:** the first press asks for the microphone, the same on demand way Add contact asks for the camera. If it's refused, a short line explains how to allow it in Settings, and the button keeps working as a hint.
- **The bubble:** a play/pause button, a progress bar and the note's length, with the same ticks as a text: a clock while sending, one tick once all of it has been written to the other phone, two ticks once the other phone confirms it has the whole note. Only one note plays at a time, and playback stops when the chat closes.
- **Receiving:** the bubble appears as soon as the first piece arrives, with "Receiving…", and becomes playable when the last piece is in and checked.
- **Out of range:** a note can be recorded with nobody connected. It waits on the clock and goes as soon as the chat connects, the same way a photo picked with no connection does (D-110), however long that takes. It doesn't go through the mesh (section 6).
- **Elsewhere:** the chat list and notifications say "Voice message".

## 3. Recording format (proposed D-115)

- **Android 10 and later** (both test phones): `MediaRecorder` with `OutputFormat.OGG` and `AudioEncoder.OPUS`, 16 kHz, mono, 16 kbit/s. Opus is built for speech at low rates.
- **Android 8 and 9** (minSdk 26): `OutputFormat.MPEG_4` with `AudioEncoder.AAC`, 16 kHz, mono, 24 kbit/s. Somewhat larger, still small.
- **Playback** uses `MediaPlayer`, which plays both formats on every supported version, so a note recorded on any phone plays on any other.
- The length shown in the bubble is read from the file with `MediaMetadataRetriever` when the bubble is first drawn, and kept in memory. Nothing new is stored in the database.

## 4. Sending in pieces (proposed D-116)

A voice note is a `Message` like a photo: the existing attachment columns hold its file name, type (`audio/ogg` or `audio/mp4`), size, SHA-256 hash and local path. An `audio/` type, a file name starting with `voice-note` and a size of at most 320 KB together make it a voice note (`VoiceNotes.isVoiceNote`), so a music file someone picks still goes over Wi-Fi Direct as a file. **No database migration is needed**, which matters because the existing migrations have still never run on a real upgrade.

On the wire, two new frame types, both encrypted with the session key like every other frame:

- **Voice note start (0x09):** message id, file name, type, total size, hash, and how many parts follow.
- **Voice note part (0x0A):** message id, part number, and up to 16 KB of the file.

Parts are 16 KB so each frame stays far below the 64 KB frame limit (`FrameReassembler.MAX_FRAME_BYTES`) and each D-100 chunk sequence stays short.

**Sender (`ChatConnection`):**
- The start frame goes first, then the parts. Each part is queued only when the previous one has been written, so a text typed during a long note goes out between two parts instead of waiting behind all of them.
- When the last part is written, the note is Sent (one tick).
- If the link ends part way, the note goes back to waiting. The next time the chat connects it's sent again from the start. Resuming from the last part would save a few seconds on a 60 second note, and isn't worth the extra state yet.
- `requestConnectionPriority(CONNECTION_PRIORITY_HIGH)` while a note is going out shortens the connection interval and speeds it up; it goes back to balanced afterwards, since it costs battery.
- Two ticks need the other phone's ack within 20 seconds of the last part; otherwise the note is Failed and sent again.
- Between parts it checks whether the note has been acked meanwhile (an earlier try did arrive, and the receiver acked again at the start), and stops if so.

**Receiver (`ChatGattServer`):**
- The start frame creates the row (Receiving).
- Each part is kept in memory, in order (`VoiceNoteAssembler`, at most 320 KB). This replaces the first plan of appending to `attachments/<id>.part` as parts arrive: simpler, and a broken note never leaves a file behind. A part out of order, from another message, past the announced size, or for a note that never started, drops that note's partial file.
- After the last part, the size and hash are checked (as for photos, D-080). If they match, the file is written to `attachments/<id>.part` and moved into place (D-102), and the row becomes Received. Then the existing ack frame goes back with the message id, and the sender shows two ticks.
- A note sent again after a broken attempt starts over cleanly; a note already Received gets its ack again as soon as its start frame arrives, and its parts are ignored.
- A link that ends part way leaves the note Failed on this phone until the sender sends it again.
- A start frame announcing more than 320 KB is refused, so a broken or hostile peer can't make a phone store a large file.

**Retries:** voice notes join the open chat's resend after it connects (D-101, D-102), after the texts and before photos and files, and they go even while Wi-Fi Direct is busy, since they don't use it (`AttachmentResendOrder`). The background retry coordinator keeps handling text only for now (D-086).

## 5. Privacy and storage

The audio is encrypted on the wire like everything else, and checked by hash on arrival. On the phone it's stored in Beacon's private storage, the same as photos today: Android keeps other apps out, but the file itself isn't encrypted the way the database is (Milestone 13). Encrypting attachment files at rest is a separate change that would cover photos and voice notes together, so it's listed as deferred.

## 6. Not in this milestone

- **Voice notes through the mesh:** envelopes are copied phone to phone and stored on each, up to 200 per phone (D-033). A 200 KB note would cost every phone in between real space, and slow every gossip round it's part of. Worth revisiting with a lower size cap or a separate limit for audio.
- **Resuming a broken transfer** from the last part received.
- **Playback speed, a waveform, and listened or unplayed markers.**
- **Encrypting attachment files at rest** (section 5).

## 7. Testing

**Measure on the first real sends:** instead of a separate debug test, every voice note sent logs its size, number of parts, time taken and KB/s to Diagnostics ("Voice note sent: …", under ChatConnection). The first two phone test reads it there, on either phone. If it's much slower than section 1 estimates, the 60 second limit comes down. Every send uses high connection priority, so a comparison without it would need a temporary change.

**First measurement (2026-12-31):** a short note, 8552 bytes in 1 part, took 1655 ms, about 5.2 KB a second. That includes the start frame and the switch to high connection priority, which weigh most on a short note, so a long note should do somewhat better. 

**60 second note (2026-12-31):** 204696 bytes in 13 parts, 15210 ms, about 13 KB a second, well above the estimate in section 1: with high connection priority the link carries much more than the short note suggested, since a short note is mostly fixed cost. But the file was far larger than expected, about 27 kbit/s instead of 16, because Android's Ogg writer puts each 20 ms Opus packet on its own page, about 11 kbit/s of headers. That came within 104 bytes of the 200 KB cap first set, and a note over the cap would have been thrown away when saved. The cap is now 320 KB (D-116), and the recorder's own size cap 312 KB. The 60 second limit stays: a full note arrives in about 15 seconds. On the 320 KB build a second 60 second note, 205984 bytes in 13 parts, took 18260 ms (about 11 KB a second), so a full note takes 15 to 20 seconds.

**Unit tests (`.\gradlew testDebugUnitTest`):**
- Start and part frames survive encoding and decoding; a damaged or truncated frame is rejected.
- Splitting a file gives parts of at most 16 KB that join back to the same bytes, for sizes 0, 1, 16 KB, 16 KB plus 1 and 320 KB.
- The receiver's assembly: parts in order make the file; a missing, repeated or out of order part, the wrong hash, too many bytes, or an oversized start all drop it; a second start for the same id starts over.
- The open chat's resend choice (`AttachmentResendOrder`) takes a waiting voice note before an older photo, takes voice notes while Wi-Fi Direct is busy but holds photos back, and skips one out of tries for the connection.
- The voice note test for a `Message` is true only for Beacon's own recordings: not for a picked audio file, a photo, an empty note or one over 320 KB.

**On two phones (S22 and LG G8):**
1. Record a 5 second note on each phone and send it. It plays on the other phone, and gets two ticks on the sender.
2. A 60 second note from the LG to the S22. Read the "Voice note sent" line in the LG's Diagnostics for the time and speed.
3. Send a note and, while it's going, a text. The text arrives before the note finishes.
4. Turn Bluetooth off on the receiver half way through a note. The sender's note goes back to the clock, and after Bluetooth is back it goes again and plays.
5. Record a note with the other phone out of range. It goes when the chat connects.
6. Refuse the microphone permission, then allow it in Settings. Recording works without restarting Beacon.
7. Play one note, then start another: the first stops. Close the chat while playing: playback stops.

## 8. Decisions to record

- **D-115:** recording format (Opus on Android 10 and later, AAC before), 60 second limit, nothing new in the database.
- **D-116:** voice notes go over the Bluetooth chat link in 16 KB parts, not over Wi-Fi Direct, with the receiver checking the hash before it acks.
- **D-117:** voice notes stay out of the mesh for now.

## 9. Questions before starting, and the answers

- **Is 60 seconds the right limit?** Yes, to start with; it comes down if the measurement says the link is too slow.
- **Hold to record, or tap to start and tap to send?** Hold to record, slide left to cancel, and slide up to lock for long notes.
- **Should a note that has waited a long time expire?** No; it goes whenever the chat next connects.

## 10. Added after: typing and recording indicators (D-118)

Once voice notes worked, the person can also see when the other is typing or recording, as in WhatsApp and Snapchat:

- **Under their name** in the chat, "typing…" or "recording audio…" in the accent color; **a bubble of theirs** at the bottom of the chat with three dots rising in turn (and a mic while recording); and **in the chat list**, in place of the preview line.
- **Over the live link only,** as a new one byte activity frame (0x0B). Never through the mesh: it would arrive long after it meant anything.
- **Few writes:** typing is sent when it starts and at most every 3 seconds while keys keep coming, then "stopped" after 5 seconds without a key or when the message is sent. Recording is sent every 3 seconds until it ends. The receiving phone drops an indicator after 6 seconds without news, and at once when the message or voice note arrives or the link ends.
- **A switch on the You tab,** "Show when you're typing", on by default. Off, you still see others.

**On two phones:**
1. Type on one phone with the chat open on both: "typing…" and the dots appear on the other within a second or so, and go about 5 seconds after you stop, or as soon as you send.
2. Hold the mic: "recording audio…" with the mic in the bubble. It goes when the note is sent or cancelled.
3. With the other phone on the Chats tab, the chat's row says "typing…".
4. Turn the switch off and type: nothing shows on the other phone.
5. Turn Bluetooth off on the typing phone mid word: the indicator goes within 6 seconds.

**Files:** `ble/PeerActivity.kt` (the frame's plaintext and `PeerActivityTracker`), `OutgoingActivity.kt`, `TypingSettings.kt`, the activity frame in `ChatFrame.kt`, `ChatConnection.sendActivity`, `ChatGattServer.handleActivity`, and the screens.

## 11. Files

- `voice/VoiceNotes.kt`: the limits and the voice note test.
- `voice/VoiceRecorder.kt`, `voice/VoiceNotePlayer.kt`: recording and playback.
- `ble/VoiceNoteFrames.kt`: the start and part layouts, splitting, and `VoiceNoteAssembler`.
- `ble/ChatFrame.kt`: frame types 0x09 and 0x0A.
- `ble/ChatConnection.kt`: sending. `ble/ChatGattServer.kt`: receiving.
- `AttachmentResendOrder.kt`: what the open chat sends next.
- `ChatScreen.kt`: the mic button, the recording bar and the voice note bubble.
- `ConversationsScreen.kt`, `MessageNotifier.kt`: "Voice message" in the chat list and notifications.
- `AndroidManifest.xml`: `RECORD_AUDIO`, and the microphone marked as not required.
