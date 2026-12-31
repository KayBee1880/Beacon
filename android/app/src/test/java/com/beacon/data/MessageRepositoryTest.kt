package com.beacon.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

private const val BASE_RETRY_DELAY_MS = 5_000L
private const val MAX_RETRY_DELAY_MS = 5 * 60_000L
private const val MAX_RETRY_COUNT = 5

private fun newRepository(): Triple<MessageRepository, FakeMessageDao, FakeConversationDao> {
    val messageDao = FakeMessageDao()
    val conversationDao = FakeConversationDao()
    val peerRepository = PeerRepository(FakePeerDao())
    val relayEnvelopeRepository = RelayEnvelopeRepository(FakeRelayEnvelopeDao())
    val identityRepository = IdentityRepository(FakeIdentityDao())
    val repository = MessageRepository(messageDao, conversationDao, peerRepository, relayEnvelopeRepository, identityRepository)
    return Triple(repository, messageDao, conversationDao)
}

private fun outgoingMessage(retryCount: Int = 0, conversationId: String = UUID.randomUUID().toString()) = Message(
    id = UUID.randomUUID().toString(),
    conversationId = conversationId,
    direction = MessageDirection.OUTGOING,
    content = "hello",
    status = MessageStatus.SENDING,
    createdAt = System.currentTimeMillis(),
    retryCount = retryCount
)

/**
 * Milestone 11 (D-058): "simulated packet loss" here means repeated injected send
 * failures, exactly what MessageRetryCoordinator would be reacting to on a real device;
 * these tests check the measured backoff schedule and retry-exhaustion outcome against
 * what docs/05 §1 documents, not just trust the doc comment.
 *
 * D-057's scope limit applies here too, not only to CryptoService directly:
 * scheduleRetry's relay fallback (D-035), once a peer's encryption key IS on file, calls
 * CryptoService.signEphemeralPublicKey, which reaches IdentityKeyStore, real-device-only.
 * Only the two fallback paths that never reach that call are tested here: the ordinary
 * backoff schedule, and exhaustion with no peer encryption key on file at all (fails at
 * an earlier guard, before ever touching AndroidKeyStore).
 */
class MessageRepositoryTest {

    @Test
    fun `scheduleRetry increments retryCount and schedules exponential backoff`() = runTest {
        val (repository, messageDao, _) = newRepository()
        var message = outgoingMessage()
        messageDao.stored.add(message)

        val expectedDelaysMs = listOf(1L, 2L, 4L, 8L, 16L).map { it * BASE_RETRY_DELAY_MS }

        expectedDelaysMs.forEachIndexed { index, expectedDelay ->
            val before = System.currentTimeMillis()
            message = repository.scheduleRetry(message)
            val after = System.currentTimeMillis()

            assertEquals(index + 1, message.retryCount)
            assertEquals(MessageStatus.SENDING, message.status)
            val nextRetryAt = requireNotNull(message.nextRetryAt)
            assertTrue(
                "attempt ${index + 1}: expected nextRetryAt within [$before+$expectedDelay, $after+$expectedDelay], was $nextRetryAt",
                nextRetryAt in (before + expectedDelay)..(after + expectedDelay)
            )
        }
    }

    @Test
    fun `backoff delay is capped once the exponential term would exceed it`() {
        // Not reachable through scheduleRetry itself: MAX_RETRY_COUNT (5) means the
        // exponential term (5s * 2^(n-1)) never actually climbs past MAX_RETRY_DELAY_MS
        // within the attempts the public API allows, a real, currently-dead safety net,
        // not vacuous, exactly why backoffDelayMillis is exercised directly here instead.
        val (repository, _, _) = newRepository()

        val uncappedIfNaive = BASE_RETRY_DELAY_MS * (1L shl (10 - 1)) // retryCount 10, far past MAX_RETRY_COUNT
        assertTrue("test fixture assumption: this retryCount should exceed the cap", uncappedIfNaive > MAX_RETRY_DELAY_MS)

        val actual = repository.backoffDelayMillis(10)

        assertEquals(MAX_RETRY_DELAY_MS, actual)
    }

    @Test
    fun `exhausting retries with no known peer falls to FAILED`() = runTest {
        val (repository, messageDao, conversationDao) = newRepository()
        val conversationId = UUID.randomUUID().toString()
        conversationDao.stored.add(Conversation(conversationId, peerId = "unknown-peer", createdAt = 0L, lastMessageAt = 0L))
        var message = outgoingMessage(retryCount = MAX_RETRY_COUNT, conversationId = conversationId)
        messageDao.stored.add(message)

        // The next attempt is the one that pushes retryCount past MAX_RETRY_COUNT.
        message = repository.scheduleRetry(message)

        assertEquals(MessageStatus.FAILED, message.status)
    }

    // Milestone 12 (D-061): receiveIncoming's null-on-duplicate return is what lets
    // RelayGossipSession.deliverMessage decide whether to build an ack at all, these two
    // tests are the real decision boundary that logic depends on, no crypto involved.
    @Test
    fun `receiveIncoming returns the new Message and touches the conversation`() = runTest {
        val (repository, _, conversationDao) = newRepository()
        val conversationId = UUID.randomUUID().toString()
        conversationDao.stored.add(Conversation(conversationId, peerId = "peer", createdAt = 0L, lastMessageAt = 0L))
        val messageId = UUID.randomUUID().toString()

        val delivered = repository.receiveIncoming(conversationId, messageId, "hello")

        assertEquals(messageId, delivered?.id)
        assertEquals(MessageStatus.DELIVERED, delivered?.status)
        val conversation = requireNotNull(conversationDao.get(conversationId))
        assertTrue(conversation.lastMessageAt > 0L)
    }

    @Test
    fun `receiveIncoming returns null for a duplicate delivery and does not re-touch the conversation`() = runTest {
        val (repository, _, conversationDao) = newRepository()
        val conversationId = UUID.randomUUID().toString()
        conversationDao.stored.add(Conversation(conversationId, peerId = "peer", createdAt = 0L, lastMessageAt = 0L))
        val messageId = UUID.randomUUID().toString()
        repository.receiveIncoming(conversationId, messageId, "hello")
        val touchedAtFirstDelivery = requireNotNull(conversationDao.get(conversationId)).lastMessageAt

        val duplicate = repository.receiveIncoming(conversationId, messageId, "hello")

        assertEquals(null, duplicate)
        assertEquals(touchedAtFirstDelivery, requireNotNull(conversationDao.get(conversationId)).lastMessageAt)
    }

    // D-101: what an open chat resends the moment it connects. Backoff doesn't hold a
    // message back here, but delivered, failed, incoming, other chats' and attachment
    // rows never come back.
    @Test
    fun `getUndeliveredTextForConversation returns unconfirmed text whatever its backoff`() = runTest {
        val (repository, messageDao, _) = newRepository()
        val conversationId = UUID.randomUUID().toString()
        val inMesh = outgoingMessage(conversationId = conversationId).copy(status = MessageStatus.SENT)
        val backingOff = outgoingMessage(retryCount = 2, conversationId = conversationId)
            .copy(nextRetryAt = System.currentTimeMillis() + 60_000L)
        val delivered = outgoingMessage(conversationId = conversationId).copy(status = MessageStatus.DELIVERED)
        val failed = outgoingMessage(conversationId = conversationId).copy(status = MessageStatus.FAILED)
        val incoming = outgoingMessage(conversationId = conversationId).copy(direction = MessageDirection.INCOMING)
        val attachment = outgoingMessage(conversationId = conversationId).copy(attachmentState = AttachmentState.LOCAL)
        val otherChat = outgoingMessage()
        messageDao.stored.addAll(listOf(inMesh, backingOff, delivered, failed, incoming, attachment, otherChat))

        val undelivered = repository.getUndeliveredTextForConversation(conversationId)

        assertEquals(setOf(inMesh.id, backingOff.id), undelivered.map { it.id }.toSet())
    }

    @Test
    fun `markSent never turns a delivered message back into sent`() = runTest {
        val (repository, messageDao, _) = newRepository()
        val message = outgoingMessage()
        messageDao.stored.add(message)
        repository.markDelivered(message)

        val result = repository.markSent(message)

        assertEquals(MessageStatus.DELIVERED, result.status)
        assertEquals(MessageStatus.DELIVERED, requireNotNull(messageDao.get(message.id)).status)
    }

    // D-107: a resend whose link dropped reports its failure with the copy it was given,
    // read before the ack from the first send came in.
    @Test
    fun `a late failure for a stale copy leaves a delivered message delivered`() = runTest {
        val (repository, messageDao, _) = newRepository()
        val staleCopy = outgoingMessage().copy(status = MessageStatus.SENT)
        messageDao.stored.add(staleCopy)
        repository.markDelivered(staleCopy)

        val retried = repository.scheduleRetry(staleCopy)
        val failed = repository.markFailed(staleCopy)

        assertEquals(MessageStatus.DELIVERED, retried.status)
        assertEquals(MessageStatus.DELIVERED, failed.status)
        assertEquals(MessageStatus.DELIVERED, requireNotNull(messageDao.get(staleCopy.id)).status)
    }

    // D-086: the startup cleanup's logic, on the in-memory fake. The real SQL is covered
    // by BeaconDatabaseTest.interruptedAttachmentsFailAtStartupAndAreNeverRetriedAsText.
    @Test
    fun `failInterruptedAttachments fails cut-off transfers and deletes partial downloads`() = runTest {
        val (repository, messageDao, _) = newRepository()
        val partialFile = File.createTempFile("beacon-partial", null)
        val conversationId = UUID.randomUUID().toString()
        fun attachment(direction: MessageDirection, status: MessageStatus, state: AttachmentState, path: String? = null) = Message(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            direction = direction,
            content = "",
            status = status,
            createdAt = System.currentTimeMillis(),
            attachmentLocalPath = path,
            attachmentState = state
        )
        val receiving = attachment(MessageDirection.INCOMING, MessageStatus.DELIVERED, AttachmentState.TRANSFERRING, partialFile.absolutePath)
        val received = attachment(MessageDirection.INCOMING, MessageStatus.DELIVERED, AttachmentState.RECEIVED)
        val sending = attachment(MessageDirection.OUTGOING, MessageStatus.SENT, AttachmentState.LOCAL)
        val delivered = attachment(MessageDirection.OUTGOING, MessageStatus.DELIVERED, AttachmentState.LOCAL)
        messageDao.stored.addAll(listOf(receiving, received, sending, delivered))

        assertEquals(2, repository.failInterruptedAttachments())

        assertEquals(AttachmentState.FAILED, messageDao.stored.single { it.id == receiving.id }.attachmentState)
        assertFalse(partialFile.exists())
        assertEquals(AttachmentState.RECEIVED, messageDao.stored.single { it.id == received.id }.attachmentState)
        assertEquals(MessageStatus.FAILED, messageDao.stored.single { it.id == sending.id }.status)
        assertEquals(MessageStatus.DELIVERED, messageDao.stored.single { it.id == delivered.id }.status)
    }

    // Milestone 16 (D-095): writing to someone out of range. Only the paths that stop
    // before building an envelope run here; building one signs with IdentityKeyStore
    // (AndroidKeyStore), which only a device has (D-057).
    private class MeshFixture {
        val messageDao = FakeMessageDao()
        val conversationDao = FakeConversationDao()
        val peerDao = FakePeerDao()
        val relayEnvelopeDao = FakeRelayEnvelopeDao()
        val repository = MessageRepository(
            messageDao,
            conversationDao,
            PeerRepository(peerDao),
            RelayEnvelopeRepository(relayEnvelopeDao),
            IdentityRepository(FakeIdentityDao())
        )
        val conversationId = UUID.randomUUID().toString()

        fun addPeer(encryptionPublicKey: String?) {
            peerDao.stored.add(Peer("peer-id", "Ama", 0L, 0L, encryptionPublicKey))
            conversationDao.stored.add(Conversation(conversationId, peerId = "peer-id", createdAt = 0L, lastMessageAt = 0L))
        }
    }

    @Test
    fun `sendThroughMesh with no key for the peer saves the message as FAILED`() = runTest {
        val fixture = MeshFixture()
        fixture.addPeer(encryptionPublicKey = null)

        val message = fixture.repository.sendThroughMesh(fixture.conversationId, "hello")

        assertEquals(MessageStatus.FAILED, message.status)
        assertEquals(MessageStatus.FAILED, fixture.messageDao.stored.single().status)
        assertEquals("hello", fixture.messageDao.stored.single().content)
        assertEquals(0, fixture.relayEnvelopeDao.count())
    }

    @Test
    fun `sendThroughMesh with a key but no identity of our own saves the message as FAILED`() = runTest {
        val fixture = MeshFixture()
        fixture.addPeer(encryptionPublicKey = "ama-enc")

        val message = fixture.repository.sendThroughMesh(fixture.conversationId, "hello")

        assertEquals(MessageStatus.FAILED, message.status)
        assertEquals(0, fixture.relayEnvelopeDao.count())
    }

    @Test
    fun `canSendThroughMesh needs the peer's encryption key`() = runTest {
        val withoutKey = MeshFixture().apply { addPeer(encryptionPublicKey = null) }
        val withKey = MeshFixture().apply { addPeer(encryptionPublicKey = "ama-enc") }

        assertFalse(withoutKey.repository.canSendThroughMesh(withoutKey.conversationId))
        assertTrue(withKey.repository.canSendThroughMesh(withKey.conversationId))
        assertFalse(withKey.repository.canSendThroughMesh("no-such-conversation"))
    }

    @Test
    fun `first failed direct attempt without a key keeps retrying directly`() = runTest {
        val fixture = MeshFixture()
        fixture.addPeer(encryptionPublicKey = null)
        val message = outgoingMessage(conversationId = fixture.conversationId)
        fixture.messageDao.stored.add(message)

        val retried = fixture.repository.scheduleRetry(message)

        assertEquals(MessageStatus.SENDING, retried.status)
        assertEquals(1, retried.retryCount)
        assertEquals(0, fixture.relayEnvelopeDao.count())
    }

    @Test
    fun `delivery removes this phone's own mesh copy of an outgoing message`() = runTest {
        val fixture = MeshFixture()
        val message = outgoingMessage(conversationId = fixture.conversationId).copy(status = MessageStatus.SENT)
        fixture.messageDao.stored.add(message)
        fixture.relayEnvelopeDao.insert(meshCopyOf(message.id))
        fixture.relayEnvelopeDao.insert(meshCopyOf("someone-elses-message"))

        fixture.repository.markDelivered(message)

        assertEquals(listOf("someone-elses-message"), fixture.relayEnvelopeDao.getAllIds())
    }

    private fun meshCopyOf(messageId: String) = RelayEnvelope(
        messageId = messageId,
        originSenderId = "me",
        originDisplayName = "Me",
        finalRecipientId = "peer-id",
        senderEphemeralPublicKey = byteArrayOf(1),
        senderEphemeralPublicKeySignature = byteArrayOf(2),
        originEncryptionPublicKey = "my-enc",
        originEncryptionPublicKeySignature = "my-enc-signature",
        ciphertext = byteArrayOf(3),
        kind = RelayEnvelopeKind.MESSAGE,
        ackedMessageId = null,
        hopCount = 0,
        createdAt = System.currentTimeMillis(),
        receivedAt = System.currentTimeMillis()
    )

    // D-102: what an open chat offers again. Only this conversation's own attachments that
    // failed, oldest first, and only while the sender's copy of the file is still here.
    // D-110: a photo still waiting for its first try (picked with no connection) too.
    @Test
    fun `getUnsentOutgoingAttachments lists this chat's failed and waiting attachments that still have their file`() = runTest {
        val (repository, messageDao, _) = newRepository()
        val conversationId = UUID.randomUUID().toString()
        val file = File.createTempFile("beacon-photo", null).apply { deleteOnExit() }
        fun attachment(createdAt: Long, status: MessageStatus, path: String? = file.absolutePath, conversation: String = conversationId) =
            outgoingMessage(conversationId = conversation).copy(
                status = status,
                createdAt = createdAt,
                attachmentState = AttachmentState.LOCAL,
                attachmentLocalPath = path
            )
        val newerFailed = attachment(2_000L, MessageStatus.FAILED)
        val olderFailed = attachment(1_000L, MessageStatus.FAILED)
        val fileGone = attachment(3_000L, MessageStatus.FAILED, path = file.absolutePath + "-missing")
        val delivered = attachment(4_000L, MessageStatus.DELIVERED)
        val otherChat = attachment(5_000L, MessageStatus.FAILED, conversation = UUID.randomUUID().toString())
        val failedText = outgoingMessage(conversationId = conversationId).copy(status = MessageStatus.FAILED)
        val waiting = attachment(1_500L, MessageStatus.SENDING)
        val moving = attachment(6_000L, MessageStatus.SENT)
        messageDao.stored.addAll(listOf(newerFailed, olderFailed, fileGone, delivered, otherChat, failedText, waiting, moving))

        assertEquals(
            listOf(olderFailed.id, waiting.id, newerFailed.id),
            repository.getUnsentOutgoingAttachments(conversationId).map { it.id }
        )
    }

    @Test
    fun `prepareAttachmentResend puts a failed attachment back to sending`() = runTest {
        val (repository, messageDao, _) = newRepository()
        val failed = outgoingMessage().copy(status = MessageStatus.FAILED, attachmentState = AttachmentState.LOCAL)
        messageDao.stored.add(failed)

        repository.prepareAttachmentResend(failed)

        assertEquals(MessageStatus.SENDING, messageDao.get(failed.id)?.status)
    }

    // D-110: the resend loop works from a copy it read a moment earlier; a photo that was
    // confirmed in between stays Delivered.
    @Test
    fun `prepareAttachmentResend leaves a delivered attachment delivered`() = runTest {
        val (repository, messageDao, _) = newRepository()
        val staleCopy = outgoingMessage().copy(status = MessageStatus.FAILED, attachmentState = AttachmentState.LOCAL)
        messageDao.stored.add(staleCopy)
        repository.markDelivered(staleCopy)

        val result = repository.prepareAttachmentResend(staleCopy)

        assertEquals(MessageStatus.DELIVERED, result.status)
        assertEquals(MessageStatus.DELIVERED, messageDao.get(staleCopy.id)?.status)
    }

    // D-102: the sender offers a photo again after its own try failed, which can happen
    // even though the file arrived. The receiver keeps the row it has, Received included.
    @Test
    fun `an attachment offered again keeps the row this phone already has`() = runTest {
        val (repository, messageDao, _) = newRepository()
        val conversationId = UUID.randomUUID().toString()
        suspend fun offer() = repository.receiveIncomingAttachmentOffer(
            conversationId = conversationId,
            messageId = "photo-1",
            fileName = "photo.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 10L,
            contentHash = ByteArray(32),
            localPath = "/attachments/photo-1"
        )
        val first = offer()
        repository.markAttachmentState(first, AttachmentState.RECEIVED)

        val second = offer()

        assertEquals(AttachmentState.RECEIVED, second.attachmentState)
        assertEquals(first.createdAt, second.createdAt)
        assertEquals(1, messageDao.stored.count { it.id == "photo-1" })
    }
}
