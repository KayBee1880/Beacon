package com.beacon.ble

import android.bluetooth.BluetoothDevice
import android.content.Context
import com.beacon.diagnostics.BeaconLog
import com.beacon.crypto.ChatMessagePlaintext
import com.beacon.crypto.CryptoService
import com.beacon.data.AttachmentState
import com.beacon.data.ConversationRepository
import com.beacon.data.Identity
import com.beacon.data.MessageRepository
import com.beacon.data.PeerRepository
import com.beacon.data.RelayEnvelopeRepository
import com.beacon.wifidirect.WifiDirectFileTransfer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKey

/**
 * The actual chat protocol (docs/04): verifying a handshake, decrypting/persisting an
 * incoming message and acking it, and marking an outgoing message delivered on ack.
 * Deliberately knows nothing about GATT plumbing (no BluetoothGattServer/characteristic
 * references). BlePeripheralRole owns that and hands this class raw bytes in, taking a
 * plain callback for bytes going back out, the same "transport stays ignorant of what's
 * above it, domain stays ignorant of the transport" split BleCentralRole already uses.
 */
class ChatGattServer(
    private val context: Context,
    private val identity: Identity,
    private val conversationRepository: ConversationRepository,
    private val messageRepository: MessageRepository,
    private val peerRepository: PeerRepository,
    private val relayEnvelopeRepository: RelayEnvelopeRepository,
    // D-073: every identity key this device's own discovery has resolved, regardless of
    // the BLE address it was seen at; see HandshakeIdentity.
    private val resolvedIdentityPublicKeys: () -> Collection<String>,
    private val scope: CoroutineScope,
    private val sendToDevice: (device: BluetoothDevice, bytes: ByteArray) -> Unit
) {
    private val cryptoService = CryptoService()

    private data class Session(
        val sessionKey: SecretKey,
        val peerPublicKey: String,
        val relayGossipSession: RelayGossipSession
    )

    // Keyed by device address: a connection's whole point, per docs/04 §8, is that a
    // session key lives only as long as the connection does; nothing here is persisted.
    private val sessionsByDeviceAddress = ConcurrentHashMap<String, Session>()

    fun onWrite(device: BluetoothDevice, value: ByteArray) {
        when (val frame = ChatFrame.decode(value)) {
            is ChatFrame.Handshake -> handleHandshake(device, frame)
            is ChatFrame.EncryptedMessage -> handleMessage(device, frame)
            is ChatFrame.EncryptedAck -> handleAck(device, frame)
            is ChatFrame.EncryptedRelayInventory -> sessionsByDeviceAddress[device.address]?.relayGossipSession?.handleInventory(frame)
            is ChatFrame.EncryptedRelayRequest -> sessionsByDeviceAddress[device.address]?.relayGossipSession?.handleRequest(frame)
            is ChatFrame.EncryptedRelayPush -> sessionsByDeviceAddress[device.address]?.relayGossipSession?.handlePush(frame)
            is ChatFrame.EncryptedAttachmentOffer -> handleAttachmentOffer(device, frame)
            // This side only ever sends offers of its own from a ChatConnection, never
            // from here (docs/08's asymmetry note); a response arriving at the peripheral
            // side would mean the peer's central-role code has a bug.
            is ChatFrame.EncryptedAttachmentResponse -> BeaconLog.w(TAG, "Unexpected attachment response on an incoming connection")
            null -> BeaconLog.w(TAG, "Unrecognized or malformed frame from ${device.address}")
        }
    }

    fun onDeviceDisconnected(device: BluetoothDevice) {
        sessionsByDeviceAddress.remove(device.address)
    }

    // D-073 (replacing D-018's address lookup): the frame names who it claims to be, and
    // that claim is accepted only for a key this device's own discovery already resolved;
    // the signature check below is what proves the claim. The address is used only to
    // route replies on this connection, never to decide identity: real phones connect
    // from a different address than they advertise from.
    private fun handleHandshake(device: BluetoothDevice, frame: ChatFrame.Handshake) {
        val peerPublicKey = HandshakeIdentity.acceptedKey(frame.identityPublicKey, resolvedIdentityPublicKeys())
        if (peerPublicKey == null) {
            BeaconLog.w(TAG, "Handshake from ${device.address} claims an identity this device hasn't discovered, failing per docs/04 §6")
            return
        }

        val peerEphemeralPublicKey = try {
            cryptoService.decodeAndVerifyEphemeralPublicKey(peerPublicKey, frame.ephemeralPublicKey, frame.signature)
        } catch (e: Exception) {
            BeaconLog.w(TAG, "Malformed handshake key from ${device.address}", e)
            null
        }
        if (peerEphemeralPublicKey == null) {
            BeaconLog.w(TAG, "Handshake signature verification failed for ${device.address}")
            return
        }

        val ourEphemeralKeyPair = cryptoService.generateEphemeralKeyPair()
        val sessionKey = cryptoService.deriveSessionKey(ourEphemeralKeyPair.private, peerEphemeralPublicKey)
        val relayGossipSession = RelayGossipSession(
            identity = identity,
            conversationRepository = conversationRepository,
            messageRepository = messageRepository,
            peerRepository = peerRepository,
            relayEnvelopeRepository = relayEnvelopeRepository,
            sessionKey = sessionKey,
            scope = scope,
            sendFrame = { frame -> sendToDevice(device, frame.encode()) }
        )
        sessionsByDeviceAddress[device.address] = Session(sessionKey, peerPublicKey, relayGossipSession)

        val ourSignature = cryptoService.signEphemeralPublicKey(identity.keystoreAlias, ourEphemeralKeyPair.public)
        val response = ChatFrame.Handshake(ourEphemeralKeyPair.public.encoded, ourSignature, identity.publicKey)
        sendToDevice(device, response.encode())

        // docs/07 §8: symmetric with ChatConnection's own post-READY gossip kickoff.
        relayGossipSession.start()
    }

    private fun handleMessage(device: BluetoothDevice, frame: ChatFrame.EncryptedMessage) {
        val session = sessionsByDeviceAddress[device.address] ?: run {
            BeaconLog.w(TAG, "Message from ${device.address} with no completed handshake, dropping")
            return
        }
        val plaintext = decryptOrNull(session.sessionKey, frame.payload) ?: return
        val (messageId, content) = ChatMessagePlaintext.decodeMessage(plaintext)

        scope.launch {
            val conversation = conversationRepository.getOrCreate(session.peerPublicKey)
            messageRepository.receiveIncoming(conversation.id, messageId, content)

            val ackPayload = cryptoService.encrypt(session.sessionKey, ChatMessagePlaintext.encodeAck(messageId))
            sendToDevice(device, ChatFrame.EncryptedAck(ackPayload).encode())
        }
    }

    // D-043: auto-accept, no user prompt, the same trust posture the app already takes
    // for incoming text messages (never a confirmation dialog). D-078: accepting means
    // hosting a Wi-Fi Direct group first and answering with its credentials; the only
    // reason to decline is this device being unable to host one.
    private fun handleAttachmentOffer(device: BluetoothDevice, frame: ChatFrame.EncryptedAttachmentOffer) {
        val session = sessionsByDeviceAddress[device.address] ?: run {
            BeaconLog.w(TAG, "Attachment offer from ${device.address} with no completed handshake, dropping")
            return
        }
        val plaintext = decryptOrNull(session.sessionKey, frame.payload) ?: return
        val offer = AttachmentFramePlaintext.decodeOffer(plaintext) ?: run {
            BeaconLog.w(TAG, "Malformed attachment offer from ${device.address}")
            return
        }

        scope.launch {
            val conversation = conversationRepository.getOrCreate(session.peerPublicKey)
            val destinationFile = File(context.filesDir, "attachments/${offer.messageId}")
            val message = messageRepository.receiveIncomingAttachmentOffer(
                conversationId = conversation.id,
                messageId = offer.messageId,
                fileName = offer.fileName,
                mimeType = offer.mimeType,
                sizeBytes = offer.sizeBytes,
                contentHash = offer.contentHash,
                localPath = destinationFile.absolutePath
            )

            val wifiDirectFileTransfer = WifiDirectFileTransfer(context)
            val group = wifiDirectFileTransfer.hostGroup()

            val response = AttachmentResponse(offer.messageId, group != null, group)
            val responsePayload = cryptoService.encrypt(session.sessionKey, AttachmentFramePlaintext.encodeResponse(response))
            sendToDevice(device, ChatFrame.EncryptedAttachmentResponse(responsePayload).encode())

            if (group == null) {
                messageRepository.markAttachmentState(message, AttachmentState.FAILED)
                return@launch
            }

            messageRepository.markAttachmentState(message, AttachmentState.TRANSFERRING)
            destinationFile.parentFile?.mkdirs()
            val received = wifiDirectFileTransfer.receive(
                sessionKey = session.sessionKey,
                destinationFile = destinationFile,
                expectedSizeBytes = offer.sizeBytes,
                expectedHash = offer.contentHash
            )
            messageRepository.markAttachmentState(message, if (received) AttachmentState.RECEIVED else AttachmentState.FAILED)
        }
    }

    private fun handleAck(device: BluetoothDevice, frame: ChatFrame.EncryptedAck) {
        val session = sessionsByDeviceAddress[device.address] ?: run {
            BeaconLog.w(TAG, "Ack from ${device.address} with no completed handshake, dropping")
            return
        }
        val plaintext = decryptOrNull(session.sessionKey, frame.payload) ?: return
        val messageId = ChatMessagePlaintext.decodeAck(plaintext)

        scope.launch {
            messageRepository.getById(messageId)?.let { messageRepository.markDelivered(it) }
        }
    }

    // Decryption failing (wrong/no session key, tampered payload) is expected, recoverable
    // input handling here, not a bug; see CryptoService.decrypt's walkthrough.
    private fun decryptOrNull(sessionKey: SecretKey, payload: ByteArray): ByteArray? =
        try {
            cryptoService.decrypt(sessionKey, payload)
        } catch (e: Exception) {
            BeaconLog.w(TAG, "Decryption failed", e)
            null
        }

    private companion object {
        const val TAG = "ChatGattServer"
    }
}
