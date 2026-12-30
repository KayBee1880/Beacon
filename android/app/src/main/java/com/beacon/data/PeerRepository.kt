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
    suspend fun recordFromContactCard(peerId: String, displayName: String, encryptionPublicKey: String) {
        recordKnownWithoutMeeting(peerId, displayName, encryptionPublicKey)
    }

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
            peerDao.update(existing.copy(encryptionPublicKey = encryptionPublicKey))
        }
    }

    // D-075: a still-in-range peer seen again by advertisement only, with no new resolve:
    // only lastSeenAt moves. A no-op for a peer not on file, since only a full resolve
    // (recordSeen, below) may create a row.
    suspend fun markSeen(publicKey: String, seenAt: Long) {
        val existing = peerDao.get(publicKey) ?: return
        peerDao.update(existing.copy(lastSeenAt = seenAt))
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
        val existing = peerDao.get(publicKey)
        save(
            Peer(
                id = publicKey,
                displayName = displayName,
                firstSeenAt = existing?.firstSeenAt ?: seenAt,
                lastSeenAt = seenAt,
                encryptionPublicKey = encryptionPublicKey ?: existing?.encryptionPublicKey
            )
        )
    }

    // D-076: update in place if the peer exists, insert otherwise. Never REPLACE, whose
    // delete-then-insert cascades to the peer's conversation and messages, and never
    // Room's @Upsert, which can't recognise SQLCipher's conflict exception (see PeerDao).
    private suspend fun save(peer: Peer) {
        if (peerDao.update(peer) == 0) peerDao.insert(peer)
    }
}
