package com.beacon.data

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

// Milestone 11 (D-056): hand-written in-memory fakes, not Room, not a mocking framework,
// shared across this package's test classes so each one isn't rewriting the same handful
// of methods. Each fake implements its real DAO/repository-dependency interface exactly,
// so a MessageRepository (or any other class) built against one behaves identically to
// how it would against the real Room-backed implementation, for the methods each test
// actually exercises.

class FakeMessageDao : MessageDao {
    val stored = mutableListOf<Message>()

    // D-111: stands in for the real queries' join with the conversation table. A test
    // that counts unread points this at its FakeConversationDao.
    var lastReadAt: (conversationId: String) -> Long = { 0L }

    private fun unreadIn(conversationId: String, incoming: MessageDirection) =
        stored.count { it.conversationId == conversationId && it.direction == incoming && it.createdAt > lastReadAt(conversationId) }

    override fun observeUnreadCounts(incoming: MessageDirection): Flow<List<UnreadCount>> =
        MutableStateFlow(
            stored.map { it.conversationId }.distinct()
                .map { UnreadCount(it, unreadIn(it, incoming)) }
                .filter { it.count > 0 }
        )

    override suspend fun getUnreadCount(conversationId: String, incoming: MessageDirection): Int =
        unreadIn(conversationId, incoming)

    override suspend fun insert(message: Message) {
        check(stored.none { it.id == message.id }) { "Duplicate id inserted via insert(), createOutgoing's own contract" }
        stored.add(message)
    }

    override suspend fun insertIgnoreDuplicate(message: Message): Long {
        if (stored.any { it.id == message.id }) return -1L
        stored.add(message)
        return stored.size.toLong()
    }

    override suspend fun update(message: Message) {
        val index = stored.indexOfFirst { it.id == message.id }
        if (index >= 0) stored[index] = message
    }

    private fun updateById(messageId: String, change: (Message) -> Message?) {
        val index = stored.indexOfFirst { it.id == messageId }
        if (index >= 0) change(stored[index])?.let { stored[index] = it }
    }

    override suspend fun setStatusUnlessDelivered(messageId: String, status: MessageStatus, delivered: MessageStatus) =
        updateById(messageId) { if (it.status == delivered) null else it.copy(status = status) }

    override suspend fun setDelivered(messageId: String, deliveredAt: Long, delivered: MessageStatus) =
        updateById(messageId) { it.copy(status = delivered, deliveredAt = deliveredAt) }

    override suspend fun setRetrySchedule(messageId: String, retryCount: Int, nextRetryAt: Long) =
        updateById(messageId) { it.copy(retryCount = retryCount, nextRetryAt = nextRetryAt) }

    override fun observeForConversation(conversationId: String): Flow<List<Message>> =
        MutableStateFlow(stored.filter { it.conversationId == conversationId }.sortedBy { it.createdAt })

    // Insertion order stands in for Room's rowid.
    override fun observeLatestPerConversation(): Flow<List<Message>> =
        MutableStateFlow(stored.groupBy { it.conversationId }.values.map { it.last() })

    override suspend fun get(messageId: String): Message? = stored.firstOrNull { it.id == messageId }

    override suspend fun getExistingIds(ids: List<String>): List<String> =
        stored.filter { it.id in ids }.map { it.id }

    override suspend fun getAttachmentPaths(conversationId: String): List<String> =
        stored.filter { it.conversationId == conversationId }.mapNotNull { it.attachmentLocalPath }

    override suspend fun getStatusCounts(): List<MessageStatusCount> =
        stored.groupingBy { it.status }.eachCount().map { (status, count) -> MessageStatusCount(status, count) }

    override suspend fun getUndelivered(
        outgoing: MessageDirection,
        sending: MessageStatus,
        sent: MessageStatus
    ): List<Message> = stored.filter { it.direction == outgoing && (it.status == sending || it.status == sent) }

    override suspend fun getRetryableForConversation(
        conversationId: String,
        now: Long,
        outgoing: MessageDirection,
        sending: MessageStatus,
        sent: MessageStatus
    ): List<Message> = stored.filter { message ->
        val nextRetryAt = message.nextRetryAt
        message.conversationId == conversationId &&
            message.direction == outgoing &&
            (message.status == sending || message.status == sent) &&
            (nextRetryAt == null || nextRetryAt <= now) &&
            message.attachmentState == null
    }

    override suspend fun getIncomingAttachmentsInFlight(
        incoming: MessageDirection,
        offered: AttachmentState,
        transferring: AttachmentState
    ): List<Message> = stored.filter {
        it.direction == incoming && (it.attachmentState == offered || it.attachmentState == transferring)
    }

    override suspend fun getOutgoingAttachmentsInFlight(
        outgoing: MessageDirection,
        sending: MessageStatus,
        sent: MessageStatus
    ): List<Message> = stored.filter {
        it.direction == outgoing && it.attachmentState != null && (it.status == sending || it.status == sent)
    }

    override suspend fun getUnsentOutgoingAttachments(
        conversationId: String,
        outgoing: MessageDirection,
        failed: MessageStatus,
        sending: MessageStatus
    ): List<Message> = stored.filter {
        it.conversationId == conversationId && it.direction == outgoing &&
            (it.status == failed || it.status == sending) && it.attachmentState != null
    }.sortedBy { it.createdAt }
}

class FakeConversationDao : ConversationDao {
    val stored = mutableListOf<Conversation>()

    override suspend fun insert(conversation: Conversation) {
        if (stored.none { it.peerId == conversation.peerId }) stored.add(conversation)
    }

    override fun observeAll(): Flow<List<Conversation>> =
        MutableStateFlow(stored.sortedByDescending { it.lastMessageAt })

    override suspend fun findByPeer(peerId: String): Conversation? = stored.firstOrNull { it.peerId == peerId }

    override suspend fun get(conversationId: String): Conversation? = stored.firstOrNull { it.id == conversationId }

    override suspend fun touch(conversationId: String, timestamp: Long) {
        val index = stored.indexOfFirst { it.id == conversationId }
        if (index >= 0) stored[index] = stored[index].copy(lastMessageAt = timestamp)
    }

    override suspend fun markRead(conversationId: String, timestamp: Long) {
        val index = stored.indexOfFirst { it.id == conversationId }
        if (index >= 0) stored[index] = stored[index].copy(lastReadAt = maxOf(stored[index].lastReadAt, timestamp))
    }

    // D-121: the real DELETE cascades to the conversation's messages; a test that needs
    // that points this at its FakeMessageDao.
    var onDelete: (conversationId: String) -> Unit = {}

    override suspend fun delete(conversationId: String) {
        stored.removeAll { it.id == conversationId }
        onDelete(conversationId)
    }
}

class FakePeerDao : PeerDao {
    val stored = mutableListOf<Peer>()

    // D-076: mirrors PeerDao's update/insert(IGNORE) pair, which PeerRepository.save combines.
    override suspend fun update(peer: Peer): Int {
        val index = stored.indexOfFirst { it.id == peer.id }
        if (index == -1) return 0
        stored[index] = peer
        return 1
    }

    override suspend fun insert(peer: Peer) {
        if (stored.none { it.id == peer.id }) stored.add(peer)
    }

    override fun observeAll(): Flow<List<Peer>> = MutableStateFlow(stored.sortedByDescending { it.lastSeenAt })

    override suspend fun get(peerId: String): Peer? = stored.firstOrNull { it.id == peerId }

    // D-119: the single-column updates PeerRepository now uses, with the same WHERE clauses.
    private fun change(peerId: String, transform: (Peer) -> Peer?): Int {
        val index = stored.indexOfFirst { it.id == peerId }
        if (index == -1) return 0
        val changed = transform(stored[index]) ?: return 0
        stored[index] = changed
        return 1
    }

    override suspend fun updateSeen(peerId: String, displayName: String, seenAt: Long, encryptionPublicKey: String?): Int =
        change(peerId) { it.copy(displayName = displayName, lastSeenAt = seenAt, encryptionPublicKey = encryptionPublicKey ?: it.encryptionPublicKey) }

    override suspend fun setLastSeen(peerId: String, seenAt: Long) {
        change(peerId) { it.copy(lastSeenAt = seenAt) }
    }

    override suspend fun setEncryptionPublicKeyIfMissing(peerId: String, encryptionPublicKey: String) {
        change(peerId) { if (it.encryptionPublicKey == null) it.copy(encryptionPublicKey = encryptionPublicKey) else null }
    }

    override suspend fun setContactStatus(peerId: String, status: ContactStatus) {
        change(peerId) { it.copy(contactStatus = status) }
    }

    override suspend fun block(peerId: String, accepted: ContactStatus, blocked: ContactStatus, blockedContact: ContactStatus) {
        change(peerId) {
            it.copy(contactStatus = if (it.contactStatus == accepted || it.contactStatus == blockedContact) blockedContact else blocked)
        }
    }

    override suspend fun unblock(
        peerId: String,
        accepted: ContactStatus,
        notAccepted: ContactStatus,
        blocked: ContactStatus,
        blockedContact: ContactStatus
    ) {
        change(peerId) {
            when (it.contactStatus) {
                blockedContact -> it.copy(contactStatus = accepted)
                blocked -> it.copy(contactStatus = notAccepted)
                else -> null
            }
        }
    }

    override suspend fun acceptIfNotAccepted(peerId: String, accepted: ContactStatus, notAccepted: ContactStatus) {
        change(peerId) { if (it.contactStatus == notAccepted) it.copy(contactStatus = accepted) else null }
    }
}

class FakeIdentityDao : IdentityDao {
    var stored: Identity? = null

    override suspend fun insert(identity: Identity) {
        stored = identity
    }

    override fun observe(): Flow<Identity?> = MutableStateFlow(stored)

    override suspend fun get(): Identity? = stored
}

class FakeRelayEnvelopeDao : RelayEnvelopeDao {
    val stored = mutableListOf<RelayEnvelope>()

    override suspend fun insert(envelope: RelayEnvelope) {
        if (stored.none { it.messageId == envelope.messageId }) stored.add(envelope)
    }

    override suspend fun getAllIds(): List<String> = stored.map { it.messageId }

    override suspend fun getByIds(ids: List<String>): List<RelayEnvelope> = stored.filter { it.messageId in ids }

    // Milestone 10 added RelayEnvelopeDao.count() (DiagnosticsScreen); this fake was
    // written before that landed here and missed it, caught only by the compiler
    // refusing to treat an incomplete interface implementation as abstract.
    override suspend fun count(): Int = stored.size

    override suspend fun deleteById(messageId: String) {
        stored.removeAll { it.messageId == messageId }
    }

    override suspend fun deleteOlderThan(cutoff: Long) {
        stored.removeAll { it.createdAt < cutoff }
    }

    override suspend fun evictExcess(cap: Int) {
        if (stored.size <= cap) return
        val keep = stored.sortedByDescending { it.receivedAt }.take(cap).map { it.messageId }.toSet()
        stored.removeAll { it.messageId !in keep }
    }
}
