package com.beacon.ble

import com.beacon.data.RelayEnvelope
import com.beacon.data.RelayEnvelopeKind
import com.beacon.wifidirect.WifiDirectGroup
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.UUID

private fun messageId(): String = UUID.randomUUID().toString()

/**
 * Milestone 11 (D-055): ChatFrame has no Android dependency at all, pure java.nio.ByteBuffer
 * framing, exactly the kind of protocol logic that's already testable in a plain JVM unit
 * test with no emulator, no move to a separate module required.
 */
class ChatFrameTest {

    @Test
    fun `handshake frame round trips through encode and decode`() {
        val frame = ChatFrame.Handshake(
            ephemeralPublicKey = byteArrayOf(1, 2, 3),
            signature = byteArrayOf(9, 8, 7, 6),
            identityPublicKey = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE+identity/key=="
        )

        val decoded = ChatFrame.decode(frame.encode())

        val handshake = decoded as? ChatFrame.Handshake ?: throw AssertionError("Expected a Handshake frame, got $decoded")
        assertArrayEquals(frame.ephemeralPublicKey, handshake.ephemeralPublicKey)
        assertArrayEquals(frame.signature, handshake.signature)
        assertEquals(frame.identityPublicKey, handshake.identityPublicKey)
    }

    @Test
    fun `decode rejects a pre D-073 handshake with no identity field`() {
        // Exactly the layout every build before D-073 sent: type, length-prefixed
        // ephemeral key, length-prefixed signature, and nothing after.
        val ephemeralPublicKey = byteArrayOf(1, 2, 3)
        val signature = byteArrayOf(4, 5)
        val oldFormat = ByteBuffer.allocate(1 + 4 + ephemeralPublicKey.size + 4 + signature.size)
            .put(0x01.toByte())
            .putInt(ephemeralPublicKey.size).put(ephemeralPublicKey)
            .putInt(signature.size).put(signature)
            .array()

        assertNull(ChatFrame.decode(oldFormat))
    }

    @Test
    fun `decode rejects a handshake with an empty identity field`() {
        val frame = ChatFrame.Handshake(byteArrayOf(1, 2, 3), byteArrayOf(4, 5), identityPublicKey = "")

        assertNull(ChatFrame.decode(frame.encode()))
    }

    @Test
    fun `a handshake with real sized keys fits the negotiated MTU`() {
        // Real sizes: an X.509-encoded P-256 public key is 91 bytes, a DER ECDSA P-256
        // signature at most 72, and Identity.publicKey is that same 91-byte key in Base64
        // (124 characters). One ATT write carries MTU - 3 bytes; D-017 negotiates 517.
        val frame = ChatFrame.Handshake(ByteArray(91), ByteArray(72), "A".repeat(124))

        assertTrue(frame.encode().size <= 517 - 3)
    }

    @Test
    fun `encrypted message ack relay and attachment frames all round trip`() {
        val payload = byteArrayOf(1, 2, 3, 4, 5)

        assertEquals(payload.toList(), (ChatFrame.decode(ChatFrame.EncryptedMessage(payload).encode()) as ChatFrame.EncryptedMessage).payload.toList())
        assertEquals(payload.toList(), (ChatFrame.decode(ChatFrame.EncryptedAck(payload).encode()) as ChatFrame.EncryptedAck).payload.toList())
        assertEquals(payload.toList(), (ChatFrame.decode(ChatFrame.EncryptedRelayInventory(payload).encode()) as ChatFrame.EncryptedRelayInventory).payload.toList())
        assertEquals(payload.toList(), (ChatFrame.decode(ChatFrame.EncryptedRelayRequest(payload).encode()) as ChatFrame.EncryptedRelayRequest).payload.toList())
        assertEquals(payload.toList(), (ChatFrame.decode(ChatFrame.EncryptedRelayPush(payload).encode()) as ChatFrame.EncryptedRelayPush).payload.toList())
        assertEquals(payload.toList(), (ChatFrame.decode(ChatFrame.EncryptedAttachmentOffer(payload).encode()) as ChatFrame.EncryptedAttachmentOffer).payload.toList())
        assertEquals(payload.toList(), (ChatFrame.decode(ChatFrame.EncryptedAttachmentResponse(payload).encode()) as ChatFrame.EncryptedAttachmentResponse).payload.toList())
        assertEquals(payload.toList(), (ChatFrame.decode(ChatFrame.EncryptedVoiceNoteStart(payload).encode()) as ChatFrame.EncryptedVoiceNoteStart).payload.toList())
        assertEquals(payload.toList(), (ChatFrame.decode(ChatFrame.EncryptedVoiceNotePart(payload).encode()) as ChatFrame.EncryptedVoiceNotePart).payload.toList())
    }

    @Test
    fun `voice note frames use types 0x09 and 0x0A`() {
        assertEquals(0x09.toByte(), ChatFrame.EncryptedVoiceNoteStart(byteArrayOf(1)).encode()[0])
        assertEquals(0x0A.toByte(), ChatFrame.EncryptedVoiceNotePart(byteArrayOf(1)).encode()[0])
    }

    @Test
    fun `the activity frame uses type 0x0B and round trips`() {
        val payload = byteArrayOf(7, 8)
        val frame = ChatFrame.EncryptedActivity(payload).encode()

        assertEquals(0x0B.toByte(), frame[0])
        assertEquals(payload.toList(), (ChatFrame.decode(frame) as ChatFrame.EncryptedActivity).payload.toList())
    }

    @Test
    fun `decode returns null for empty or unrecognized bytes`() {
        assertNull(ChatFrame.decode(ByteArray(0)))
        assertNull(ChatFrame.decode(byteArrayOf(0x7f)))
    }

    @Test
    fun `decode returns null for a truncated handshake frame`() {
        val frame = ChatFrame.Handshake(
            ephemeralPublicKey = byteArrayOf(1, 2, 3, 4),
            signature = byteArrayOf(5, 6),
            identityPublicKey = "identity-key"
        )
        val encoded = frame.encode()

        // Cut the frame off mid length-prefix, exactly the "malformed or partial write"
        // case decodeHandshake's own bounds checks exist to reject rather than crash on.
        val truncated = encoded.copyOfRange(0, encoded.size - 3)

        assertNull(ChatFrame.decode(truncated))
    }

    @Test
    fun `relay id list round trips through encode and decode`() {
        val ids = listOf(messageId(), messageId(), messageId())

        val decoded = RelayFramePlaintext.decodeIdList(RelayFramePlaintext.encodeIdList(ids))

        assertEquals(ids, decoded)
    }

    @Test
    fun `empty relay id list round trips to an empty list`() {
        val decoded = RelayFramePlaintext.decodeIdList(RelayFramePlaintext.encodeIdList(emptyList()))

        assertTrue(decoded.isEmpty())
    }

    @Test
    fun `MESSAGE-kind relay envelope round trips through encode and decode, except receivedAt`() {
        val envelope = RelayEnvelope(
            messageId = messageId(),
            originSenderId = "origin-public-key",
            originDisplayName = "Alice",
            finalRecipientId = "recipient-public-key",
            senderEphemeralPublicKey = byteArrayOf(1, 2, 3),
            senderEphemeralPublicKeySignature = byteArrayOf(4, 5, 6),
            originEncryptionPublicKey = "origin-encryption-key",
            originEncryptionPublicKeySignature = "origin-encryption-key-signature",
            ciphertext = byteArrayOf(7, 8, 9, 10),
            kind = RelayEnvelopeKind.MESSAGE,
            ackedMessageId = null,
            hopCount = 2,
            createdAt = 1_700_000_000_000L,
            receivedAt = 1_700_000_000_000L
        )

        val decoded = RelayFramePlaintext.decodeEnvelope(RelayFramePlaintext.encodeEnvelope(envelope))

        requireNotNull(decoded)
        assertEquals(envelope.messageId, decoded.messageId)
        assertEquals(envelope.originSenderId, decoded.originSenderId)
        assertEquals(envelope.originDisplayName, decoded.originDisplayName)
        assertEquals(envelope.finalRecipientId, decoded.finalRecipientId)
        assertArrayEquals(envelope.senderEphemeralPublicKey, decoded.senderEphemeralPublicKey)
        assertArrayEquals(envelope.senderEphemeralPublicKeySignature, decoded.senderEphemeralPublicKeySignature)
        assertEquals(envelope.originEncryptionPublicKey, decoded.originEncryptionPublicKey)
        assertEquals(envelope.originEncryptionPublicKeySignature, decoded.originEncryptionPublicKeySignature)
        assertArrayEquals(envelope.ciphertext, decoded.ciphertext)
        assertEquals(envelope.kind, decoded.kind)
        assertNull(decoded.ackedMessageId)
        assertEquals(envelope.hopCount, decoded.hopCount)
        assertEquals(envelope.createdAt, decoded.createdAt)
        // receivedAt is deliberately not part of the wire format (docs/07 §8's own note),
        // decodeEnvelope always fills it in fresh as "now", never the sender's own value.
    }

    // Milestone 12 (D-060): the one genuinely new wire-format path this milestone adds,
    // the nullable ackedMessageId flag byte; the MESSAGE-kind test above already covers
    // the "absent" branch (ackedMessageId = null), this covers "present".
    @Test
    fun `ACK-kind relay envelope round trips its ackedMessageId`() {
        val ackedMessageId = messageId()
        val envelope = RelayEnvelope(
            messageId = messageId(),
            originSenderId = "acker-public-key",
            originDisplayName = "Bob",
            finalRecipientId = "origin-public-key",
            senderEphemeralPublicKey = byteArrayOf(1, 2, 3),
            senderEphemeralPublicKeySignature = byteArrayOf(4, 5, 6),
            originEncryptionPublicKey = "acker-encryption-key",
            originEncryptionPublicKeySignature = "acker-encryption-key-signature",
            ciphertext = byteArrayOf(7, 8, 9, 10),
            kind = RelayEnvelopeKind.ACK,
            ackedMessageId = ackedMessageId,
            hopCount = 0,
            createdAt = 1_700_000_000_000L,
            receivedAt = 1_700_000_000_000L
        )

        val decoded = RelayFramePlaintext.decodeEnvelope(RelayFramePlaintext.encodeEnvelope(envelope))

        requireNotNull(decoded)
        assertEquals(RelayEnvelopeKind.ACK, decoded.kind)
        assertEquals(ackedMessageId, decoded.ackedMessageId)
    }

    @Test
    fun `decodeEnvelope returns null for truncated bytes`() {
        assertNull(RelayFramePlaintext.decodeEnvelope(ByteArray(10)))
    }

    @Test
    fun `attachment offer round trips through encode and decode`() {
        val offer = AttachmentOffer(
            messageId = messageId(),
            fileName = "photo.jpg",
            mimeType = "image/jpeg",
            sizeBytes = 123_456L,
            contentHash = ByteArray(32) { it.toByte() }
        )

        val decoded = AttachmentFramePlaintext.decodeOffer(AttachmentFramePlaintext.encodeOffer(offer))

        requireNotNull(decoded)
        assertEquals(offer.messageId, decoded.messageId)
        assertEquals(offer.fileName, decoded.fileName)
        assertEquals(offer.mimeType, decoded.mimeType)
        assertEquals(offer.sizeBytes, decoded.sizeBytes)
        assertArrayEquals(offer.contentHash, decoded.contentHash)
    }

    @Test
    fun `attachment response round trips with and without a group`() {
        val accepted = AttachmentResponse(messageId(), accepted = true, group = WifiDirectGroup.random())
        val rejected = AttachmentResponse(messageId(), accepted = false, group = null)

        val decodedAccepted = AttachmentFramePlaintext.decodeResponse(AttachmentFramePlaintext.encodeResponse(accepted))
        val decodedRejected = AttachmentFramePlaintext.decodeResponse(AttachmentFramePlaintext.encodeResponse(rejected))

        assertEquals(accepted, decodedAccepted)
        assertEquals(rejected, decodedRejected)
    }

    @Test
    fun `attachment response carrying a group Android would refuse decodes to null`() {
        val badName = AttachmentResponse(messageId(), accepted = true, group = WifiDirectGroup("NotDirect", "longenoughpass"))
        val shortPassphrase = AttachmentResponse(messageId(), accepted = true, group = WifiDirectGroup("DIRECT-ab-Beacon", "short"))

        assertNull(AttachmentFramePlaintext.decodeResponse(AttachmentFramePlaintext.encodeResponse(badName)))
        assertNull(AttachmentFramePlaintext.decodeResponse(AttachmentFramePlaintext.encodeResponse(shortPassphrase)))
    }

    @Test
    fun `attachment response truncated inside the group decodes to null`() {
        val encoded = AttachmentFramePlaintext.encodeResponse(
            AttachmentResponse(messageId(), accepted = true, group = WifiDirectGroup.random())
        )

        assertNull(AttachmentFramePlaintext.decodeResponse(encoded.copyOf(encoded.size - 3)))
    }

    @Test
    fun `attachment response fits in one BLE write`() {
        val encoded = AttachmentFramePlaintext.encodeResponse(
            AttachmentResponse(messageId(), accepted = true, group = WifiDirectGroup.random())
        )

        // Plaintext plus AES-GCM's 12 byte IV and 16 byte tag plus the 1 byte frame type,
        // against the 514 byte write limit at MTU 517.
        assertTrue(encoded.size + 12 + 16 + 1 <= 514)
    }
}
