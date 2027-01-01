package com.beacon.data

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * D-119 and D-121: writing to someone makes them a contact, and deleting a request takes
 * its messages and files with it.
 */
class MessageRequestsTest {

    private val messageDao = FakeMessageDao()
    private val conversationDao = FakeConversationDao().apply {
        // The real DELETE cascades to the conversation's messages.
        onDelete = { id -> messageDao.stored.removeAll { it.conversationId == id } }
    }
    private val peerDao = FakePeerDao()
    private val peerRepository = PeerRepository(peerDao)
    private val conversationRepository = ConversationRepository(conversationDao)
    private val repository = MessageRepository(
        messageDao,
        conversationDao,
        peerRepository,
        RelayEnvelopeRepository(FakeRelayEnvelopeDao()),
        IdentityRepository(FakeIdentityDao())
    )

    @Test
    fun writingToSomeoneMakesThemAContact() = runTest {
        peerRepository.recordSeen("ama-id", "Ama", seenAt = 5_000L)
        val conversation = conversationRepository.getOrCreate("ama-id")

        repository.createOutgoing(conversation.id, "hi")

        assertEquals(ContactStatus.ACCEPTED, peerRepository.contactStatus("ama-id"))
    }

    @Test
    fun sendingAPhotoMakesThemAContactToo() = runTest {
        peerRepository.recordSeen("ama-id", "Ama", seenAt = 5_000L)
        val conversation = conversationRepository.getOrCreate("ama-id")

        repository.createOutgoingAttachment("m-1", conversation.id, "a.jpg", "image/jpeg", 10, ByteArray(32), "/nowhere/m-1")

        assertEquals(ContactStatus.ACCEPTED, peerRepository.contactStatus("ama-id"))
    }

    @Test
    fun receivingNeverMakesSomeoneAContact() = runTest {
        peerRepository.recordSeen("kojo-id", "Kojo", seenAt = 5_000L)
        val conversation = conversationRepository.getOrCreate("kojo-id")

        repository.receiveIncoming(conversation.id, "m-1", "hello")

        assertEquals(ContactStatus.NOT_ACCEPTED, peerRepository.contactStatus("kojo-id"))
    }

    @Test
    fun deletingARequestRemovesItsMessagesAndFiles() = runTest {
        peerRepository.recordSeen("kojo-id", "Kojo", seenAt = 5_000L)
        val conversation = conversationRepository.getOrCreate("kojo-id")
        val folder = Files.createTempDirectory("beacon-requests").toFile()
        val photo = File(folder, "m-2").apply { writeText("photo") }
        val partial = File(partialAttachmentPath(photo.absolutePath)).apply { writeText("half") }
        repository.receiveIncoming(conversation.id, "m-1", "hello")
        repository.receiveIncomingAttachmentOffer(conversation.id, "m-2", "a.jpg", "image/jpeg", 5, ByteArray(32), photo.absolutePath)

        repository.deleteConversation(conversation.id)

        assertTrue(messageDao.stored.isEmpty())
        assertNull(conversationDao.get(conversation.id))
        assertFalse(photo.exists())
        assertFalse(partial.exists())
        // The person stays on file, still not a contact: they can write again.
        assertEquals(ContactStatus.NOT_ACCEPTED, peerRepository.contactStatus("kojo-id"))
        folder.deleteRecursively()
    }
}
