package com.beacon.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

// Milestone 10: DiagnosticsScreen's message-count-by-status section. Room maps this
// directly from the query's own column names, `count` has to match the SQL alias exactly.
data class MessageStatusCount(val status: MessageStatus, val count: Int)

@Dao
interface MessageDao {

    @Insert
    suspend fun insert(message: Message)

    // Milestone 6: receiveIncoming's own insert, distinct from the one above. A relayed
    // message can now legitimately arrive twice (direct plus relay, or two relay paths),
    // where createOutgoing's fresh UUID never collides and a collision there would be a
    // real bug worth ABORT catching; here a duplicate id is expected mesh behavior, not one.
    // Returns the new rowId, or -1 if ignored as a duplicate (Room's documented convention
    // for a suspend @Insert with a Long return type and an IGNORE conflict strategy).
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoreDuplicate(message: Message): Long

    @Update
    suspend fun update(message: Message)

    @Query("SELECT * FROM message WHERE conversationId = :conversationId ORDER BY createdAt ASC")
    fun observeForConversation(conversationId: String): Flow<List<Message>>

    // D-090: the newest message of every conversation, for the chat list's preview line
    // (replacing D-028's name-and-time-only rows). Newest by rowid, the order rows were
    // inserted on this phone, rather than MAX(createdAt): exactly one row per
    // conversation even when two messages share a millisecond. A query, not a stored
    // preview column, so no migration.
    @Query("SELECT * FROM message WHERE rowid IN (SELECT MAX(rowid) FROM message GROUP BY conversationId)")
    fun observeLatestPerConversation(): Flow<List<Message>>

    @Query("SELECT * FROM message WHERE id = :messageId")
    suspend fun get(messageId: String): Message?

    // Milestone 6: which of these ids (from a peer's relay gossip inventory) this device
    // has already fully received or sent as a real Message, so gossip doesn't re-request
    // something already delivered through a different mesh path.
    @Query("SELECT id FROM message WHERE id IN (:ids)")
    suspend fun getExistingIds(ids: List<String>): List<String>

    // Milestone 10 (D-053): one-shot, not a Flow, DiagnosticsScreen re-reads it on demand
    // rather than staying subscribed to every message write in the whole app.
    @Query("SELECT status, COUNT(*) as count FROM message GROUP BY status")
    suspend fun getStatusCounts(): List<MessageStatusCount>

    // Milestone 4: explicitly SENDING/SENT, not "!= DELIVERED"; the earlier version of
    // this query also matched FAILED, the one status that must never be retried.
    @Query("SELECT * FROM message WHERE direction = :outgoing AND (status = :sending OR status = :sent)")
    suspend fun getUndelivered(
        outgoing: MessageDirection = MessageDirection.OUTGOING,
        sending: MessageStatus = MessageStatus.SENDING,
        sent: MessageStatus = MessageStatus.SENT
    ): List<Message>

    // The retry coordinator's query (docs/05 §5): scoped to one conversation, and gated
    // by nextRetryAt so a peer seen repeatedly doesn't trigger a resend on every sighting.
    // D-086: text messages only. The coordinator resends with sendMessage, which would
    // turn an unfinished attachment into an empty text message, and its ack would then
    // mark the attachment Delivered. Attachments are offered again by an open chat
    // instead (D-102, getFailedOutgoingAttachments below).
    @Query(
        """
        SELECT * FROM message
        WHERE conversationId = :conversationId
        AND direction = :outgoing
        AND (status = :sending OR status = :sent)
        AND (nextRetryAt IS NULL OR nextRetryAt <= :now)
        AND attachmentState IS NULL
        """
    )
    suspend fun getRetryableForConversation(
        conversationId: String,
        now: Long,
        outgoing: MessageDirection = MessageDirection.OUTGOING,
        sending: MessageStatus = MessageStatus.SENDING,
        sent: MessageStatus = MessageStatus.SENT
    ): List<Message>

    // D-086: incoming attachments still on their way (offered or mid-transfer). Run once at
    // startup, when nothing can actually be transferring, so every row here was cut off by
    // the app or phone stopping.
    @Query("SELECT * FROM message WHERE direction = :incoming AND (attachmentState = :offered OR attachmentState = :transferring)")
    suspend fun getIncomingAttachmentsInFlight(
        incoming: MessageDirection = MessageDirection.INCOMING,
        offered: AttachmentState = AttachmentState.OFFERED,
        transferring: AttachmentState = AttachmentState.TRANSFERRING
    ): List<Message>

    // D-086: outgoing attachments that never reached Delivered or Failed. Same startup-only use.
    @Query("SELECT * FROM message WHERE direction = :outgoing AND attachmentState IS NOT NULL AND (status = :sending OR status = :sent)")
    suspend fun getOutgoingAttachmentsInFlight(
        outgoing: MessageDirection = MessageDirection.OUTGOING,
        sending: MessageStatus = MessageStatus.SENDING,
        sent: MessageStatus = MessageStatus.SENT
    ): List<Message>

    // D-102: this conversation's own photos and files that failed to send, oldest first,
    // so an open chat can offer them again while the person is in range.
    @Query(
        """
        SELECT * FROM message
        WHERE conversationId = :conversationId
        AND direction = :outgoing
        AND status = :failed
        AND attachmentState IS NOT NULL
        ORDER BY createdAt ASC
        """
    )
    suspend fun getFailedOutgoingAttachments(
        conversationId: String,
        outgoing: MessageDirection = MessageDirection.OUTGOING,
        failed: MessageStatus = MessageStatus.FAILED
    ): List<Message>
}
