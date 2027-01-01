package com.beacon.ble

import com.beacon.diagnostics.BeaconLog
import com.beacon.crypto.ChatMessagePlaintext
import com.beacon.crypto.CryptoService
import com.beacon.data.ConversationRepository
import com.beacon.data.Identity
import com.beacon.data.IncomingPolicy
import com.beacon.data.MessageRepository
import com.beacon.data.PeerRepository
import com.beacon.data.RelayEnvelope
import com.beacon.data.RelayEnvelopeKind
import com.beacon.data.RelayEnvelopeRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.security.PublicKey
import java.util.UUID
import javax.crypto.SecretKey

/**
 * The actual relay gossip protocol (docs/07 §8), deliberately transport ignorant, the
 * same "domain stays ignorant of the transport" split ChatGattServer already follows.
 * One instance per open connection (either role), constructed once that connection's
 * per-hop session key exists, since every frame here is encrypted with it. Owns none of
 * the GATT plumbing, only decides what to send back given a decrypted incoming frame.
 */
class RelayGossipSession(
    private val identity: Identity,
    private val conversationRepository: ConversationRepository,
    private val messageRepository: MessageRepository,
    private val peerRepository: PeerRepository,
    private val relayEnvelopeRepository: RelayEnvelopeRepository,
    private val sessionKey: SecretKey,
    private val scope: CoroutineScope,
    private val sendFrame: (ChatFrame) -> Unit
) {
    private val cryptoService = CryptoService()

    // Kicked off once, right after the handshake completes on either side (docs/07 §8):
    // announce everything currently held so the other side can ask for whatever it's
    // missing. No response is expected to this specific frame, the other side's own
    // handleInventory drives what happens next.
    fun start() {
        scope.launch {
            val ids = relayEnvelopeRepository.getAllIds()
            if (ids.isEmpty()) return@launch
            sendEncrypted(RelayFramePlaintext.encodeIdList(ids)) { ChatFrame.EncryptedRelayInventory(it) }
        }
    }

    fun handleInventory(frame: ChatFrame.EncryptedRelayInventory) {
        val plaintext = decryptOrNull(frame.payload) ?: return
        val theirIds = RelayFramePlaintext.decodeIdList(plaintext)
        if (theirIds.isEmpty()) return
        scope.launch {
            val alreadyHeld = relayEnvelopeRepository.getAllIds().toSet()
            val alreadyDelivered = messageRepository.getExistingIds(theirIds).toSet()
            val missing = theirIds.filter { it !in alreadyHeld && it !in alreadyDelivered }
            if (missing.isNotEmpty()) {
                sendEncrypted(RelayFramePlaintext.encodeIdList(missing)) { ChatFrame.EncryptedRelayRequest(it) }
            }
        }
    }

    fun handleRequest(frame: ChatFrame.EncryptedRelayRequest) {
        val plaintext = decryptOrNull(frame.payload) ?: return
        val requestedIds = RelayFramePlaintext.decodeIdList(plaintext)
        if (requestedIds.isEmpty()) return
        scope.launch {
            relayEnvelopeRepository.getByIds(requestedIds).forEach { envelope ->
                sendEncrypted(RelayFramePlaintext.encodeEnvelope(envelope)) { ChatFrame.EncryptedRelayPush(it) }
            }
        }
    }

    fun handlePush(frame: ChatFrame.EncryptedRelayPush) {
        val plaintext = decryptOrNull(frame.payload) ?: return
        val envelope = RelayFramePlaintext.decodeEnvelope(plaintext) ?: run {
            BeaconLog.w(TAG, "Malformed relay envelope")
            return
        }
        scope.launch {
            if (envelope.finalRecipientId == identity.publicKey) {
                deliverToSelf(envelope)
            } else {
                // Received from this hop, one further from origin than whatever count
                // arrived on the wire; storage's own hop/age caps (D-033) decide from
                // here whether it's still worth carrying onward at all.
                relayEnvelopeRepository.store(envelope.copy(hopCount = envelope.hopCount + 1))
            }
        }
    }

    // D-031: verify against the *original* sender's identity key, not whoever handed us
    // this envelope, exactly what makes the signature meaningful across untrusted hops.
    // A failed verification here is expected, recoverable input handling (a malformed or
    // tampered envelope), not a bug, same posture ChatConnection takes on a bad handshake.
    private suspend fun deliverToSelf(envelope: RelayEnvelope) {
        val senderEphemeralPublicKey = try {
            cryptoService.decodeAndVerifyEphemeralPublicKey(
                envelope.originSenderId,
                envelope.senderEphemeralPublicKey,
                envelope.senderEphemeralPublicKeySignature
            )
        } catch (e: Exception) {
            BeaconLog.w(TAG, "Malformed relay envelope sender key", e)
            null
        }
        if (senderEphemeralPublicKey == null) {
            BeaconLog.w(TAG, "Relay envelope signature verification failed, dropping")
            return
        }

        val ourEncryptionPrivateKey = cryptoService.decodeEncryptionPrivateKey(identity.encryptionPrivateKey)
        val envelopeKey = cryptoService.deriveEnvelopeKey(ourEncryptionPrivateKey, senderEphemeralPublicKey)
        val plaintext = try {
            cryptoService.decrypt(envelopeKey, envelope.ciphertext)
        } catch (e: Exception) {
            BeaconLog.w(TAG, "Relay envelope decryption failed, dropping", e)
            return
        }

        // Milestone 12 (D-060): kind is the only place a MESSAGE and an ACK envelope are
        // actually treated differently, everything above this point (signature
        // verification, envelope key derivation, decryption) is identical either way.
        when (envelope.kind) {
            RelayEnvelopeKind.MESSAGE -> deliverMessage(envelope, plaintext)
            RelayEnvelopeKind.ACK -> deliverAck(plaintext)
        }
    }

    private suspend fun deliverMessage(envelope: RelayEnvelope, plaintext: ByteArray) {
        // D-096: the origin's encryption key, checked once and used twice: stored on their
        // Peer row so this phone can write back to them through the mesh, and used below
        // to address the delivery ack. Null if it doesn't verify; the message is still
        // delivered, it just can't be answered or acked until the key is learned another way.
        val originEncryptionPublicKey = verifiedOriginEncryptionPublicKey(envelope)
        peerRepository.recordKnownFromRelay(
            envelope.originSenderId,
            envelope.originDisplayName,
            originEncryptionPublicKey?.let { cryptoService.encodePublicKey(it) }
        )
        val (messageId, content) = ChatMessagePlaintext.decodeMessage(plaintext)
        // D-120: from someone blocked, nothing is kept, but the ack still goes back, so
        // their phone sees two ticks like any other and stops offering it. Not keeping it
        // means a second copy is acked again; that only happens when one arrives, and
        // the sender drops its own copy at the first ack (D-095).
        if (IncomingPolicy.keepsMessages(peerRepository.contactStatus(envelope.originSenderId))) {
            val conversation = conversationRepository.getOrCreate(envelope.originSenderId)
            // Milestone 12 (D-061): null means this was a duplicate delivery (an earlier
            // arrival already acked it), only a genuinely new delivery gets a fresh ack.
            messageRepository.receiveIncoming(conversation.id, messageId, content) ?: return
        }
        if (originEncryptionPublicKey == null) {
            BeaconLog.w(TAG, "Origin encryption key signature verification failed, dropping ack")
            return
        }
        val ack = buildAckEnvelope(envelope, originEncryptionPublicKey, messageId)
        relayEnvelopeRepository.store(ack)
        // D-101: offer the ack straight back on this same connection. Inventory is only
        // announced once, when the connection opens, so before this the ack waited for
        // the next meeting (at least five minutes, D-034) and the sender saw one tick long
        // after the message had arrived. The phone that handed this envelope over is
        // often the sender itself; if it's a relay, it carries the ack on like any other.
        sendEncrypted(RelayFramePlaintext.encodeIdList(listOf(ack.messageId))) { ChatFrame.EncryptedRelayInventory(it) }
    }

    private suspend fun deliverAck(plaintext: ByteArray) {
        val ackedMessageId = ChatMessagePlaintext.decodeAck(plaintext)
        messageRepository.getById(ackedMessageId)?.let { messageRepository.markDelivered(it) }
    }

    // Milestone 12 (D-059): the envelope's creator carries their own long-term encryption
    // key, signed by their identity key; verified against originSenderId, never trusted
    // on sight, so a relay can't swap in its own key to redirect replies or acks.
    private fun verifiedOriginEncryptionPublicKey(envelope: RelayEnvelope): PublicKey? =
        try {
            cryptoService.decodeAndVerifyEncryptionPublicKey(
                envelope.originSenderId,
                envelope.originEncryptionPublicKey,
                envelope.originEncryptionPublicKeySignature
            )
        } catch (e: Exception) {
            BeaconLog.w(TAG, "Malformed origin encryption key", e)
            null
        }

    // Milestone 12 (D-059/D-060): the return trip uses the exact same ECDH/HKDF/AES-GCM
    // pipeline as the original message, just addressed the other way, encrypted to the
    // origin's own authenticated encryption key (carried in the envelope being acked, for
    // exactly this purpose) rather than one learned through discovery.
    private fun buildAckEnvelope(
        originalEnvelope: RelayEnvelope,
        originEncryptionPublicKey: PublicKey,
        messageId: String
    ): RelayEnvelope {
        val ephemeralKeyPair = cryptoService.generateEphemeralKeyPair()
        val envelopeKey = cryptoService.deriveEnvelopeKey(ephemeralKeyPair.private, originEncryptionPublicKey)
        val ciphertext = cryptoService.encrypt(envelopeKey, ChatMessagePlaintext.encodeAck(messageId))
        val signature = cryptoService.signEphemeralPublicKey(identity.keystoreAlias, ephemeralKeyPair.public)

        return RelayEnvelope(
            // A fresh id, not messageId: this ack's own row can be in flight, in the
            // opposite direction, at the same time as the envelope it's acknowledging
            // (D-060), the two must never share a gossip/storage identity.
            messageId = UUID.randomUUID().toString(),
            originSenderId = identity.publicKey,
            originDisplayName = identity.displayName,
            finalRecipientId = originalEnvelope.originSenderId,
            senderEphemeralPublicKey = ephemeralKeyPair.public.encoded,
            senderEphemeralPublicKeySignature = signature,
            originEncryptionPublicKey = identity.encryptionPublicKey,
            originEncryptionPublicKeySignature = identity.encryptionPublicKeySignature,
            ciphertext = ciphertext,
            kind = RelayEnvelopeKind.ACK,
            ackedMessageId = messageId,
            hopCount = 0,
            createdAt = System.currentTimeMillis(),
            receivedAt = System.currentTimeMillis()
        )
    }

    private fun sendEncrypted(plaintext: ByteArray, wrap: (ByteArray) -> ChatFrame) {
        sendFrame(wrap(cryptoService.encrypt(sessionKey, plaintext)))
    }

    private fun decryptOrNull(payload: ByteArray): ByteArray? =
        try {
            cryptoService.decrypt(sessionKey, payload)
        } catch (e: Exception) {
            BeaconLog.w(TAG, "Relay frame decryption failed", e)
            null
        }

    private companion object {
        const val TAG = "RelayGossipSession"
    }
}
