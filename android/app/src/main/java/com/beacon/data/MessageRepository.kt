package com.beacon.data

import com.beacon.crypto.ChatMessagePlaintext
import com.beacon.crypto.CryptoService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class MessageRepository(
    private val messageDao: MessageDao,
    private val conversationDao: ConversationDao,
    private val peerRepository: PeerRepository,
    private val relayEnvelopeRepository: RelayEnvelopeRepository,
    private val identityRepository: IdentityRepository
) {
    private val cryptoService = CryptoService()

    // D-111: every newly arrived incoming message, text or attachment offer, wherever it
    // came from (a direct link either way, or the mesh). Duplicates aren't emitted, since
    // they return before this. MessageNotifier collects it. A buffer, not suspension: a
    // slow notifier must never hold up receiving; with nobody collecting, emits are dropped.
    private val _incoming = MutableSharedFlow<Message>(extraBufferCapacity = 64)
    val incoming: SharedFlow<Message> = _incoming

    // D-113: each incoming attachment whose bytes have just arrived and checked out,
    // for GallerySaver. Same buffering as incoming.
    private val _attachmentsReceived = MutableSharedFlow<Message>(extraBufferCapacity = 64)
    val attachmentsReceived: SharedFlow<Message> = _attachmentsReceived

    // D-111: unread incoming messages per conversation id; conversations with none are absent.
    fun observeUnreadCounts(): Flow<Map<String, Int>> =
        messageDao.observeUnreadCounts().map { counts -> counts.associate { it.conversationId to it.count } }

    suspend fun getUnreadCount(conversationId: String): Int = messageDao.getUnreadCount(conversationId)

    fun observeForConversation(conversationId: String): Flow<List<Message>> =
        messageDao.observeForConversation(conversationId)

    // D-090: keyed by conversationId, for the chat list's preview line.
    fun observeLatestByConversation(): Flow<Map<String, Message>> =
        messageDao.observeLatestPerConversation().map { latest -> latest.associateBy { it.conversationId } }

    suspend fun getById(messageId: String): Message? = messageDao.get(messageId)

    // The row is inserted before any GATT write is attempted (docs/04 §8's SENDING
    // state); the id is generated here, client-side, so the same id travels with the
    // encrypted message and comes back on the ack (Journey 3's duplicate-detection id).
    suspend fun createOutgoing(conversationId: String, content: String): Message {
        val message = Message(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            direction = MessageDirection.OUTGOING,
            content = content,
            status = MessageStatus.SENDING,
            createdAt = System.currentTimeMillis()
        )
        messageDao.insert(message)
        conversationDao.touch(conversationId, message.createdAt)
        acceptRecipient(conversationId)
        return message
    }

    // D-119: writing to someone makes them a contact, so their replies land in Chats, not
    // Requests. Text, photos, files and voice notes all come through createOutgoing or
    // createOutgoingAttachment; resends don't, and don't need to.
    private suspend fun acceptRecipient(conversationId: String) {
        conversationDao.get(conversationId)?.let { peerRepository.acceptOnSend(it.peerId) }
    }

    // D-121: Delete or Block on a request. Files first (each attachment, and any half
    // downloaded copy beside it), then the conversation, whose messages go with it.
    suspend fun deleteConversation(conversationId: String) {
        val paths = messageDao.getAttachmentPaths(conversationId)
        withContext(Dispatchers.IO) {
            paths.forEach { path ->
                File(path).delete()
                File(partialAttachmentPath(path)).delete()
            }
        }
        conversationDao.delete(conversationId)
    }

    // messageId here is the sender's original client-generated id, decrypted off the
    // wire, never a fresh one, so both devices' databases agree on which message this
    // is, which is what makes the ack path (and future retry dedup) actually work.
    //
    // Milestone 12 (D-061): returns null when messageId already existed, a duplicate
    // delivery (direct plus relay, or two relay paths for the same message), rather than
    // the Message unconditionally. RelayGossipSession.deliverToSelf uses this to only ack
    // a genuinely new delivery, not one already acked by an earlier arrival. The three
    // pre-existing callers never used the return value, so this is behavior-preserving
    // for them.
    suspend fun receiveIncoming(conversationId: String, messageId: String, content: String): Message? {
        val now = System.currentTimeMillis()
        val message = Message(
            id = messageId,
            conversationId = conversationId,
            direction = MessageDirection.INCOMING,
            content = content,
            status = MessageStatus.DELIVERED,
            createdAt = now,
            deliveredAt = now
        )
        // A duplicate delivery must not re-touch the conversation's lastMessageAt to
        // "now": that would bump a conversation to the top of the list for a message it
        // already had.
        if (messageDao.insertIgnoreDuplicate(message) == -1L) return null
        conversationDao.touch(conversationId, now)
        _incoming.tryEmit(message)
        return message
    }

    suspend fun getExistingIds(ids: List<String>): List<String> = messageDao.getExistingIds(ids)

    suspend fun getStatusCounts(): List<MessageStatusCount> = messageDao.getStatusCounts()

    // Milestone 7 (D-037): content is blank, there's no caption feature this milestone,
    // the file itself is the message. attachmentState starts LOCAL, a sender's own copy
    // already exists in full, unlike the receiver's, which starts OFFERED (below).
    // messageId is caller-supplied, not generated here, unlike createOutgoing: ChatScreen
    // has to name the copied-in local file *before* this row exists, and needs that same
    // id to be the one that ends up on the wire in the offer, so it generates the id first.
    suspend fun createOutgoingAttachment(
        messageId: String,
        conversationId: String,
        fileName: String,
        mimeType: String,
        sizeBytes: Long,
        contentHash: ByteArray,
        localPath: String
    ): Message {
        val message = Message(
            id = messageId,
            conversationId = conversationId,
            direction = MessageDirection.OUTGOING,
            content = "",
            status = MessageStatus.SENDING,
            createdAt = System.currentTimeMillis(),
            attachmentFileName = fileName,
            attachmentMimeType = mimeType,
            attachmentSizeBytes = sizeBytes,
            attachmentContentHash = contentHash,
            attachmentLocalPath = localPath,
            attachmentState = AttachmentState.LOCAL
        )
        messageDao.insert(message)
        conversationDao.touch(conversationId, message.createdAt)
        acceptRecipient(conversationId)
        return message
    }

    // status = DELIVERED immediately, the same convention receiveIncoming already
    // established for text: the message construct (here, its metadata) has arrived the
    // moment this runs. localPath already points to where ChatGattServer.handleAttachmentOffer
    // will write the file, even though it doesn't exist there yet, attachmentState = OFFERED
    // is what actually reflects that the bytes haven't arrived.
    suspend fun receiveIncomingAttachmentOffer(
        conversationId: String,
        messageId: String,
        fileName: String,
        mimeType: String,
        sizeBytes: Long,
        contentHash: ByteArray,
        localPath: String
    ): Message {
        val now = System.currentTimeMillis()
        val message = Message(
            id = messageId,
            conversationId = conversationId,
            direction = MessageDirection.INCOMING,
            content = "",
            status = MessageStatus.DELIVERED,
            createdAt = now,
            deliveredAt = now,
            attachmentFileName = fileName,
            attachmentMimeType = mimeType,
            attachmentSizeBytes = sizeBytes,
            attachmentContentHash = contentHash,
            attachmentLocalPath = localPath,
            attachmentState = AttachmentState.OFFERED
        )
        if (messageDao.insertIgnoreDuplicate(message) != -1L) {
            conversationDao.touch(conversationId, now)
            _incoming.tryEmit(message)
            return message
        }
        // D-102: the same photo offered again (the sender resends one that failed). Keep
        // the row this phone already has, so it stays where it was in the thread and, if
        // the file did arrive last time, still says so.
        return messageDao.get(messageId) ?: message
    }

    // D-102: this conversation's own attachments that failed to send and can still be
    // offered again, which needs the sender's copy of the file to still be on this phone.
    // D-110: also those still waiting for their first try (picked with no connection).
    suspend fun getUnsentOutgoingAttachments(conversationId: String): List<Message> =
        messageDao.getUnsentOutgoingAttachments(conversationId).filter { message ->
            message.attachmentLocalPath?.let { File(it).isFile } == true
        }

    // D-102: back to Sending before the offer goes out again, so the bubble shows the
    // clock instead of Failed while it tries. D-110: one statement that leaves a
    // Delivered row alone, since the copy passed in may be older than the row (D-107).
    suspend fun prepareAttachmentResend(message: Message): Message {
        messageDao.setStatusUnlessDelivered(message.id, MessageStatus.SENDING)
        return messageDao.get(message.id) ?: message.copy(status = MessageStatus.SENDING)
    }

    suspend fun markAttachmentState(message: Message, state: AttachmentState): Message {
        val updated = message.copy(attachmentState = state)
        messageDao.update(updated)
        // D-113: a photo or file that has just finished arriving, once. A second offer of
        // one already received (D-102) passes a message already RECEIVED, so it's skipped.
        if (state == AttachmentState.RECEIVED &&
            message.attachmentState != AttachmentState.RECEIVED &&
            message.direction == MessageDirection.INCOMING
        ) {
            _attachmentsReceived.tryEmit(updated)
        }
        return updated
    }

    suspend fun markSent(message: Message): Message {
        // D-101: a write's completion and the peer's ack are handled in separate
        // coroutines, and a message can be resent while its ack is on the way, so the ack
        // can win. Never turn a Delivered message back into one tick. D-107: checked in the
        // UPDATE itself; a read first and a write after left a gap the ack could land in.
        messageDao.setStatusUnlessDelivered(message.id, MessageStatus.SENT)
        return messageDao.get(message.id) ?: message.copy(status = MessageStatus.SENT)
    }

    suspend fun markDelivered(message: Message): Message {
        val deliveredAt = System.currentTimeMillis()
        messageDao.setDelivered(message.id, deliveredAt)
        // D-095: an outgoing message can be in the mesh and sent directly at the same time.
        // Once it's confirmed, this phone stops offering its own copy to others (the
        // envelope shares the message's id). Copies already handed on expire by D-033.
        if (message.direction == MessageDirection.OUTGOING) relayEnvelopeRepository.remove(message.id)
        return messageDao.get(message.id) ?: message.copy(status = MessageStatus.DELIVERED, deliveredAt = deliveredAt)
    }

    // D-107: a message the other phone already confirmed stays Delivered, even when a
    // late failure for an earlier attempt (a resend whose link dropped) comes in after.
    suspend fun markFailed(message: Message): Message {
        messageDao.setStatusUnlessDelivered(message.id, MessageStatus.FAILED)
        return messageDao.get(message.id) ?: message.copy(status = MessageStatus.FAILED)
    }

    // D-086: at startup, nothing can be mid-transfer, so any attachment still marked as on
    // its way was cut off when the app or phone stopped, and would otherwise say
    // "Receiving…" or "Sent" forever. Incoming ones become FAILED and lose their partial
    // file; outgoing ones become FAILED (the sender's own copy stays). Returns how many
    // rows it changed.
    suspend fun failInterruptedAttachments(): Int {
        val incoming = messageDao.getIncomingAttachmentsInFlight()
        incoming.forEach { message ->
            message.attachmentLocalPath?.let {
                File(it).delete()
                File(partialAttachmentPath(it)).delete()
            }
            messageDao.update(message.copy(attachmentState = AttachmentState.FAILED))
        }
        val outgoing = messageDao.getOutgoingAttachmentsInFlight()
        outgoing.forEach { message -> messageDao.update(message.copy(status = MessageStatus.FAILED)) }
        return incoming.size + outgoing.size
    }

    suspend fun getRetryableForConversation(conversationId: String): List<Message> =
        messageDao.getRetryableForConversation(conversationId, System.currentTimeMillis())

    // D-101: every text message to this conversation not yet confirmed (SENDING or SENT,
    // including ones that went into the mesh), whatever its backoff says. For an open chat
    // that has just connected to the person: the link is there now, so waiting out a
    // backoff would only delay them.
    suspend fun getUndeliveredTextForConversation(conversationId: String): List<Message> =
        messageDao.getRetryableForConversation(conversationId, Long.MAX_VALUE)

    // D-025: the one place a send failure is actually handled now, whether the failing
    // attempt was the user's original send or a later background retry (docs/05 §8).
    // Schedules the next attempt with exponential backoff (D-022), or gives up and calls
    // markFailed once the retry budget (provisional, see docs/05 §1) is exhausted.
    //
    // D-095: the first failure also puts the message into the mesh, when the peer's
    // encryption key is on file. Before this the mesh was only tried once all five
    // direct retries had failed, and those retries only run when that same peer is seen
    // again (MessageRetryCoordinator), so someone who had gone away never got it. Direct
    // retries carry on alongside: whichever path arrives first delivers it, the receiver
    // ignores the second copy by id (insertIgnoreDuplicate), so only one ack comes back.
    suspend fun scheduleRetry(message: Message): Message {
        // D-107: a failed resend of a message the other phone has since confirmed;
        // nothing left to retry, and no mesh copy to make.
        messageDao.get(message.id)?.let { if (it.status == MessageStatus.DELIVERED) return it }
        val newRetryCount = message.retryCount + 1
        if (newRetryCount > MAX_RETRY_COUNT) {
            return enterMesh(message) ?: markFailed(message)
        }
        val current = if (message.retryCount == 0) enterMesh(message) ?: message else message
        val nextRetryAt = System.currentTimeMillis() + backoffDelayMillis(newRetryCount)
        // D-107: only the schedule; writing back the whole copy could undo an ack that
        // arrived since `message` was read.
        messageDao.setRetrySchedule(message.id, newRetryCount, nextRetryAt)
        return messageDao.get(message.id) ?: current.copy(retryCount = newRetryCount, nextRetryAt = nextRetryAt)
    }

    // D-095: a message written while the other person isn't connected goes straight into
    // the mesh (docs/07), carried phone to phone until it reaches them; it still also goes
    // direct if they come into range, since MessageRetryCoordinator picks up SENT messages
    // too. FAILED only when there's no encryption key to lock it to.
    suspend fun sendThroughMesh(conversationId: String, content: String): Message {
        val message = createOutgoing(conversationId, content)
        return enterMesh(message) ?: markFailed(message)
    }

    // True when a message to this conversation's peer could go through the mesh: their
    // encryption key is on file (met in person, added from a contact card, or learned
    // from a message they sent through the mesh, D-094/D-096).
    suspend fun canSendThroughMesh(conversationId: String): Boolean {
        val conversation = conversationDao.get(conversationId) ?: return false
        return peerRepository.get(conversation.peerId)?.encryptionPublicKey != null
    }

    // D-035/D-095: wraps the message in a relay envelope end-to-end encrypted to the
    // peer's long-term key, stores it for gossip, and marks the message SENT (left this
    // phone; DELIVERED comes with the ack, D-060). Null, with nothing changed, when the
    // peer's encryption key isn't on file. The envelope uses the message's own id, so
    // calling this twice for one message stores it once (D-032's INSERT OR IGNORE).
    private suspend fun enterMesh(message: Message): Message? {
        val conversation = conversationDao.get(message.conversationId) ?: return null
        val recipientEncryptionPublicKey = peerRepository.get(conversation.peerId)?.encryptionPublicKey ?: return null
        val identity = identityRepository.get() ?: return null

        relayEnvelopeRepository.store(buildRelayEnvelope(identity, conversation.peerId, recipientEncryptionPublicKey, message))
        return markSent(message)
    }

    private fun buildRelayEnvelope(
        identity: Identity,
        finalRecipientId: String,
        recipientEncryptionPublicKeyBase64: String,
        message: Message
    ): RelayEnvelope {
        val ephemeralKeyPair = cryptoService.generateEphemeralKeyPair()
        val recipientEncryptionPublicKey = cryptoService.decodeEncryptionPublicKey(recipientEncryptionPublicKeyBase64)
        val envelopeKey = cryptoService.deriveEnvelopeKey(ephemeralKeyPair.private, recipientEncryptionPublicKey)
        val ciphertext = cryptoService.encrypt(envelopeKey, ChatMessagePlaintext.encodeMessage(message.id, message.content))
        val signature = cryptoService.signEphemeralPublicKey(identity.keystoreAlias, ephemeralKeyPair.public)

        return RelayEnvelope(
            messageId = message.id,
            originSenderId = identity.publicKey,
            originDisplayName = identity.displayName,
            finalRecipientId = finalRecipientId,
            senderEphemeralPublicKey = ephemeralKeyPair.public.encoded,
            senderEphemeralPublicKeySignature = signature,
            // Milestone 12 (D-059): carried so the eventual recipient, who may never have
            // discovered this device directly, can still build a return-path ack.
            originEncryptionPublicKey = identity.encryptionPublicKey,
            originEncryptionPublicKeySignature = identity.encryptionPublicKeySignature,
            ciphertext = ciphertext,
            kind = RelayEnvelopeKind.MESSAGE,
            ackedMessageId = null,
            hopCount = 0,
            createdAt = message.createdAt,
            receivedAt = System.currentTimeMillis()
        )
    }

    // Milestone 11 (D-058): internal rather than private specifically so a unit test can
    // exercise the MAX_RETRY_DELAY_MS cap directly. That cap is unreachable through the
    // public scheduleRetry API today, MAX_RETRY_COUNT (5) means retryCount never climbs
    // high enough for the exponential term to actually hit it, see MessageRepositoryTest's
    // own comment on why testing it any other way would be vacuous.
    internal fun backoffDelayMillis(retryCount: Int): Long {
        val exponential = BASE_RETRY_DELAY_MS * (1L shl (retryCount - 1))
        return minOf(exponential, MAX_RETRY_DELAY_MS)
    }

    private companion object {
        // Provisional starting guesses (docs/05 §1), expected to change once real
        // device testing shows actual reconnection timing, not validated numbers.
        const val MAX_RETRY_COUNT = 5
        const val BASE_RETRY_DELAY_MS = 5_000L
        const val MAX_RETRY_DELAY_MS = 5 * 60_000L
    }
}

// D-102: where an incoming file is written while it downloads. It's moved to its real path
// only once it has fully arrived and its hash matched, so a failed second download of a
// photo this phone already has never destroys the good copy.
fun partialAttachmentPath(localPath: String): String = "$localPath.part"
