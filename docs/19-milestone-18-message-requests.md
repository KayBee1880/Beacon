# Milestone 18: Message Requests

_2026-12-31, design and code written; builds, and the upgrade kept every chat on both phones; long press menus in a chat and in Chats work, and a blocked contact's chat comes back after Unblock; the other request steps (section 5) not yet run_

Until now every message that reached a phone went straight into Chats, from whoever sent it. With contact cards (Milestone 16) and the mesh carrying messages to people far away, anyone who gets hold of your link, or is near you on a bus, could do that. This milestone adds message requests: the first message from someone you haven't accepted waits under Requests, and you choose Accept, Delete or Block. Decisions D-119 to D-122 record what was decided; section 7 has the answers to the questions this plan started with.

## 1. Who counts as a contact (D-119)

Each person on file now has a contact status: **not accepted** (the default), **accepted** or **blocked**.

- **Accepted** when you add their contact card, when you send them anything (a text, photo, file or voice note), or when you tap Accept on their request.
- **Being seen nearby,** or reaching you through the mesh, never makes someone a contact.
- **On the upgrade,** everyone you already have a conversation with becomes accepted, so no chat moves to Requests. Anyone only ever seen nearby starts as not accepted.
- **Blocked** only when you choose Block, from a request or from a long press on someone in their chat (D-122). Unblocking puts them back where they were: someone who was a contact is a contact again, and someone blocked from a request is not accepted, so their next message is a request. What they sent while blocked was thrown away and doesn't come back.

The status is a new column on the peer table (database version 7, `MIGRATION_6_7`). It's changed with single statements, never by writing back a whole row read earlier, because a phone nearby is seen again every few seconds and a sighting must not undo an Accept or Block made a moment before. For the same reason the sighting updates (`recordSeen`, `markSeen`) and the key fill in were changed to name only the columns they set.

## 2. What happens to what arrives (D-120)

One rule, `IncomingPolicy`, used for the Bluetooth link (both directions) and for the mesh:

| | Accepted | Not accepted | Blocked |
|---|---|---|---|
| Texts and voice notes | Chats | Requests | Acked, then thrown away |
| Photos, videos, files | Received | Declined until you accept | Declined |
| "typing…" and "recording audio…" | Shown | Not shown | Not shown |
| Around You and the Mesh map | Shown | Shown | Hidden |

- **Two ticks either way.** The sender's phone sees their message reached yours, as before. Beacon has no read receipts, so two ticks never mean it was read. Holding the ack back would have kept the sender's phone resending over Bluetooth and through the mesh for up to three days.
- **Blocked people get the ack too,** so their phone looks the same as for anyone else (they aren't told), and stops resending. A copy that comes back through the mesh is acked again; the sender drops its own copy at the first ack (D-095), so this is rare.
- **Photos are declined the same way as when busy** (D-103), so the sender can't tell which. After you accept, the sender's open chat offers the photo again (D-102); it arrives the next time their chat is open with you in range.
- **Relaying for others is unchanged.** A phone carries envelopes for other people whatever their status; it can't read them anyway.

## 3. What the person sees (D-121)

- **Chats tab:** while anyone is waiting, a "Message requests" row at the top of the list with up to three names and the unread count. Requests aren't in the chat list itself. The Chats tab's badge still counts their unread messages, so a new request isn't missed.
- **Requests screen:** each request with name, newest message and time, like a chat row.
- **A request's chat:** their messages, with a bar in place of the message box: "Ama isn't in your contacts", their Beacon ID, and three buttons.
  - **Accept:** they become a contact and the chat moves to Chats. The message box comes back.
  - **Delete:** asks first, then removes the conversation, its messages and any files on this phone. They stay on file as not accepted and can write again.
  - **Block:** asks first, then blocks them and deletes the conversation.
- **An empty chat with someone nearby** (you opened them from Around You and haven't written yet) still shows the message box. Writing makes them a contact.
- **Notifications:** a request says "Message request" and "Ama wants to message you", without the message text: a stranger's words don't go on the screen until you choose to open them.
- **Blocking someone you already talk to (D-122):** press and hold their avatar or name at the top of the chat, or their row in Chats or Requests. A menu offers Delete chat and Block, each asking first. Delete chat removes the conversation and its files, and they stay a contact. Block on a contact keeps the chat, hidden while they're blocked, and it comes back as it was when you unblock them; Block on a request deletes the stranger's messages. A tap does nothing; with TalkBack it's the "Chat options" action.
- **You tab:** a "Blocked people" row opens the list, each with their Beacon ID and Unblock.

## 4. Not in this milestone

- **Read receipts.** When they come (planned as Milestone 19, with a You tab switch), they're never sent to someone who isn't accepted, so opening a request can't tell a stranger you've seen it.

## 5. Testing

**Unit tests** (`.\gradlew testDebugUnitTest`):
- `IncomingPolicyTest`: the rule above for every status, and which chats are requests.
- `PeerRepositoryTest`: a card accepts; being seen nearby or through the mesh doesn't; a sighting keeps Accept, Block and first seen; sending accepts but never unblocks; unblocking makes them not accepted.
- `MessageRequestsTest`: writing a text or sending a photo accepts; receiving doesn't; deleting removes the messages, the files and any half downloaded copy.

**Database upgrade** (`.\gradlew connectedAndroidTest` with the S22 plugged in): `MigrationTest.migrate6To7MakesEveryoneWithAChatAContact`.

**On two phones.** Reinstalling Beacon on the LG gives it a new identity (and wipes its chats), so to the S22 it's a stranger:
1. Uninstall and reinstall Beacon on the LG, set it up, and write to the S22 from Around You. The S22 shows "Message requests" above its chats, and a notification without the text. The LG shows two ticks.
2. From the LG, send a photo. It's declined on the S22 (no transfer starts). On the S22, open the request: the bar shows, with no message box.
3. On the S22, tap Block and confirm. Write again from the LG: the LG keeps seeing two ticks, nothing appears on the S22, and the LG is gone from the S22's Around You and Mesh map.
4. On the S22's You tab, open Blocked people and Unblock. The LG's next message arrives as a request again.
5. On the S22, open the request and tap Delete. It's gone, and the LG's next message is a request again.
6. Through the mesh: turn Bluetooth off on the S22, write from the LG (it goes into the mesh), then turn Bluetooth back on near the LG. The message arrives in the request.
7. Tap Accept on the S22. The chat moves to Chats, the message box returns, and typing on the LG now shows "typing…" on the S22. With the LG's chat open, the photo goes again and arrives.
8. On the S22, press and hold the LG's name at the top of its chat: Delete chat and Block appear. Block it: the chat leaves Chats. Unblock it from the You tab: the chat is back with its old messages, and the LG's next message goes into it.
9. On the Chats tab, press and hold the LG's row: the same menu. Choose Delete chat: the chat goes, and the LG's next message starts a new one in Chats.

## 6. Decisions to record

- **D-119:** a contact status on each person, who becomes a contact and how, and the upgrade that keeps every existing chat.
- **D-120:** what arrives from someone, by their status: kept or thrown away, acked always, photos only from contacts.
- **D-121:** the Requests row and screen, the request bar with Accept, Delete and Block, the Blocked people list, and request notifications without the text.
- **D-122:** Delete chat and Block behind a long press on the person in their chat, and Unblock putting someone back where they were (two blocked states).

## 7. Questions before starting, and the answers

- **Whose first message is a request?** Anyone not accepted, including strangers nearby over Bluetooth, not only people reaching you through the mesh.
- **What does the sender see while it waits?** Two ticks, as for any delivered message.
- **What does declining do?** Two choices: Delete (they can write again) and Block (everything they send from then on is thrown away, undone from the You tab).

## 8. Files

- `data/ContactStatus.kt`: `ContactStatus` and `IncomingPolicy`.
- `data/Peer.kt`, `data/Converters.kt`, `data/DatabaseMigrations.kt` (`MIGRATION_6_7`), `data/BeaconDatabase.kt` (version 7).
- `data/PeerDao.kt`, `data/PeerRepository.kt`: the status, and sightings that leave it alone.
- `data/ConversationDao.kt`, `data/MessageDao.kt`, `data/MessageRepository.kt`: accepting on send, and `deleteConversation`.
- `ble/ChatGattServer.kt`, `ble/ChatConnection.kt`, `ble/RelayGossipSession.kt`: the rule applied to what arrives.
- `ConversationsScreen.kt`: the Requests row and `MessageRequestsScreen`. `ChatScreen.kt`: the request bar and its confirmations. `BlockedScreen.kt`, `ProfileScreen.kt`, `MeshScreen.kt`, `MainActivity.kt`, `MessageNotifier.kt`, `ui/BeaconIcons.kt` (Block), `strings.xml`.
