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
import com.beacon.data.partialAttachmentPath
import com.beacon.wifidirect.WifiDirectFileTransfer
import com.beacon.wifidirect.WifiDirectTransferGate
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

    // D-106: false when the frame needs a session this server doesn't have (it restarted
    // while the other phone's link stayed up). BlePeripheralRole then answers the write
    // with SESSION_UNKNOWN_STATUS, so the sender reconnects instead of writing into a
    // session that's gone, each write looking sent and never answered.
    fun onWrite(device: BluetoothDevice, value: ByteArray): Boolean {
        val frame = ChatFrame.decode(value)
        if (frame != null && frame !is ChatFrame.Handshake && !sessionsByDeviceAddress.containsKey(device.address)) {
            BeaconLog.w(TAG, "Frame from ${device.address} with no completed handshake; asking it to reconnect")
            return false
        }
        when (frame) {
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
        return true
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
    // hosting a Wi-Fi Direct group first and answering with its credentials. D-103: the
    // reasons to decline are this device being unable to host one, or already busy with
    // a Wi-Fi Direct transfer.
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
            // D-103: one Wi-Fi Direct transfer at a time on this phone. Busy (a photo of
            // our own going out, or another arriving): say no at once, without adding a
            // row or touching the group that's up. The sender's open chat offers it again.
            if (!WifiDirectTransferGate.tryClaim(offer.messageId)) {
                BeaconLog.w(TAG, "Declining an attachment offer: a Wi-Fi Direct transfer is already under way")
                val declined = AttachmentResponse(offer.messageId, false, null)
                val declinedPayload = cryptoService.encrypt(session.sessionKey, AttachmentFramePlaintext.encodeResponse(declined))
                sendToDevice(device, ChatFrame.EncryptedAttachmentResponse(declinedPayload).encode())
                return@launch
            }
            try {
                receiveAttachment(device, session, offer)
            } finally {
                WifiDirectTransferGate.release(offer.messageId)
            }
        }
    }

    // Holds this phone's Wi-Fi Direct slot (D-103) for its whole run; the caller releases it.
    private suspend fun receiveAttachment(device: BluetoothDevice, session: Session, offer: AttachmentOffer) {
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

        // D-102: the sender offers a photo again when its earlier try failed on its
        // side, which can happen even after the file got here (its confirmation was
        // lost). The transfer is accepted again so the sender can finish, but this
        // phone's copy keeps saying Received whatever the second try does.
        val alreadyReceived = message.attachmentState == AttachmentState.RECEIVED

        val wifiDirectFileTransfer = WifiDirectFileTransfer(context)
        val group = wifiDirectFileTransfer.hostGroup()

        val response = AttachmentResponse(offer.messageId, group != null, group)
        val responsePayload = cryptoService.encrypt(session.sessionKey, AttachmentFramePlaintext.encodeResponse(response))
        sendToDevice(device, ChatFrame.EncryptedAttachmentResponse(responsePayload).encode())

        if (group == null) {
            if (!alreadyReceived) messageRepository.markAttachmentState(message, AttachmentState.FAILED)
            return
        }

        val transferring = if (alreadyReceived) {
            message
        } else {
            messageRepository.markAttachmentState(message, AttachmentState.TRANSFERRING)
        }
        destinationFile.parentFile?.mkdirs()
        // D-102: written beside the real path and moved there only once complete.
        val partialFile = File(partialAttachmentPath(destinationFile.absolutePath))
        val received = wifiDirectFileTransfer.receive(
            sessionKey = session.sessionKey,
            destinationFile = partialFile,
            expectedSizeBytes = offer.sizeBytes,
            expectedHash = offer.contentHash
        ) && moveIntoPlace(partialFile, destinationFile)
        when {
            received -> messageRepository.markAttachmentState(transferring, AttachmentState.RECEIVED)
            !alreadyReceived -> messageRepository.markAttachmentState(transferring, AttachmentState.FAILED)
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

    // D-102: the finished download takes the real path, replacing any earlier copy. Both
    // are in the same folder, so this is a rename; the copy is only a fallback.
    private fun moveIntoPlace(partialFile: File, destinationFile: File): Boolean {
        if (partialFile.renameTo(destinationFile)) return true
        return try {
            partialFile.copyTo(destinationFile, overwrite = true)
            partialFile.delete()
            true
        } catch (e: Exception) {
            BeaconLog.w(TAG, "Couldn't move a received attachment into place", e)
            partialFile.delete()
            false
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
