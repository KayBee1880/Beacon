package com.beacon.data

import android.content.Context
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.MediumTest
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import net.sqlcipher.database.SupportFactory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

/**
 * Milestone 15 (D-069): the first time any of Milestone 13's (SQLCipher passphrase
 * bootstrap) or Milestone 14's (real migrations) code has actually executed anywhere,
 * not just built cleanly. Uses BeaconDatabase.build's internal test overload
 * (databaseName/prefsName) so this never touches the real beacon.db an actual install, or
 * a developer's own manually tested app on the same emulator, already has real data in.
 */
@RunWith(AndroidJUnit4::class)
@MediumTest
class BeaconDatabaseTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "test-beacon-${UUID.randomUUID()}.db"
    private val prefsName = "test-beacon-database-key-${UUID.randomUUID()}"

    @After
    fun tearDown() {
        context.getDatabasePath(databaseName).delete()
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().apply()
    }

    // D-076: found on the first two-phone chat test, 2026-12-28. PeerDao.upsert used
    // @Insert(onConflict = REPLACE), which SQLite carries out as delete-then-insert; the
    // delete cascaded to the peer's conversation and messages, so seeing a peer again wiped
    // the chat, and ChatScreen's next message insert crashed on a missing conversation.
    // This test's first version also caught the first attempted fix: Room's @Upsert
    // crashed on SQLCipher's own constraint exception class. It goes through
    // PeerRepository, the real save path, on a real database with foreign keys enforced,
    // hence here and not the JVM suite.
    @Test
    fun seeingAPeerAgainKeepsItsConversationAndMessages() = runBlocking {
        val database = BeaconDatabase.build(context, databaseName, prefsName)
        try {
            val peerRepository = PeerRepository(database.peerDao())
            val peer = Peer(id = "test-peer-key", displayName = "Peer", firstSeenAt = 1_000L, lastSeenAt = 1_000L)
            val conversation = Conversation(id = "test-conversation", peerId = peer.id, createdAt = 1_000L, lastMessageAt = 1_000L)
            val message = Message(
                id = UUID.randomUUID().toString(),
                conversationId = conversation.id,
                direction = MessageDirection.OUTGOING,
                content = "hello",
                status = MessageStatus.SENT,
                createdAt = 1_000L
            )
            peerRepository.recordSeen(peer.id, peer.displayName, seenAt = 1_000L)
            database.conversationDao().insert(conversation)
            database.messageDao().insert(message)

            // Both ways a peer gets saved again: a full re-resolve, and an advertisement-only
            // sighting (D-075).
            peerRepository.recordSeen(peer.id, peer.displayName, seenAt = 2_000L)
            peerRepository.markSeen(peer.id, seenAt = 3_000L)

            val reloadedPeer = database.peerDao().get(peer.id)
            assertEquals(3_000L, reloadedPeer?.lastSeenAt)
            assertEquals(1_000L, reloadedPeer?.firstSeenAt)
            assertEquals(conversation, database.conversationDao().get(conversation.id))
            assertEquals(message.id, database.messageDao().get(message.id)?.id)
        } finally {
            database.close()
        }
    }

    // D-086: the real SQL behind two fixes. Background retry must never pick up an
    // attachment (it would resend it as an empty text message), and the startup cleanup
    // must fail exactly the attachments that were cut off, leaving finished ones alone.
    @Test
    fun interruptedAttachmentsFailAtStartupAndAreNeverRetriedAsText() = runBlocking {
        val database = BeaconDatabase.build(context, databaseName, prefsName)
        try {
            val messageDao = database.messageDao()
            val peerRepository = PeerRepository(database.peerDao())
            val repository = MessageRepository(
                messageDao,
                database.conversationDao(),
                peerRepository,
                RelayEnvelopeRepository(database.relayEnvelopeDao()),
                IdentityRepository(database.identityDao())
            )
            peerRepository.recordSeen("test-peer-key", "Peer", seenAt = 1_000L)
            val conversation = Conversation(id = "test-conversation", peerId = "test-peer-key", createdAt = 1_000L, lastMessageAt = 1_000L)
            database.conversationDao().insert(conversation)

            fun message(direction: MessageDirection, status: MessageStatus, attachmentState: AttachmentState?) = Message(
                id = UUID.randomUUID().toString(),
                conversationId = conversation.id,
                direction = direction,
                content = if (attachmentState == null) "hello" else "",
                status = status,
                createdAt = 1_000L,
                attachmentFileName = attachmentState?.let { "photo.png" },
                attachmentMimeType = attachmentState?.let { "image/png" },
                attachmentState = attachmentState
            )
            val pendingText = message(MessageDirection.OUTGOING, MessageStatus.SENDING, null)
            val sendingAttachment = message(MessageDirection.OUTGOING, MessageStatus.SENDING, AttachmentState.LOCAL)
            val movingAttachment = message(MessageDirection.OUTGOING, MessageStatus.SENT, AttachmentState.LOCAL)
            val deliveredAttachment = message(MessageDirection.OUTGOING, MessageStatus.DELIVERED, AttachmentState.LOCAL)
            val offeredIncoming = message(MessageDirection.INCOMING, MessageStatus.DELIVERED, AttachmentState.OFFERED)
            val receivingIncoming = message(MessageDirection.INCOMING, MessageStatus.DELIVERED, AttachmentState.TRANSFERRING)
            val receivedIncoming = message(MessageDirection.INCOMING, MessageStatus.DELIVERED, AttachmentState.RECEIVED)
            listOf(pendingText, sendingAttachment, movingAttachment, deliveredAttachment, offeredIncoming, receivingIncoming, receivedIncoming)
                .forEach { messageDao.insert(it) }

            assertEquals(listOf(pendingText.id), messageDao.getRetryableForConversation(conversation.id, now = 2_000L).map { it.id })

            assertEquals(4, repository.failInterruptedAttachments())
            assertEquals(MessageStatus.FAILED, messageDao.get(sendingAttachment.id)?.status)
            assertEquals(MessageStatus.FAILED, messageDao.get(movingAttachment.id)?.status)
            assertEquals(MessageStatus.DELIVERED, messageDao.get(deliveredAttachment.id)?.status)
            assertEquals(AttachmentState.FAILED, messageDao.get(offeredIncoming.id)?.attachmentState)
            assertEquals(AttachmentState.FAILED, messageDao.get(receivingIncoming.id)?.attachmentState)
            assertEquals(AttachmentState.RECEIVED, messageDao.get(receivedIncoming.id)?.attachmentState)
            assertEquals(MessageStatus.SENDING, messageDao.get(pendingText.id)?.status)

            // A second run finds nothing left to do.
            assertEquals(0, repository.failInterruptedAttachments())
        } finally {
            database.close()
        }
    }

    @Test
    fun identityWrittenBeforeARestartIsStillThereAfterReopeningTheDatabase() = runBlocking {
        val identity = Identity(
            publicKey = "test-public-key",
            keystoreAlias = "test-keystore-alias",
            displayName = "Test Identity",
            createdAt = System.currentTimeMillis(),
            encryptionPublicKey = "test-encryption-public-key",
            encryptionPrivateKey = "test-encryption-private-key",
            encryptionPublicKeySignature = "test-encryption-public-key-signature"
        )

        val firstOpen = BeaconDatabase.build(context, databaseName, prefsName)
        firstOpen.identityDao().insert(identity)
        // Simulates an app restart: close this instance, build an entirely new one
        // against the same on-disk file. If the passphrase weren't durably wrapped and
        // recovered correctly (DatabaseKeyStore's whole job, Milestone 13), this second
        // open would either fail outright or silently see a different, empty database.
        firstOpen.close()

        val secondOpen = BeaconDatabase.build(context, databaseName, prefsName)
        try {
            val reloaded = secondOpen.identityDao().get()

            assertEquals(identity, reloaded)
        } finally {
            secondOpen.close()
        }
    }

    // The actual crux of Milestone 13's whole promise, checked for the first time ever:
    // beacon.db's bytes are supposed to be "unreadable without the database's own
    // passphrase" (docs/14 §2), not just wrapped in extra bookkeeping that happens not to
    // matter. Opens Room directly with an arbitrary wrong passphrase, deliberately
    // bypassing BeaconDatabase.build/getOrCreatePassphrase entirely: an earlier version of
    // this test went through build(context, databaseName, wrongPrefsName) instead, which
    // doesn't test this at all, a prefs name with no wrapped passphrase yet is exactly
    // getOrCreatePassphrase's own "first run" signal, so it deleted the already-encrypted
    // file and created a fresh one before SQLCipher ever got a chance to reject anything,
    // a real bug caught on this suite's first actual run, not a hypothetical.
    @Test
    fun aDifferentPassphraseCannotOpenAnAlreadyEncryptedDatabaseFile() = runBlocking {
        val opened = BeaconDatabase.build(context, databaseName, prefsName)
        opened.identityDao().insert(
            Identity(
                publicKey = "a",
                keystoreAlias = "a",
                displayName = "a",
                createdAt = 0L,
                encryptionPublicKey = "a",
                encryptionPrivateKey = "a",
                encryptionPublicKeySignature = "a"
            )
        )
        opened.close()

        val wrongPassphrase = ByteArray(32) { 0x42 }
        val reopenedWithWrongPassphrase = Room.databaseBuilder(context.applicationContext, BeaconDatabase::class.java, databaseName)
            .openHelperFactory(SupportFactory(wrongPassphrase))
            .build()
        try {
            var threw = false
            try {
                reopenedWithWrongPassphrase.identityDao().get()
            } catch (e: Exception) {
                threw = true
            }
            assertTrue("expected opening with the wrong passphrase to fail", threw)
        } finally {
            reopenedWithWrongPassphrase.close()
        }
    }
}
