package com.beacon.data

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * D-111: what the notifier and the unread counts are built on. MessageRepository emits each
 * newly arrived message once, and a conversation's unread count is the incoming messages
 * that arrived after it was last on screen.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UnreadAndIncomingTest {

    private class Fixture {
        val messageDao = FakeMessageDao()
        val conversationDao = FakeConversationDao()
        val repository = MessageRepository(
            messageDao,
            conversationDao,
            PeerRepository(FakePeerDao()),
            RelayEnvelopeRepository(FakeRelayEnvelopeDao()),
            IdentityRepository(FakeIdentityDao())
        )
        val conversations = ConversationRepository(conversationDao)

        init {
            conversationDao.stored.add(Conversation("chat-1", peerId = "peer-1", createdAt = 0L, lastMessageAt = 0L))
            conversationDao.stored.add(Conversation("chat-2", peerId = "peer-2", createdAt = 0L, lastMessageAt = 0L))
            messageDao.lastReadAt = { id -> conversationDao.stored.first { it.id == id }.lastReadAt }
        }
    }

    @Test
    fun `a new incoming message is announced once, and a duplicate not at all`() = runTest {
        val fixture = Fixture()
        val announced = mutableListOf<Message>()
        val collecting = launch(UnconfinedTestDispatcher(testScheduler)) { fixture.repository.incoming.toList(announced) }

        fixture.repository.receiveIncoming("chat-1", "message-1", "hello")
        fixture.repository.receiveIncoming("chat-1", "message-1", "hello")
        fixture.repository.receiveIncomingAttachmentOffer(
            conversationId = "chat-1",
            messageId = "photo-1",
            fileName = "photo.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 10L,
            contentHash = ByteArray(32),
            localPath = "/attachments/photo-1"
        )

        assertEquals(listOf("message-1", "photo-1"), announced.map { it.id })
        collecting.cancel()
    }

    @Test
    fun `sending and creating messages announces nothing`() = runTest {
        val fixture = Fixture()
        val announced = mutableListOf<Message>()
        val collecting = launch(UnconfinedTestDispatcher(testScheduler)) { fixture.repository.incoming.toList(announced) }

        fixture.repository.createOutgoing("chat-1", "my own message")

        assertEquals(emptyList<Message>(), announced)
        collecting.cancel()
    }

    @Test
    fun `incoming messages count as unread until the chat is marked read`() = runTest {
        val fixture = Fixture()
        fixture.repository.receiveIncoming("chat-1", "a", "one")
        fixture.repository.receiveIncoming("chat-1", "b", "two")
        fixture.repository.receiveIncoming("chat-2", "c", "three")
        fixture.repository.createOutgoing("chat-2", "mine")

        assertEquals(mapOf("chat-1" to 2, "chat-2" to 1), fixture.repository.observeUnreadCounts().first())

        fixture.conversations.markRead("chat-1", at = Long.MAX_VALUE - 1)

        assertEquals(mapOf("chat-2" to 1), fixture.repository.observeUnreadCounts().first())
        assertEquals(0, fixture.repository.getUnreadCount("chat-1"))
        assertEquals(1, fixture.repository.getUnreadCount("chat-2"))
    }

    @Test
    fun `marking read with an older time never makes seen messages unread again`() = runTest {
        val fixture = Fixture()
        fixture.conversations.markRead("chat-1", at = 5_000L)
        fixture.conversations.markRead("chat-1", at = 1_000L)

        assertEquals(5_000L, fixture.conversationDao.stored.first { it.id == "chat-1" }.lastReadAt)
    }

    @Test
    fun `a received photo is announced for the gallery once, when its bytes arrive`() = runTest {
        val fixture = Fixture()
        val received = mutableListOf<Message>()
        val collecting = launch(UnconfinedTestDispatcher(testScheduler)) { fixture.repository.attachmentsReceived.toList(received) }

        val offered = fixture.repository.receiveIncomingAttachmentOffer(
            conversationId = "chat-1",
            messageId = "photo-1",
            fileName = "photo.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 10L,
            contentHash = ByteArray(32),
            localPath = "/attachments/photo-1"
        )
        val transferring = fixture.repository.markAttachmentState(offered, AttachmentState.TRANSFERRING)
        assertEquals(emptyList<Message>(), received)

        val done = fixture.repository.markAttachmentState(transferring, AttachmentState.RECEIVED)
        // D-102: the sender offers it again and it's received again; not saved twice.
        fixture.repository.markAttachmentState(done, AttachmentState.RECEIVED)

        assertEquals(listOf("photo-1"), received.map { it.id })
        assertEquals(AttachmentState.RECEIVED, received.single().attachmentState)
        collecting.cancel()
    }

    @Test
    fun `a failed transfer and your own photos are never announced for the gallery`() = runTest {
        val fixture = Fixture()
        val received = mutableListOf<Message>()
        val collecting = launch(UnconfinedTestDispatcher(testScheduler)) { fixture.repository.attachmentsReceived.toList(received) }

        val offered = fixture.repository.receiveIncomingAttachmentOffer(
            conversationId = "chat-1",
            messageId = "photo-2",
            fileName = "photo.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 10L,
            contentHash = ByteArray(32),
            localPath = "/attachments/photo-2"
        )
        fixture.repository.markAttachmentState(offered, AttachmentState.FAILED)
        val mine = fixture.repository.createOutgoing("chat-1", "").copy(attachmentState = AttachmentState.LOCAL)
        fixture.repository.markAttachmentState(mine, AttachmentState.RECEIVED)

        assertEquals(emptyList<Message>(), received)
        collecting.cancel()
    }
}
