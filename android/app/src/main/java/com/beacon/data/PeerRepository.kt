package com.beacon.data

import kotlinx.coroutines.flow.Flow

class PeerRepository(private val peerDao: PeerDao) {

    fun observeAll(): Flow<List<Peer>> = peerDao.observeAll()

    // Milestone 6: MessageRepository's relay fallback (D-035) needs a one-shot read of a
    // specific peer's encryptionPublicKey, not an ongoing subscription.
    suspend fun get(peerId: String): Peer? = peerDao.get(peerId)

    // A relay-delivered message (docs/07 §6) can come from someone this device has never
    // directly discovered; without a Peer row at all, creating a Conversation for them
    // would violate its foreign key to Peer. firstSeenAt/lastSeenAt of 0 deliberately
    // never satisfies the nearby grace-period check (docs/03 §6): being known through the
    // mesh must never make someone show up as physically nearby.
    //
    // D-096: encryptionPublicKey is the origin's key carried in the envelope (D-059),
    // already verified against peerId by the caller. Before this it was dropped, so
    // someone known only through the mesh could never be written back to until met in
    // person. A peer already on file keeps everything it has, and only gains a key it was
    // missing; recordSeen's own save is what keeps a genuinely live row current.
    suspend fun recordKnownFromRelay(peerId: String, displayName: String, encryptionPublicKey: String? = null) {
        recordKnownWithoutMeeting(peerId, displayName, encryptionPublicKey)
    }

    // D-094: a contact added from a card (QR code or link), already signature-checked by
    // ContactCardCodec. Same row shape as a relay-known peer: known, never met, so it
    // reads as MESH_ONLY until the two phones actually meet over Bluetooth.
    // D-119: adding someone's card is the plainest way of saying they're a contact, so it
    // also makes them one, a blocked person included (adding them again is a choice).
    suspend fun recordFromContactCard(peerId: String, displayName: String, encryptionPublicKey: String) {
        recordKnownWithoutMeeting(peerId, displayName, encryptionPublicKey)
        peerDao.setContactStatus(peerId, ContactStatus.ACCEPTED)
    }

    // D-119: null for someone not on file, which IncomingPolicy treats as not accepted.
    suspend fun contactStatus(peerId: String): ContactStatus? = peerDao.get(peerId)?.contactStatus

    // D-121: the request's Accept button.
    suspend fun accept(peerId: String) = peerDao.setContactStatus(peerId, ContactStatus.ACCEPTED)

    // D-121: Block. Their conversation is deleted by the caller (MessageRepository.deleteConversation).
    // D-122: BLOCKED_CONTACT for someone who was a contact, BLOCKED otherwise.
    suspend fun block(peerId: String) = peerDao.block(peerId)

    // D-122: back where they were: a former contact is a contact again and their messages
    // go to Chats; someone blocked from a request is not accepted, so their next message is
    // a request. What they sent while blocked was thrown away (D-120) and doesn't come back.
    suspend fun unblock(peerId: String) = peerDao.unblock(peerId)

    // D-119: this phone is sending them something, so they're a contact now. A blocked
    // person stays blocked; the screens never offer to write to one.
    suspend fun acceptOnSend(peerId: String) = peerDao.acceptIfNotAccepted(peerId)

    private suspend fun recordKnownWithoutMeeting(peerId: String, displayName: String, encryptionPublicKey: String?) {
        val existing = peerDao.get(peerId)
        if (existing == null) {
            // insert's IGNORE also covers a direct resolve saving this peer in between.
            peerDao.insert(
                Peer(
                    id = peerId,
                    displayName = displayName,
                    firstSeenAt = 0L,
                    lastSeenAt = 0L,
                    encryptionPublicKey = encryptionPublicKey
                )
            )
            return
        }
        if (existing.encryptionPublicKey == null && encryptionPublicKey != null) {
            peerDao.setEncryptionPublicKeyIfMissing(peerId, encryptionPublicKey)
        }
    }

    // D-075: a still-in-range peer seen again by advertisement only, with no new resolve:
    // only lastSeenAt moves. A no-op for a peer not on file, since only a full resolve
    // (recordSeen, below) may create a row.
    // D-119: one statement, like the others here, so a sighting can't write back a stale
    // copy of the row over an Accept or Block made a moment before.
    suspend fun markSeen(publicKey: String, seenAt: Long) {
        peerDao.setLastSeen(publicKey, seenAt)
    }

    // encryptionPublicKey is already verified by the time this is called (D-030,
    // BleCentralRole.verifyEncryptionPublicKey); a resolve without a usable key (peer not
    // yet on Milestone 6 code, or a failed verification) passes null, which must not
    // overwrite a key already on file from an earlier, successful resolve.
    suspend fun recordSeen(
        publicKey: String,
        displayName: String,
        seenAt: Long,
        encryptionPublicKey: String? = null
    ) {
        // D-076: update in place if the peer exists, insert otherwise. Never REPLACE, whose
        // delete-then-insert cascades to the peer's conversation and messages, and never
        // Room's @Upsert, which can't recognise SQLCipher's conflict exception (see PeerDao).
        // D-119: the update names only the columns a sighting sets, in one statement, so
        // firstSeenAt and contactStatus stay as they are; resolves come every few seconds
        // while someone is nearby, and writing back a whole row read a moment earlier
        // could undo an Accept or Block made in between.
        if (peerDao.updateSeen(publicKey, displayName, seenAt, encryptionPublicKey) > 0) return
        peerDao.insert(
            Peer(
                id = publicKey,
                displayName = displayName,
                firstSeenAt = seenAt,
                lastSeenAt = seenAt,
                encryptionPublicKey = encryptionPublicKey
            )
        )
    }
}
