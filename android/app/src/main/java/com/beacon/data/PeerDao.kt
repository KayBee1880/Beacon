package com.beacon.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * D-076: saving a peer is update-then-insert, done by PeerRepository.save, never a
 * single "upsert" annotation:
 * - not @Insert(onConflict = REPLACE): SQLite carries REPLACE out as delete-then-insert,
 *   and the delete fires Conversation's ON DELETE CASCADE, wiping the peer's conversation
 *   and every message in it each time the peer is seen again;
 * - not Room's @Upsert either: it decides "row already exists" by catching
 *   android.database.sqlite.SQLiteConstraintException, but SQLCipher throws its own
 *   net.sqlcipher.database.SQLiteConstraintException, so the conflict escapes as a crash
 *   (caught by BeaconDatabaseTest on its first run, 2026-12-28).
 */
@Dao
interface PeerDao {

    /** Rows changed: 1 if the peer existed and was updated in place, 0 if it didn't exist. */
    @Update
    suspend fun update(peer: Peer): Int

    // IGNORE, not ABORT: if another save inserted the same peer between our update and
    // this insert, that row stands and this one is skipped instead of throwing.
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(peer: Peer)

    @Query("SELECT * FROM peer ORDER BY lastSeenAt DESC")
    fun observeAll(): Flow<List<Peer>>

    @Query("SELECT * FROM peer WHERE id = :peerId")
    suspend fun get(peerId: String): Peer?

    // D-119: a resolve of someone already on file. A null key leaves the one on file
    // (D-030); firstSeenAt and contactStatus aren't touched. Rows changed: 0 if not on file.
    @Query(
        """
        UPDATE peer SET displayName = :displayName, lastSeenAt = :seenAt,
        encryptionPublicKey = COALESCE(:encryptionPublicKey, encryptionPublicKey)
        WHERE id = :peerId
        """
    )
    suspend fun updateSeen(peerId: String, displayName: String, seenAt: Long, encryptionPublicKey: String?): Int

    // D-075/D-119: an advertisement-only sighting; nothing else on the row moves.
    @Query("UPDATE peer SET lastSeenAt = :seenAt WHERE id = :peerId")
    suspend fun setLastSeen(peerId: String, seenAt: Long)

    // D-096/D-119: a key learned through the mesh or a card, kept only if none is on file.
    @Query("UPDATE peer SET encryptionPublicKey = :encryptionPublicKey WHERE id = :peerId AND encryptionPublicKey IS NULL")
    suspend fun setEncryptionPublicKeyIfMissing(peerId: String, encryptionPublicKey: String)

    // D-119: the status alone, as one statement, so it can't undo a save that happened
    // between a read and a write of the whole row (the same lesson as D-107).
    @Query("UPDATE peer SET contactStatus = :status WHERE id = :peerId")
    suspend fun setContactStatus(peerId: String, status: ContactStatus)

    // D-122: Block remembers whether they were a contact, in the same statement.
    @Query(
        """
        UPDATE peer SET contactStatus = CASE
            WHEN contactStatus = :accepted OR contactStatus = :blockedContact THEN :blockedContact
            ELSE :blocked END
        WHERE id = :peerId
        """
    )
    suspend fun block(
        peerId: String,
        accepted: ContactStatus = ContactStatus.ACCEPTED,
        blocked: ContactStatus = ContactStatus.BLOCKED,
        blockedContact: ContactStatus = ContactStatus.BLOCKED_CONTACT
    )

    // D-122: Unblock puts them back where they were; anyone not blocked is left alone.
    @Query(
        """
        UPDATE peer SET contactStatus = CASE
            WHEN contactStatus = :blockedContact THEN :accepted
            WHEN contactStatus = :blocked THEN :notAccepted
            ELSE contactStatus END
        WHERE id = :peerId
        """
    )
    suspend fun unblock(
        peerId: String,
        accepted: ContactStatus = ContactStatus.ACCEPTED,
        notAccepted: ContactStatus = ContactStatus.NOT_ACCEPTED,
        blocked: ContactStatus = ContactStatus.BLOCKED,
        blockedContact: ContactStatus = ContactStatus.BLOCKED_CONTACT
    )

    // D-119: sending someone anything makes them a contact, unless they're blocked.
    @Query("UPDATE peer SET contactStatus = :accepted WHERE id = :peerId AND contactStatus = :notAccepted")
    suspend fun acceptIfNotAccepted(
        peerId: String,
        accepted: ContactStatus = ContactStatus.ACCEPTED,
        notAccepted: ContactStatus = ContactStatus.NOT_ACCEPTED
    )
}
