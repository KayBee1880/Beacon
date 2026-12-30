# Milestone 16: Contact Cards and Sending Through the Mesh

_2026-12-28_

Until now, Beacon could only start a chat with someone your phone had met over Bluetooth, and a message to someone out of range waited on your phone until they came back. The mesh from Milestones 6 and 12 was built and working, but almost nothing ever entered it. This milestone gives people a way to find each other without meeting (a contact card, shared as a QR code or a link) and makes messages go into the mesh as soon as the person is out of range.

## 1. How the mesh works, and what was missing

Every time two Beacon phones connect, they gossip: each lists the envelopes it holds, and each sends the other whatever it's missing (`RelayGossipCoordinator`, at most once every 5 minutes per peer). An envelope is a message locked to its final recipient's encryption key (ECDH with a one-time key from the sender, then HKDF and AES-GCM, docs/07 §2), so phones in between carry it without being able to read it. Envelopes live for at most 72 hours and 6 hops, and a phone holds at most 200 (D-033). When an envelope reaches its recipient, an ack travels back the same way (Milestone 12), and the sender's message turns to two ticks.

Three things kept this from carrying messages to people far away:

1. **The message box only worked with a live connection.** You couldn't write to anyone out of range.
2. **A message entered the mesh only after five failed direct attempts** (D-035), and those attempts only happen while the person is in range. A message to someone who never comes back never moved.
3. **You couldn't reply to someone known only through the mesh.** Their message carried their encryption key, checked against their identity, but it was dropped when they were saved.

And underneath all three: there was no way to know someone you hadn't met.

## 2. Contact cards (D-094)

A card is a link, and the QR code is that link:

```
beacon://contact?v=1&k=<identity key>&n=<name>&e=<encryption key>&s=<signature>
```

It carries public keys only. The identity key is who you are (it's your `Peer.id` on other phones). The encryption key is what anyone locks a message to you with. Neither lets anyone read anything, and the private halves never leave the phone.

The signature is made by the identity key over the version tag, both keys and the name. Someone passing the link along can't change the name or swap in their own encryption key (which would let them read your messages) without the signature failing. Reading a card rejects a bad signature, an unknown version, missing or repeated fields, a name over 64 characters, and your own card. `ContactCardCodec` does all of this in plain Kotlin, with signing passed in, so it's unit tested with real P-256 keys on the JVM.

**Where it lives:**
- **You → Share my contact:** your QR code, name and Beacon ID, with Share link (any app) and Copy link.
- **Chats → Add contact:** Scan QR code, or paste a link. A card that checks out shows a confirm card with the name and Beacon ID, and Add and message saves the person and opens the chat.
- **Sharing sends a picture too (D-098):** Share link sends the QR code as a picture with the link as its caption, since apps that carry files (Quick Share, Bluetooth) often drop plain text. On the other phone, Add contact → Choose a QR picture reads the code from that picture, since a phone can't scan its own screen.
- **Tapping a beacon://contact link** in another app opens Add contact with it filled in. Some apps don't make custom links tappable, which is why the shared text also says to paste it.

An added contact is "known, not met": `lastSeenAt` of 0, the same as someone known through the mesh, so they show as out of range until the two phones actually meet.

### The Beacon ID

While building this, it turned out the Beacon ID shown on the You tab and in Diagnostics was the same for everyone. It was the first 16 characters of the identity key in Base64, and every P-256 public key starts with the same 26-byte header. The ID is now a fingerprint: the first 80 bits of SHA-256 over the whole identity key, in Crockford Base32 (no I, L, O or U, so it reads aloud cleanly), as four groups of four, like `4EJ1 V2ED JKEK WDRH`. It comes from the identity key only, never the encryption key. The confirm card shows it, so two people can check they have the right card.

## 3. Sending through the mesh (D-095, D-096)

- **Out of range:** if the person's encryption key is on file, you can write to them. `MessageRepository.sendThroughMesh` saves the message and puts it straight into the mesh (one tick, SENT). The chat header says "Out of range · messages go through the mesh".
- **A direct send that fails:** the first failure also puts the message into the mesh, and direct retries carry on. This can't make two copies: an envelope is stored once per message id, and the recipient ignores a second arrival, so only one ack comes back.
- **Delivered:** the sender drops its own envelope for the message, so it stops passing it on.
- **Replying:** when a mesh message arrives, its sender's checked encryption key is saved with them, so you can write back straight away.
- **Attachments** still need the two phones connected, since Wi-Fi Direct is phone to phone.
- **Frames in pieces (D-100):** found on the first real mesh test, where a message stayed at one tick. A Bluetooth write or notification carries at most 512 bytes, and a mesh envelope is about 820 once encrypted, so no envelope had ever crossed a link (relay had only been tested on the JVM). Every frame now goes in pieces sized to the link's MTU, each marked first and last, and is put back together on the other side. A frame missing a piece is thrown away without spoiling the next. Both phones need this build.
- **Back in range (D-101):** when an open chat reconnects, it sends any unconfirmed messages directly, so a message in the mesh doesn't wait for gossip with the person right there. A phone that gets a mesh message offers its ack back on the same connection, so Delivered shows in the same meeting instead of the next one. A gossip try that never connected no longer starts the five minute wait.
- **Photo joins are retried (D-099):** on a two-phone test the LG's Wi-Fi Direct group was found but never answered the S22's join, so the photo failed. The sender now tries to join up to 3 times (20 s each, clearing the failed attempt and pausing 2 s between), and the receiver waits 90 s instead of 45 s so all three fit.
- **Failed photos go again (D-102):** while a chat is connected it offers its failed photos and files again, one at a time, up to 3 tries per connection and 20 s apart, and the count starts over each time the chat connects. A photo whose offer was never answered, or whose transfer was cut off by closing the chat, now shows Failed instead of staying on Sending or Sent. The receiver keeps its own row for a photo offered twice, downloads into a temporary file, and never loses a copy it already has.
- **One photo at a time (D-103):** a phone is in only one Wi-Fi Direct group at a time, and starting a transfer tears down whatever group is up, so two transfers at once (one each way, which the resends made likely) cut each other off. Each phone now runs one transfer at a time: a photo waits for the one in progress, an offer that arrives while busy is declined at once and sent again later, an offer with no answer in 45 s fails instead of staying on the clock, and resends wait a random extra few seconds so two phones don't keep colliding.
- **Replies can't get stuck (D-104):** after D-103 the LG stopped answering the S22 altogether: photo offers got no answer and texts stayed at one tick. Each piece the GATT server sends waits for Android to confirm it before the next goes (D-100), and one confirmation that never came held up everything behind it. If the confirmation hasn't come in 600 ms, the server now logs it and sends the next piece anyway.
- **Sharing that works in any app (D-105):** a `beacon://` link isn't tappable in most messaging apps, and when Share link sent the picture with the link as a caption, many apps delivered only the picture, leaving nothing to copy. Share link now sends plain text (instructions, then the link), Share QR picture sends the picture on its own, and Add contact finds the link inside a whole pasted message. Inside a Beacon chat, a long-press copies any message, and a contact link in a message is underlined and opens Add contact on top of the chat when tapped.

## 4. Scanner and dependencies (D-097)

`com.google.zxing:core` 3.5.3 draws the QR code, and `com.journeyapps:zxing-android-embedded` 4.3.0 provides the camera scanner screen. Both are Java, so they don't touch the pinned Kotlin compiler, and neither needs Google Play services or the internet. The camera permission is asked for only when you tap Scan, and a phone without a camera can still paste links.

## 5. Testing

**Unit tests (`.\gradlew testDebugUnitTest`):**
- `ContactCardTest`: a card survives a round trip (including names with symbols and emoji); a changed name, a swapped encryption key, or a card signed by another key fails; wrong version, missing or repeated fields, bad Base64, an empty or oversized name, other links, and your own card are rejected.; a link inside a whole pasted message is found (D-105), the chat marks just the link in a message, and text with no link is still refused.
- `PeerRepositoryTest`: a card adds a MESH_ONLY peer with their key; it never changes a peer you've met, except to fill in a missing key; a mesh message's key is saved, and an existing key is never replaced.
- `MessageRepositoryTest`: sending through the mesh with no key, or no identity, fails without an envelope; the first direct failure with no key keeps retrying directly; delivery removes the sender's own envelope and nothing else.
- `BeaconFormatTest`: the Beacon ID matches a known value, has the right shape, and differs for keys that share the standard header.
- `FrameChunksTest`: an envelope sized frame and every size from 0 to 100 bytes come back unchanged, no piece is bigger than the link allows, frames back to back stay separate, a frame missing a piece is dropped without spoiling the next, and an oversized frame is refused.
- `MessageRepositoryTest` (D-101): an open chat's resend list holds unconfirmed text whatever its backoff, and nothing else; a Delivered message is never turned back into Sent.
- `MessageRepositoryTest` (D-102): only this chat's failed attachments whose file is still on the phone are offered again, oldest first; a resend puts the photo back to Sending; a photo offered twice keeps the receiver's existing row, Received included.
- `WifiDirectTransferGate` test (D-103): one transfer holds the slot at a time, a second try of the same photo can't claim it, only the holder's release frees it, and releasing twice is harmless.

Building an envelope signs with the Android Keystore, so the path where a message actually enters the mesh runs only on a phone.

**On two phones (S22 and LG G8):**
1. Share the S22's contact as a QR code and scan it on the LG. The S22 appears in Chats as out of range.
2. Share the LG's link to the S22 through any app and paste it into Add contact.
3. Turn off the S22's Bluetooth and write from the LG. It shows one tick and "messages go through the mesh".
4. Turn the S22's Bluetooth back on near the LG. Within about a minute (the next time the LG sees the S22) the message arrives, and the LG shows two ticks in that same meeting. With the chat open on the LG it goes directly as soon as the chat reconnects.
5. Reply from the S22 while the LG is out of range, which checks that keys learned from the mesh work.
6. With the chat open, send a photo with the phones far enough apart that it fails, then bring them close. Within about half a minute the photo shows the clock again and then two ticks, and it opens on the other phone.
7. With the chat open on both phones, send a photo from each at about the same time. Both arrive within about a minute, one after the other, and neither stays on the clock.

A true relay through a third phone (A to B to C) still needs a third device.

## 6. Deferred

- **Friend requests:** a new contact's first message would wait for you to accept. Builds on the card, which stays as it is.
- **Searchable names with ID tags** (like @kojo·4EJ1V2): the tag must come from the identity key.
