package com.beacon.ble

import com.beacon.data.RelayEnvelope
import com.beacon.data.RelayEnvelopeKind
import com.beacon.wifidirect.WifiDirectGroup
import java.nio.ByteBuffer

private const val FRAME_TYPE_HANDSHAKE: Byte = 0x01
private const val FRAME_TYPE_MESSAGE: Byte = 0x02
private const val FRAME_TYPE_ACK: Byte = 0x03
private const val FRAME_TYPE_RELAY_INVENTORY: Byte = 0x04
private const val FRAME_TYPE_RELAY_REQUEST: Byte = 0x05
private const val FRAME_TYPE_RELAY_PUSH: Byte = 0x06
private const val FRAME_TYPE_ATTACHMENT_OFFER: Byte = 0x07
private const val FRAME_TYPE_ATTACHMENT_RESPONSE: Byte = 0x08
// D-116: a voice note goes over this same link, a start frame and then its parts.
private const val FRAME_TYPE_VOICE_NOTE_START: Byte = 0x09
private const val FRAME_TYPE_VOICE_NOTE_PART: Byte = 0x0A
// D-118: "typing…" and "recording audio…".
private const val FRAME_TYPE_ACTIVITY: Byte = 0x0B

// A message id (Message.id, also RelayEnvelope.messageId) is always a UUID.toString(),
// exactly 36 ASCII characters, so the id lists below need no length prefix per entry.
private const val MESSAGE_ID_LENGTH_BYTES = 36

// SHA-256 digest length (docs/08 §5's whole-file content hash), always exactly 32 bytes,
// so it needs no length prefix either.
private const val CONTENT_HASH_LENGTH_BYTES = 32

/**
 * Everything sent over BeaconGattProfile's RX/TX characteristics (docs/04 §5, docs/07 §8,
 * docs/08 §3, docs/18 §4 and §10) is one of these eleven frames. The handshake frame travels unencrypted (it's
 * what establishes the key); every other frame carries only CryptoService's already-
 * encrypted bytes, message/ack/attachment-offer/attachment-response with the per-hop
 * session key, relay frames the same way (docs/07 §8, relay's own end-to-end encryption
 * is a separate layer inside a push frame's payload).
 */
sealed class ChatFrame {

    // D-073: identityPublicKey is the sender's claimed identity (Identity.publicKey, the
    // same Base64 string a Peer's id is). A claim only, never trusted on its own: the
    // receiver accepts it only if its own discovery already resolved that key, then
    // verifies signature against it. Replaces looking the sender up by BLE address,
    // which real phones rotate (an advertising address and a connecting address differ).
    data class Handshake(
        val ephemeralPublicKey: ByteArray,
        val signature: ByteArray,
        val identityPublicKey: String
    ) : ChatFrame()
    data class EncryptedMessage(val payload: ByteArray) : ChatFrame()
    data class EncryptedAck(val payload: ByteArray) : ChatFrame()
    data class EncryptedRelayInventory(val payload: ByteArray) : ChatFrame()
    data class EncryptedRelayRequest(val payload: ByteArray) : ChatFrame()
    data class EncryptedRelayPush(val payload: ByteArray) : ChatFrame()
    data class EncryptedAttachmentOffer(val payload: ByteArray) : ChatFrame()
    data class EncryptedAttachmentResponse(val payload: ByteArray) : ChatFrame()
    data class EncryptedVoiceNoteStart(val payload: ByteArray) : ChatFrame()
    data class EncryptedVoiceNotePart(val payload: ByteArray) : ChatFrame()
    data class EncryptedActivity(val payload: ByteArray) : ChatFrame()

    fun encode(): ByteArray = when (this) {
        is Handshake -> {
            val identityBytes = identityPublicKey.toByteArray(Charsets.UTF_8)
            ByteBuffer.allocate(1 + 4 + ephemeralPublicKey.size + 4 + signature.size + 4 + identityBytes.size)
                .put(FRAME_TYPE_HANDSHAKE)
                .putInt(ephemeralPublicKey.size)
                .put(ephemeralPublicKey)
                .putInt(signature.size)
                .put(signature)
                .putInt(identityBytes.size)
                .put(identityBytes)
                .array()
        }
        is EncryptedMessage -> byteArrayOf(FRAME_TYPE_MESSAGE) + payload
        is EncryptedAck -> byteArrayOf(FRAME_TYPE_ACK) + payload
        is EncryptedRelayInventory -> byteArrayOf(FRAME_TYPE_RELAY_INVENTORY) + payload
        is EncryptedRelayRequest -> byteArrayOf(FRAME_TYPE_RELAY_REQUEST) + payload
        is EncryptedRelayPush -> byteArrayOf(FRAME_TYPE_RELAY_PUSH) + payload
        is EncryptedAttachmentOffer -> byteArrayOf(FRAME_TYPE_ATTACHMENT_OFFER) + payload
        is EncryptedAttachmentResponse -> byteArrayOf(FRAME_TYPE_ATTACHMENT_RESPONSE) + payload
        is EncryptedVoiceNoteStart -> byteArrayOf(FRAME_TYPE_VOICE_NOTE_START) + payload
        is EncryptedVoiceNotePart -> byteArrayOf(FRAME_TYPE_VOICE_NOTE_PART) + payload
        is EncryptedActivity -> byteArrayOf(FRAME_TYPE_ACTIVITY) + payload
    }

    companion object {
        fun decode(bytes: ByteArray): ChatFrame? {
            if (bytes.isEmpty()) return null
            return when (bytes[0]) {
                FRAME_TYPE_HANDSHAKE -> decodeHandshake(bytes)
                FRAME_TYPE_MESSAGE -> EncryptedMessage(bytes.copyOfRange(1, bytes.size))
                FRAME_TYPE_ACK -> EncryptedAck(bytes.copyOfRange(1, bytes.size))
                FRAME_TYPE_RELAY_INVENTORY -> EncryptedRelayInventory(bytes.copyOfRange(1, bytes.size))
                FRAME_TYPE_RELAY_REQUEST -> EncryptedRelayRequest(bytes.copyOfRange(1, bytes.size))
                FRAME_TYPE_RELAY_PUSH -> EncryptedRelayPush(bytes.copyOfRange(1, bytes.size))
                FRAME_TYPE_ATTACHMENT_OFFER -> EncryptedAttachmentOffer(bytes.copyOfRange(1, bytes.size))
                FRAME_TYPE_ATTACHMENT_RESPONSE -> EncryptedAttachmentResponse(bytes.copyOfRange(1, bytes.size))
                FRAME_TYPE_VOICE_NOTE_START -> EncryptedVoiceNoteStart(bytes.copyOfRange(1, bytes.size))
                FRAME_TYPE_VOICE_NOTE_PART -> EncryptedVoiceNotePart(bytes.copyOfRange(1, bytes.size))
                FRAME_TYPE_ACTIVITY -> EncryptedActivity(bytes.copyOfRange(1, bytes.size))
                else -> null
            }
        }

        private fun decodeHandshake(bytes: ByteArray): Handshake? {
            val buffer = ByteBuffer.wrap(bytes, 1, bytes.size - 1)
            if (buffer.remaining() < 4) return null
            val keyLength = buffer.int
            if (keyLength < 0 || buffer.remaining() < keyLength) return null
            val ephemeralPublicKey = ByteArray(keyLength).also { buffer.get(it) }

            if (buffer.remaining() < 4) return null
            val signatureLength = buffer.int
            if (signatureLength < 0 || buffer.remaining() < signatureLength) return null
            val signature = ByteArray(signatureLength).also { buffer.get(it) }

            // A pre-D-073 handshake ends here, with no identity field: rejected as
            // malformed rather than guessed at, both sides need the same app version.
            if (buffer.remaining() < 4) return null
            val identityLength = buffer.int
            if (identityLength <= 0 || buffer.remaining() < identityLength) return null
            val identityPublicKey = String(ByteArray(identityLength).also { buffer.get(it) }, Charsets.UTF_8)

            return Handshake(ephemeralPublicKey, signature, identityPublicKey)
        }
    }
}

/**
 * The plaintext layout inside a decrypted relay gossip frame (docs/07 §8): a list of
 * message ids for inventory/request, or one full envelope for a push. Each is encrypted
 * with the per-hop session key exactly like ChatMessagePlaintext above, this is only the
 * shape of what's inside, not a second layer of encryption, an envelope's own ciphertext
 * field (already end-to-end encrypted, see CryptoService.deriveEnvelopeKey) rides inside
 * a push frame's plaintext unchanged.
 */
object RelayFramePlaintext {

    fun encodeIdList(ids: List<String>): ByteArray {
        val buffer = ByteBuffer.allocate(4 + ids.size * MESSAGE_ID_LENGTH_BYTES)
        buffer.putInt(ids.size)
        ids.forEach { buffer.put(it.toByteArray(Charsets.US_ASCII)) }
        return buffer.array()
    }

    fun decodeIdList(plaintext: ByteArray): List<String> {
        val buffer = ByteBuffer.wrap(plaintext)
        val count = buffer.int
        return (0 until count).map {
            val idBytes = ByteArray(MESSAGE_ID_LENGTH_BYTES).also { dest -> buffer.get(dest) }
            String(idBytes, Charsets.US_ASCII)
        }
    }

    fun encodeEnvelope(envelope: RelayEnvelope): ByteArray {
        val originSenderIdBytes = envelope.originSenderId.toByteArray(Charsets.UTF_8)
        val originDisplayNameBytes = envelope.originDisplayName.toByteArray(Charsets.UTF_8)
        val finalRecipientIdBytes = envelope.finalRecipientId.toByteArray(Charsets.UTF_8)
        val originEncryptionPublicKeyBytes = envelope.originEncryptionPublicKey.toByteArray(Charsets.UTF_8)
        val originEncryptionPublicKeySignatureBytes = envelope.originEncryptionPublicKeySignature.toByteArray(Charsets.UTF_8)
        val ackedMessageIdBytes = envelope.ackedMessageId?.toByteArray(Charsets.US_ASCII)
        val buffer = ByteBuffer.allocate(
            MESSAGE_ID_LENGTH_BYTES +
                4 + originSenderIdBytes.size +
                4 + originDisplayNameBytes.size +
                4 + finalRecipientIdBytes.size +
                4 + envelope.senderEphemeralPublicKey.size +
                4 + envelope.senderEphemeralPublicKeySignature.size +
                4 + originEncryptionPublicKeyBytes.size +
                4 + originEncryptionPublicKeySignatureBytes.size +
                4 + envelope.ciphertext.size +
                1 +
                1 + (ackedMessageIdBytes?.size ?: 0) +
                4 + 8
        )
        buffer.put(envelope.messageId.toByteArray(Charsets.US_ASCII))
        buffer.putInt(originSenderIdBytes.size).put(originSenderIdBytes)
        buffer.putInt(originDisplayNameBytes.size).put(originDisplayNameBytes)
        buffer.putInt(finalRecipientIdBytes.size).put(finalRecipientIdBytes)
        buffer.putInt(envelope.senderEphemeralPublicKey.size).put(envelope.senderEphemeralPublicKey)
        buffer.putInt(envelope.senderEphemeralPublicKeySignature.size).put(envelope.senderEphemeralPublicKeySignature)
        buffer.putInt(originEncryptionPublicKeyBytes.size).put(originEncryptionPublicKeyBytes)
        buffer.putInt(originEncryptionPublicKeySignatureBytes.size).put(originEncryptionPublicKeySignatureBytes)
        buffer.putInt(envelope.ciphertext.size).put(envelope.ciphertext)
        buffer.put(if (envelope.kind == RelayEnvelopeKind.ACK) 1.toByte() else 0.toByte())
        if (ackedMessageIdBytes == null) {
            buffer.put(0.toByte())
        } else {
            buffer.put(1.toByte())
            buffer.put(ackedMessageIdBytes)
        }
        buffer.putInt(envelope.hopCount)
        buffer.putLong(envelope.createdAt)
        return buffer.array()
    }

    // receivedAt isn't part of the wire format, it's a local bookkeeping timestamp; the
    // caller storing this envelope fills it in as System.currentTimeMillis().
    fun decodeEnvelope(plaintext: ByteArray): RelayEnvelope? {
        val buffer = ByteBuffer.wrap(plaintext)
        if (buffer.remaining() < MESSAGE_ID_LENGTH_BYTES) return null
        val messageId = ByteArray(MESSAGE_ID_LENGTH_BYTES).also { buffer.get(it) }

        fun readLengthPrefixed(): ByteArray? {
            if (buffer.remaining() < 4) return null
            val length = buffer.int
            if (length < 0 || buffer.remaining() < length) return null
            return ByteArray(length).also { buffer.get(it) }
        }

        val originSenderId = readLengthPrefixed() ?: return null
        val originDisplayName = readLengthPrefixed() ?: return null
        val finalRecipientId = readLengthPrefixed() ?: return null
        val senderEphemeralPublicKey = readLengthPrefixed() ?: return null
        val senderEphemeralPublicKeySignature = readLengthPrefixed() ?: return null
        val originEncryptionPublicKey = readLengthPrefixed() ?: return null
        val originEncryptionPublicKeySignature = readLengthPrefixed() ?: return null
        val ciphertext = readLengthPrefixed() ?: return null
        if (buffer.remaining() < 2) return null
        val kind = if (buffer.get() == 1.toByte()) RelayEnvelopeKind.ACK else RelayEnvelopeKind.MESSAGE
        val hasAckedMessageId = buffer.get() != 0.toByte()
        val ackedMessageId = if (hasAckedMessageId) {
            if (buffer.remaining() < MESSAGE_ID_LENGTH_BYTES) return null
            String(ByteArray(MESSAGE_ID_LENGTH_BYTES).also { buffer.get(it) }, Charsets.US_ASCII)
        } else {
            null
        }
        if (buffer.remaining() < 12) return null
        val hopCount = buffer.int
        val createdAt = buffer.long

        return RelayEnvelope(
            messageId = String(messageId, Charsets.US_ASCII),
            originSenderId = String(originSenderId, Charsets.UTF_8),
            originDisplayName = String(originDisplayName, Charsets.UTF_8),
            finalRecipientId = String(finalRecipientId, Charsets.UTF_8),
            senderEphemeralPublicKey = senderEphemeralPublicKey,
            senderEphemeralPublicKeySignature = senderEphemeralPublicKeySignature,
            originEncryptionPublicKey = String(originEncryptionPublicKey, Charsets.UTF_8),
            originEncryptionPublicKeySignature = String(originEncryptionPublicKeySignature, Charsets.UTF_8),
            ciphertext = ciphertext,
            kind = kind,
            ackedMessageId = ackedMessageId,
            hopCount = hopCount,
            createdAt = createdAt,
            receivedAt = System.currentTimeMillis()
        )
    }
}

/** The plaintext layout inside a decrypted attachment offer/response frame (docs/08 §3). */
@Suppress("ArrayInDataClass")
data class AttachmentOffer(
    val messageId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val contentHash: ByteArray
)

// D-078: an accepted response carries the group the receiver is hosting for this
// transfer; a declined one carries none.
data class AttachmentResponse(
    val messageId: String,
    val accepted: Boolean,
    val group: WifiDirectGroup?
)

object AttachmentFramePlaintext {

    fun encodeOffer(offer: AttachmentOffer): ByteArray {
        val fileNameBytes = offer.fileName.toByteArray(Charsets.UTF_8)
        val mimeTypeBytes = offer.mimeType.toByteArray(Charsets.UTF_8)
        val buffer = ByteBuffer.allocate(
            MESSAGE_ID_LENGTH_BYTES +
                4 + fileNameBytes.size +
                4 + mimeTypeBytes.size +
                8 +
                CONTENT_HASH_LENGTH_BYTES
        )
        buffer.put(offer.messageId.toByteArray(Charsets.US_ASCII))
        buffer.putInt(fileNameBytes.size).put(fileNameBytes)
        buffer.putInt(mimeTypeBytes.size).put(mimeTypeBytes)
        buffer.putLong(offer.sizeBytes)
        buffer.put(offer.contentHash)
        return buffer.array()
    }

    fun decodeOffer(plaintext: ByteArray): AttachmentOffer? {
        val buffer = ByteBuffer.wrap(plaintext)
        if (buffer.remaining() < MESSAGE_ID_LENGTH_BYTES) return null
        val messageId = ByteArray(MESSAGE_ID_LENGTH_BYTES).also { buffer.get(it) }

        fun readLengthPrefixed(): ByteArray? {
            if (buffer.remaining() < 4) return null
            val length = buffer.int
            if (length < 0 || buffer.remaining() < length) return null
            return ByteArray(length).also { buffer.get(it) }
        }

        val fileName = readLengthPrefixed() ?: return null
        val mimeType = readLengthPrefixed() ?: return null
        if (buffer.remaining() < 8 + CONTENT_HASH_LENGTH_BYTES) return null
        val sizeBytes = buffer.long
        val contentHash = ByteArray(CONTENT_HASH_LENGTH_BYTES).also { buffer.get(it) }

        return AttachmentOffer(
            messageId = String(messageId, Charsets.US_ASCII),
            fileName = String(fileName, Charsets.UTF_8),
            mimeType = String(mimeType, Charsets.UTF_8),
            sizeBytes = sizeBytes,
            contentHash = contentHash
        )
    }

    fun encodeResponse(response: AttachmentResponse): ByteArray {
        val nameBytes = response.group?.networkName?.toByteArray(Charsets.UTF_8)
        val passphraseBytes = response.group?.passphrase?.toByteArray(Charsets.US_ASCII)
        val groupSize = if (nameBytes == null || passphraseBytes == null) 0 else 4 + nameBytes.size + 4 + passphraseBytes.size
        val buffer = ByteBuffer.allocate(MESSAGE_ID_LENGTH_BYTES + 1 + 1 + groupSize)
        buffer.put(response.messageId.toByteArray(Charsets.US_ASCII))
        buffer.put(if (response.accepted) 1.toByte() else 0.toByte())
        if (nameBytes == null || passphraseBytes == null) {
            buffer.put(0.toByte())
        } else {
            buffer.put(1.toByte())
            buffer.putInt(nameBytes.size).put(nameBytes)
            buffer.putInt(passphraseBytes.size).put(passphraseBytes)
        }
        return buffer.array()
    }

    // Null for anything malformed, including a group Android would refuse to join
    // (WifiDirectGroup.isValid), so a bad response fails the transfer instead of crashing it.
    fun decodeResponse(plaintext: ByteArray): AttachmentResponse? {
        val buffer = ByteBuffer.wrap(plaintext)
        if (buffer.remaining() < MESSAGE_ID_LENGTH_BYTES + 2) return null
        val messageId = ByteArray(MESSAGE_ID_LENGTH_BYTES).also { buffer.get(it) }
        val accepted = buffer.get() != 0.toByte()
        val hasGroup = buffer.get() != 0.toByte()

        fun readLengthPrefixed(): ByteArray? {
            if (buffer.remaining() < 4) return null
            val length = buffer.int
            if (length < 0 || buffer.remaining() < length) return null
            return ByteArray(length).also { buffer.get(it) }
        }

        val group = if (hasGroup) {
            val name = readLengthPrefixed() ?: return null
            val passphrase = readLengthPrefixed() ?: return null
            WifiDirectGroup(String(name, Charsets.UTF_8), String(passphrase, Charsets.US_ASCII))
                .takeIf { it.isValid() } ?: return null
        } else {
            null
        }

        return AttachmentResponse(
            messageId = String(messageId, Charsets.US_ASCII),
            accepted = accepted,
            group = group
        )
    }
}
