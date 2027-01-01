package com.beacon.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.beacon.diagnostics.BeaconLog
import com.beacon.crypto.ChatMessagePlaintext
import com.beacon.crypto.CryptoService
import com.beacon.data.ConversationRepository
import com.beacon.data.Identity
import com.beacon.data.IncomingPolicy
import com.beacon.data.Message
import com.beacon.data.MessageRepository
import com.beacon.data.MessageStatus
import com.beacon.data.PeerRepository
import com.beacon.data.RelayEnvelopeRepository
import com.beacon.voice.VoiceNotes
import com.beacon.voice.isVoiceNote
import com.beacon.wifidirect.WifiDirectFileTransfer
import com.beacon.wifidirect.WifiDirectTransferGate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.security.KeyPair
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKey

private const val REQUESTED_MTU = 517

// D-074: from sending our handshake to receiving the peer's. A healthy exchange is one
// write and one notification on an already-open link, well under a second; ten seconds
// is generous margin, and still shorter than the coordinators' own 30s overall
// connect-and-handshake budget, so they see FAILED rather than running out the clock.
// Provisional, like docs/05's other timing constants, until real-device data says otherwise.
private const val HANDSHAKE_RESPONSE_TIMEOUT_MS = 10_000L

// D-103: how long an attachment waits for this phone's one Wi-Fi Direct slot. A transfer
// in the other direction ends within WifiDirectFileTransfer's own timeouts; past this the
// attachment is marked Failed and the open chat offers it again later (D-102).
private const val GATE_WAIT_MS = 3 * 60_000L
private const val GATE_POLL_MS = 1_000L
// D-103: from sending an offer to its answer. The receiver first hosts a group, which can
// take up to 30 s (WifiDirectFileTransfer's CONNECTION_TIMEOUT_MS), so this leaves margin.
private const val OFFER_RESPONSE_TIMEOUT_MS = 45_000L
// D-116: how long one voice note frame may take to be written. A 16 KB part is about 33
// chunk writes, a few seconds even on a slow link, plus whatever was queued ahead of it.
private const val VOICE_NOTE_FRAME_TIMEOUT_MS = 20_000L
// D-116: from the last part written to the other phone's ack, which it sends once the
// note has checked out. Past this the note is Failed, and the open chat sends it again.
private const val VOICE_NOTE_ACK_TIMEOUT_MS = 20_000L
private const val VOICE_NOTE_ACK_POLL_MS = 300L

enum class ChatConnectionState { CONNECTING, HANDSHAKING, READY, FAILED, DISCONNECTED }

private sealed class PendingWrite {
    data class Handshake(val bytes: ByteArray) : PendingWrite()
    data class OutgoingMessage(val message: Message, val bytes: ByteArray) : PendingWrite()
    data class Ack(val bytes: ByteArray) : PendingWrite()
    // Relay gossip frames (docs/07 §8): no Message to track completion against, unlike
    // OutgoingMessage, a relay frame's own retry/dedup already lives one layer up, in the
    // next gossip round rather than this connection's write queue.
    data class Relay(val bytes: ByteArray) : PendingWrite()
    // Milestone 7: an attachment offer, same "no Message-tracked completion" reasoning
    // as Relay above, offer delivery/failure is decided by the response frame, not by
    // whether this particular GATT write itself succeeded.
    data class AttachmentOfferWrite(val bytes: ByteArray) : PendingWrite()
    // D-116: a voice note's start or part frame. The sender waits on `written` before
    // queueing the next part, so other frames can go in between.
    data class VoiceNoteFrame(val bytes: ByteArray, val written: CompletableDeferred<Boolean>) : PendingWrite()
    // D-118: "typing…" or "recording audio…", or that it stopped. Nothing to track: a
    // lost one is put right by the next, or by the receiver's expiry.
    data class Activity(val bytes: ByteArray) : PendingWrite()
}

/**
 * The central side of one open chat (docs/04 §5): connects to a peer's peripheral,
 * negotiates a larger MTU before anything else (D-017), performs the signed handshake
 * (D-013/D-014), then sends/receives encrypted messages and acks over that one
 * connection until it's closed. One instance per open chat screen, a "session" in
 * docs/04 §8's sense.
 */
@SuppressLint("MissingPermission")
class ChatConnection(
    private val context: Context,
    private val identity: Identity,
    private val peerPublicKey: String,
    private val conversationId: String,
    private val conversationRepository: ConversationRepository,
    private val messageRepository: MessageRepository,
    private val peerRepository: PeerRepository,
    private val relayEnvelopeRepository: RelayEnvelopeRepository,
    private val scope: CoroutineScope
) {
    private val cryptoService = CryptoService()

    private val _state = MutableStateFlow(ChatConnectionState.CONNECTING)
    val state: StateFlow<ChatConnectionState> = _state

    private var gatt: BluetoothGatt? = null
    private var rxCharacteristic: BluetoothGattCharacteristic? = null
    private var ourEphemeralKeyPair: KeyPair? = null
    private var sessionKey: SecretKey? = null

    // Built once the handshake completes (docs/07 §8); relay gossip is additive to the
    // direct chat this connection exists for, never a replacement for it.
    private var relayGossipSession: RelayGossipSession? = null

    private var handshakeTimeoutJob: Job? = null

    // Milestone 7: this connection only ever sends offers (via ChatScreen tapping attach)
    // and receives responses to them, never the reverse (docs/08's own note on this
    // asymmetry: an offer from the peer always arrives at this device's ChatGattServer,
    // over a separate BLE link, never here). Keyed by messageId so a response can find
    // the Message/file it belongs to.
    private val pendingOutgoingAttachments = ConcurrentHashMap<String, Message>()

    // D-116: one voice note goes out at a time on this link; a second waits its turn.
    private val voiceNoteMutex = Mutex()
    // D-116: notes being sent or waiting for their ack. A note recorded while connected is
    // sent at once, and the open chat's resend loop can find it still Sending; without
    // this it would wait its turn and then send the whole note a second time.
    private val voiceNotesInProgress: MutableSet<String> = ConcurrentHashMap.newKeySet()

    // A GATT connection only allows one write in flight at a time; RX carries three
    // different frame kinds (handshake, messages, acks), so they're queued and sent one
    // at a time rather than risking overlapping writeCharacteristic calls.
    private val writeQueue = ArrayDeque<PendingWrite>()
    private var writeInFlight: PendingWrite? = null
    // D-100: the pieces of writeInFlight still to go. A frame now goes as one or more GATT
    // writes, each no bigger than this link's MTU allows; the frame counts as written only
    // once its last piece is.
    private val inFlightChunks = ArrayDeque<ByteArray>()
    private var maxValueBytes = DEFAULT_MAX_VALUE_BYTES
    // D-100: the write queue is touched from coroutines (sends) and from GATT callbacks on
    // a Binder thread (write completions), so every change to it goes through this lock.
    private val writeLock = Any()
    // D-100: notifications from the peer's GATT server arrive in pieces too.
    private val reassembler = FrameReassembler()

    // D-109: Bluetooth turned off ends this link, but Android often sends no disconnect
    // callback for it. The chat then still said READY: a text went into a link that was
    // gone (one tick), a photo could still be attached and offered, and ChatScreen kept
    // waiting for the link to end, so it never reconnected once Bluetooth was back, and
    // the background retry stayed out of its way (D-024). Listening for the adapter
    // itself ends the link for certain.
    private val appContext = context.applicationContext
    private var bluetoothReceiverRegistered = false
    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> onBluetoothOff()
            }
        }
    }

    fun connect(device: BluetoothDevice) {
        _state.value = ChatConnectionState.CONNECTING
        if (!bluetoothReceiverRegistered) {
            ContextCompat.registerReceiver(
                appContext,
                bluetoothStateReceiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            bluetoothReceiverRegistered = true
        }
        gatt = device.connectGatt(context, false, gattCallback)
    }

    // D-109: the same ending as any other failure: what was waiting to be written goes to
    // the usual retry path, the state says FAILED, and whoever holds this connection
    // calls disconnect() as it does for every finished link.
    private fun onBluetoothOff() {
        if (_state.value == ChatConnectionState.FAILED || _state.value == ChatConnectionState.DISCONNECTED) return
        BeaconLog.w(TAG, "Bluetooth turned off; ending this link")
        handshakeTimeoutJob?.cancel()
        sessionKey = null
        synchronized(writeLock) { abandonWrites() }
        _state.value = ChatConnectionState.FAILED
    }

    fun disconnect() {
        if (bluetoothReceiverRegistered) {
            bluetoothReceiverRegistered = false
            try {
                appContext.unregisterReceiver(bluetoothStateReceiver)
            } catch (e: IllegalArgumentException) {
                // Already gone; nothing to undo.
            }
        }
        handshakeTimeoutJob?.cancel()
        handshakeTimeoutJob = null
        gatt?.disconnect()
        gatt?.close()
        gatt = null
        rxCharacteristic = null
        sessionKey = null
        ourEphemeralKeyPair = null
        relayGossipSession = null
        // D-102: an offer the peer never answered can't be answered now; without this the
        // photo said Sending until the app restarted, and was never offered again.
        // NonCancellable: this often runs as the chat screen is closing.
        val unanswered = pendingOutgoingAttachments.values.toList()
        pendingOutgoingAttachments.clear()
        // D-103: and each gives back the phone's one Wi-Fi Direct slot.
        unanswered.forEach { WifiDirectTransferGate.release(it.id) }
        if (unanswered.isNotEmpty()) {
            scope.launch(NonCancellable) { unanswered.forEach { messageRepository.markFailed(it) } }
        }
        synchronized(writeLock) {
            // D-116: a voice note waiting on one of its frames hears that it won't go.
            (listOfNotNull(writeInFlight) + writeQueue).forEach { (it as? PendingWrite.VoiceNoteFrame)?.written?.complete(false) }
            writeQueue.clear()
            writeInFlight = null
            inFlightChunks.clear()
        }
        reassembler.reset()
    }

    suspend fun sendMessage(message: Message) {
        val key = sessionKey
        if (key == null) {
            // Deliberately no queue-until-ready here: a send attempted before the
            // handshake completes doesn't retry in place, it's handed to the same
            // schedule/backoff path as any other failure (D-025); MessageRetryCoordinator
            // is what actually resends once the peer is seen again.
            messageRepository.scheduleRetry(message)
            return
        }
        val payload = cryptoService.encrypt(key, ChatMessagePlaintext.encodeMessage(message.id, message.content))
        enqueueWrite(PendingWrite.OutgoingMessage(message, ChatFrame.EncryptedMessage(payload).encode()))
    }

    // docs/08 §3, D-078: the offer carries only the file's metadata; the receiver answers
    // with the credentials of a Wi-Fi Direct group it hosts, and this side joins it, all
    // after BLE has already authenticated who's asking. No queue-until-ready here either, same reasoning as
    // sendMessage: attempted before READY, it just fails, ChatScreen already gates the
    // attach button on connectionState per docs/08 §10.
    suspend fun sendAttachment(message: Message) {
        // D-116: a voice note goes over this Bluetooth link instead of Wi-Fi Direct.
        if (message.isVoiceNote()) {
            sendVoiceNote(message)
            return
        }
        val key = sessionKey ?: run {
            messageRepository.markFailed(message)
            return
        }
        if (!WifiDirectFileTransfer.isSupported()) {
            messageRepository.markFailed(message)
            return
        }
        // D-103: one Wi-Fi Direct transfer at a time on this phone, either direction. If
        // one is under way (a photo arriving, or another being sent), this waits for it,
        // still showing the clock, rather than tearing its group down.
        // Logged when it has to wait, so a photo sitting on the clock shows why.
        if (WifiDirectTransferGate.isBusy()) BeaconLog.w(TAG, "Wi-Fi Direct is busy with another transfer; the attachment waits for it")
        val claimed = withTimeoutOrNull(GATE_WAIT_MS) {
            while (!WifiDirectTransferGate.tryClaim(message.id)) delay(GATE_POLL_MS)
            true
        } == true
        if (!claimed) {
            BeaconLog.w(TAG, "Wi-Fi Direct stayed busy; not offering the attachment this time")
            messageRepository.markFailed(message)
            return
        }
        // The link may have dropped while waiting.
        if (sessionKey !== key) {
            WifiDirectTransferGate.release(message.id)
            messageRepository.markFailed(message)
            return
        }
        // D-110: two tries of one photo can overlap (the person picks it as the chat
        // connects, and the resend loop finds it waiting). The second waits for the slot;
        // by then the first may have delivered it, and offering it again would only send
        // the whole file twice.
        if (messageRepository.getById(message.id)?.status == MessageStatus.DELIVERED) {
            WifiDirectTransferGate.release(message.id)
            return
        }
        val offer = AttachmentOffer(
            messageId = message.id,
            fileName = message.attachmentFileName ?: "",
            mimeType = message.attachmentMimeType ?: "application/octet-stream",
            sizeBytes = message.attachmentSizeBytes ?: 0L,
            contentHash = message.attachmentContentHash ?: ByteArray(0)
        )
        pendingOutgoingAttachments[message.id] = message
        val payload = cryptoService.encrypt(key, AttachmentFramePlaintext.encodeOffer(offer))
        enqueueWrite(PendingWrite.AttachmentOfferWrite(ChatFrame.EncryptedAttachmentOffer(payload).encode()))
        // D-103: an offer the peer never answers (the offer or its answer lost on the way)
        // used to leave the photo on the clock for as long as the link lasted.
        scope.launch {
            delay(OFFER_RESPONSE_TIMEOUT_MS)
            if (pendingOutgoingAttachments.remove(message.id) != null) {
                BeaconLog.w(TAG, "No answer to an attachment offer within ${OFFER_RESPONSE_TIMEOUT_MS}ms")
                WifiDirectTransferGate.release(message.id)
                messageRepository.markFailed(message)
            }
        }
    }

    // D-118: tells the other phone you're typing or recording (null: stopped). Only over a
    // live link; with none it's simply not said. OutgoingActivity decides when.
    fun sendActivity(activity: ChatActivity?) {
        val key = sessionKey ?: return
        val payload = cryptoService.encrypt(key, ChatActivityPlaintext.encode(activity))
        enqueueWrite(PendingWrite.Activity(ChatFrame.EncryptedActivity(payload).encode()))
    }

    // D-116: the start frame, then each 16 KB part, each queued once the one before it has
    // been written. One tick once the last part is written, two once the other phone acks
    // the whole, hash-checked note. A link that ends part way leaves it Failed, and the
    // open chat sends it again from the start when it next connects (resendFailedAttachments).
    private suspend fun sendVoiceNote(message: Message) {
        if (!voiceNotesInProgress.add(message.id)) return
        var finished = false
        try {
            val written = voiceNoteMutex.withLock { writeVoiceNote(message) }
            if (written) awaitVoiceNoteAck(message)
            finished = true
        } finally {
            voiceNotesInProgress.remove(message.id)
            // The chat closed part way (its scope was cancelled): not left on the clock.
            if (!finished) withContext(NonCancellable) { messageRepository.markFailed(message) }
        }
    }

    // True once every part is written; false (with the note marked Failed, or already
    // Delivered) otherwise.
    private suspend fun writeVoiceNote(message: Message): Boolean {
        val key = sessionKey ?: run {
            messageRepository.markFailed(message)
            return false
        }
        // Two tries can overlap (sent as it was recorded, and found by the resend loop).
        if (messageRepository.getById(message.id)?.status == MessageStatus.DELIVERED) return false
        val bytes = withContext(Dispatchers.IO) {
            message.attachmentLocalPath?.let(::File)?.takeIf { it.isFile }?.readBytes()
        }
        if (bytes == null || bytes.isEmpty() || bytes.size > VoiceNotes.MAX_BYTES) {
            BeaconLog.w(TAG, "Voice note file is missing or too large; not sending it")
            messageRepository.markFailed(message)
            return false
        }
        val parts = VoiceNoteParts.split(bytes)
        val start = VoiceNoteStart(
            messageId = message.id,
            fileName = message.attachmentFileName ?: "",
            mimeType = message.attachmentMimeType ?: "",
            sizeBytes = bytes.size.toLong(),
            contentHash = sha256(bytes),
            partCount = parts.size
        )
        val startedAt = SystemClock.elapsedRealtime()
        // D-116: a shorter connection interval while the note goes, for speed; back to
        // the default afterwards, since it costs battery on both phones.
        gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        try {
            if (!writeVoiceNoteFrame(key, ChatFrame.EncryptedVoiceNoteStart(cryptoService.encrypt(key, VoiceNoteFramePlaintext.encodeStart(start))))) {
                return voiceNoteWriteFailed(message)
            }
            parts.forEachIndexed { index, data ->
                // The other phone already had it (an earlier try's ack was lost) and has
                // just acked again: the rest would only be thrown away there.
                if (messageRepository.getById(message.id)?.status == MessageStatus.DELIVERED) return false
                val part = VoiceNotePart(message.id, index, data)
                if (!writeVoiceNoteFrame(key, ChatFrame.EncryptedVoiceNotePart(cryptoService.encrypt(key, VoiceNoteFramePlaintext.encodePart(part))))) {
                    return voiceNoteWriteFailed(message)
                }
            }
        } finally {
            gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)
        }
        // D-116: the measurement docs/18 §7 asks for, read off Diagnostics on either phone.
        val elapsedMs = (SystemClock.elapsedRealtime() - startedAt).coerceAtLeast(1)
        val kbPerSecond = bytes.size / 1024.0 / (elapsedMs / 1000.0)
        BeaconLog.d(TAG, "Voice note sent: ${bytes.size} bytes in ${parts.size} parts, ${elapsedMs} ms (${String.format(Locale.US, "%.1f", kbPerSecond)} KB/s)")
        messageRepository.markSent(message)
        return true
    }

    private suspend fun voiceNoteWriteFailed(message: Message): Boolean {
        BeaconLog.w(TAG, "A voice note frame wasn't written; the note will be sent again")
        messageRepository.markFailed(message)
        return false
    }

    private suspend fun writeVoiceNoteFrame(key: SecretKey, frame: ChatFrame): Boolean {
        if (sessionKey !== key) return false
        val written = CompletableDeferred<Boolean>()
        enqueueWrite(PendingWrite.VoiceNoteFrame(frame.encode(), written))
        return withTimeoutOrNull(VOICE_NOTE_FRAME_TIMEOUT_MS) { written.await() } == true
    }

    // The ack itself marks the note Delivered (handleAck); this only gives up on it.
    private suspend fun awaitVoiceNoteAck(message: Message) {
        val delivered = withTimeoutOrNull(VOICE_NOTE_ACK_TIMEOUT_MS) {
            while (messageRepository.getById(message.id)?.status != MessageStatus.DELIVERED) delay(VOICE_NOTE_ACK_POLL_MS)
            true
        } == true
        if (!delivered) {
            BeaconLog.w(TAG, "No confirmation for a voice note within ${VOICE_NOTE_ACK_TIMEOUT_MS}ms")
            messageRepository.markFailed(message)
        }
    }

    private fun handleAttachmentResponse(frame: ChatFrame.EncryptedAttachmentResponse) {
        val key = sessionKey ?: return
        val plaintext = decryptOrNull(key, frame.payload) ?: return
        val response = AttachmentFramePlaintext.decodeResponse(plaintext) ?: return
        val message = pendingOutgoingAttachments.remove(response.messageId) ?: return

        scope.launch {
            // D-103: the slot claimed in sendAttachment is given back however this ends.
            try {
                val group = response.group
                if (!response.accepted || group == null) {
                    // Declined: the other phone was busy with a transfer of its own (D-103)
                    // or couldn't host a group. The open chat offers it again (D-102).
                    // Logged so a photo that keeps going back to the clock can be traced
                    // from this side; before, a decline left nothing in this phone's log.
                    BeaconLog.w(TAG, "The other phone declined an attachment offer (busy, or couldn't host a Wi-Fi Direct group)")
                    withContext(NonCancellable) { messageRepository.markFailed(message) }
                    return@launch
                }
                // D-083: Sent while the file is moving; Delivered only once the receiver has
                // confirmed it got the whole file and its hash matched (D-080). Before this,
                // the message was marked Delivered as soon as the offer was answered, and the
                // chat row showed this device's own LOCAL copy as "Sent" whatever happened.
                val sent = messageRepository.markSent(message)
                val path = message.attachmentLocalPath
                val success = path != null && WifiDirectFileTransfer(context).send(group, key, File(path))
                // D-102: recorded even if the chat closed during the transfer, so the photo
                // isn't left saying Sent with nothing left to finish or resend it.
                withContext(NonCancellable) {
                    if (success) messageRepository.markDelivered(sent) else messageRepository.markFailed(sent)
                }
            } finally {
                WifiDirectTransferGate.release(message.id)
            }
        }
    }

    private fun enqueueWrite(write: PendingWrite) {
        synchronized(writeLock) {
            writeQueue.addLast(write)
            if (writeInFlight == null) processNextWrite()
        }
    }

    // Called with writeLock held.
    private fun processNextWrite() {
        val next = writeQueue.removeFirstOrNull() ?: return
        if (rxCharacteristic == null) {
            failPendingWrite(next)
            processNextWrite()
            return
        }
        writeInFlight = next
        val bytes = when (next) {
            is PendingWrite.Handshake -> next.bytes
            is PendingWrite.OutgoingMessage -> next.bytes
            is PendingWrite.Ack -> next.bytes
            is PendingWrite.Relay -> next.bytes
            is PendingWrite.AttachmentOfferWrite -> next.bytes
            is PendingWrite.VoiceNoteFrame -> next.bytes
            is PendingWrite.Activity -> next.bytes
        }
        inFlightChunks.clear()
        inFlightChunks.addAll(FrameChunks.split(bytes, maxValueBytes))
        writeNextChunk()
    }

    // Called with writeLock held. D-100: writeCharacteristic returning false means the
    // write never started and no callback will follow; before this its result was
    // ignored, which would have stalled the whole queue behind it.
    @Suppress("DEPRECATION")
    private fun writeNextChunk() {
        val chunk = inFlightChunks.removeFirstOrNull() ?: return
        val characteristic = rxCharacteristic
        val started = if (characteristic == null) {
            false
        } else {
            characteristic.setValue(chunk)
            gatt?.writeCharacteristic(characteristic) == true
        }
        if (!started) {
            // D-109: with one write in flight at a time, a write that won't start means the
            // link is gone, not busy. On the S22 a link left over from Bluetooth being off
            // refused every write for an hour while the chat still said connected. End it,
            // so the chat reconnects and resends, instead of trying the next write the same way.
            BeaconLog.w(TAG, "A write to the peer didn't start; ending this link")
            abandonWrites()
            sessionKey = null
            _state.value = ChatConnectionState.FAILED
            gatt?.disconnect()
        }
    }

    // Called with writeLock held: what's in flight and queued goes to the retry path, and
    // nothing more is written on this link.
    private fun abandonWrites() {
        writeInFlight?.let(::failPendingWrite)
        writeQueue.forEach(::failPendingWrite)
        writeInFlight = null
        inFlightChunks.clear()
        writeQueue.clear()
    }

    // Called with writeLock held: the frame in flight is done, one way or the other.
    private fun finishWriteInFlight(success: Boolean) {
        val completed = writeInFlight
        writeInFlight = null
        inFlightChunks.clear()
        if (completed is PendingWrite.VoiceNoteFrame) completed.written.complete(success)
        if (completed is PendingWrite.OutgoingMessage) {
            scope.launch {
                if (success) {
                    messageRepository.markSent(completed.message)
                } else {
                    messageRepository.scheduleRetry(completed.message)
                }
            }
        }
        processNextWrite()
    }

    // D-106: the same as every other failure path here: FAILED first, then disconnect, so
    // the DISCONNECTED callback that follows doesn't hide the failure from ChatScreen.
    private fun failAndDisconnect(gatt: BluetoothGatt) {
        sessionKey = null
        _state.value = ChatConnectionState.FAILED
        gatt.disconnect()
    }

    private fun failPendingWrite(write: PendingWrite) {
        if (write is PendingWrite.VoiceNoteFrame) write.written.complete(false)
        if (write is PendingWrite.OutgoingMessage) {
            scope.launch { messageRepository.scheduleRetry(write.message) }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> gatt.requestMtu(REQUESTED_MTU)
                BluetoothProfile.STATE_DISCONNECTED -> {
                    sessionKey = null
                    handshakeTimeoutJob?.cancel()
                    // D-074: every failure path in this class sets FAILED and then
                    // disconnects, so this callback often arrives right after a FAILED;
                    // overwriting it would hide the failure
                    // from ChatScreen ("Disconnected" instead of "Connection failed") and
                    // could let a coordinator waiting for READY-or-FAILED miss it entirely.
                    if (_state.value != ChatConnectionState.FAILED) {
                        _state.value = ChatConnectionState.DISCONNECTED
                    }
                    gatt.close()
                }
            }
        }

        override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
            // D-017's required failure path: a device that won't negotiate a usable MTU
            // fails cleanly here rather than attempting a handshake write that would
            // silently be truncated.
            if (status != BluetoothGatt.GATT_SUCCESS) {
                BeaconLog.w(TAG, "MTU negotiation failed, status $status")
                _state.value = ChatConnectionState.FAILED
                gatt.disconnect()
                return
            }
            // D-100: frames are cut into pieces that fit this link's MTU.
            synchronized(writeLock) { maxValueBytes = FrameChunks.maxValueBytesForMtu(mtu) }
            gatt.discoverServices()
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) {
                _state.value = ChatConnectionState.FAILED
                gatt.disconnect()
                return
            }
            val service = gatt.getService(BeaconGattProfile.MESSAGING_SERVICE_UUID)
            val rx = service?.getCharacteristic(BeaconGattProfile.RX_CHARACTERISTIC_UUID)
            val tx = service?.getCharacteristic(BeaconGattProfile.TX_CHARACTERISTIC_UUID)
            val cccd = tx?.getDescriptor(BeaconGattProfile.CLIENT_CHARACTERISTIC_CONFIG_UUID)
            if (rx == null || tx == null || cccd == null) {
                BeaconLog.w(TAG, "Peer is missing the messaging service or its notification descriptor")
                _state.value = ChatConnectionState.FAILED
                gatt.disconnect()
                return
            }
            rxCharacteristic = rx

            // Subscribing before sending anything is required, not optional: a notify
            // to a device that hasn't enabled this yet silently goes nowhere (see
            // BlePeripheralRole's sendToDevice), so the handshake can't be sent until
            // this completes (onDescriptorWrite, below).
            gatt.setCharacteristicNotification(tx, true)
            @Suppress("DEPRECATION")
            cccd.setValue(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(cccd)
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            if (descriptor.uuid != BeaconGattProfile.CLIENT_CHARACTERISTIC_CONFIG_UUID) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                BeaconLog.w(TAG, "Failed to subscribe to TX notifications, status $status")
                _state.value = ChatConnectionState.FAILED
                gatt.disconnect()
                return
            }
            sendHandshake()
        }

        // This 3-arg overload alone covers minSdk 26-34, same reasoning as
        // BleCentralRole's onCharacteristicRead.
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicWrite(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            status: Int
        ) {
            if (status == BeaconGattProfile.SESSION_UNKNOWN_STATUS) {
                // D-106: the peer's GATT server restarted and no longer knows this session.
                // Everything written from here on would be dropped there, so start over:
                // ChatScreen reconnects, handshakes, and resends what wasn't delivered.
                BeaconLog.w(TAG, "Peer no longer knows this session; reconnecting")
                synchronized(writeLock) {
                    // Not finishWriteInFlight: that would start the next queued write,
                    // which the peer would refuse the same way.
                    abandonWrites()
                }
                failAndDisconnect(gatt)
                return
            }
            synchronized(writeLock) {
                if (writeInFlight == null) return
                when {
                    status != BluetoothGatt.GATT_SUCCESS -> finishWriteInFlight(success = false)
                    // D-100: more pieces of this frame to go.
                    inFlightChunks.isNotEmpty() -> writeNextChunk()
                    else -> finishWriteInFlight(success = true)
                }
            }
        }

        // D-106: the peer's GATT services were removed and added again, which is what its
        // app closing and reopening looks like from here. Its new server has no session
        // for this link and no record of this side's notification subscription, so
        // nothing it would send could reach us. Reconnect at once rather than wait for a
        // refused write. Only called on API 31 and later; older phones rely on the
        // refused write (SESSION_UNKNOWN_STATUS) alone.
        override fun onServiceChanged(gatt: BluetoothGatt) {
            BeaconLog.w(TAG, "Peer's GATT services changed; reconnecting")
            failAndDisconnect(gatt)
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (characteristic.uuid != BeaconGattProfile.TX_CHARACTERISTIC_UUID) return
            val value = characteristic.value ?: return
            // D-100: a frame may arrive as several notifications; act once it's whole.
            val frameBytes = reassembler.accept(value) ?: return
            when (val frame = ChatFrame.decode(frameBytes)) {
                is ChatFrame.Handshake -> handleHandshakeResponse(frame)
                is ChatFrame.EncryptedMessage -> handleMessage(frame)
                is ChatFrame.EncryptedAck -> handleAck(frame)
                is ChatFrame.EncryptedRelayInventory -> relayGossipSession?.handleInventory(frame)
                is ChatFrame.EncryptedRelayRequest -> relayGossipSession?.handleRequest(frame)
                is ChatFrame.EncryptedRelayPush -> relayGossipSession?.handlePush(frame)
                is ChatFrame.EncryptedAttachmentResponse -> handleAttachmentResponse(frame)
                // This connection only ever sends offers, never receives one (docs/08's
                // asymmetry note); an offer arriving here would mean the peer's GATT
                // server code has a bug, not something to act on.
                is ChatFrame.EncryptedAttachmentOffer -> BeaconLog.w(TAG, "Unexpected attachment offer on an outgoing connection")
                // Voice notes go the same one way as attachment offers (D-116).
                is ChatFrame.EncryptedVoiceNoteStart, is ChatFrame.EncryptedVoiceNotePart ->
                    BeaconLog.w(TAG, "Unexpected voice note frame on an outgoing connection")
                // D-118: the other phone tells this one over its own link to us, not this one.
                is ChatFrame.EncryptedActivity -> BeaconLog.w(TAG, "Unexpected activity frame on an outgoing connection")
                null -> BeaconLog.w(TAG, "Unrecognized or malformed frame from peer")
            }
        }
    }

    private fun sendHandshake() {
        _state.value = ChatConnectionState.HANDSHAKING
        val keyPair = cryptoService.generateEphemeralKeyPair()
        ourEphemeralKeyPair = keyPair
        val signature = cryptoService.signEphemeralPublicKey(identity.keystoreAlias, keyPair.public)
        enqueueWrite(
            PendingWrite.Handshake(ChatFrame.Handshake(keyPair.public.encoded, signature, identity.publicKey).encode())
        )

        // D-074: a peer that never answers (refused us, or an incompatible version) would
        // otherwise leave this connection in HANDSHAKING forever, and ChatScreen's input
        // disabled with "Verifying peer…" and nothing else to go on.
        handshakeTimeoutJob?.cancel()
        handshakeTimeoutJob = scope.launch {
            delay(HANDSHAKE_RESPONSE_TIMEOUT_MS)
            if (_state.value == ChatConnectionState.HANDSHAKING) {
                BeaconLog.w(TAG, "No handshake response within ${HANDSHAKE_RESPONSE_TIMEOUT_MS}ms, giving up")
                _state.value = ChatConnectionState.FAILED
                gatt?.disconnect()
            }
        }
    }

    private fun handleHandshakeResponse(frame: ChatFrame.Handshake) {
        val ourKeyPair = ourEphemeralKeyPair ?: return
        handshakeTimeoutJob?.cancel()
        // frame.identityPublicKey is deliberately not used here: this side chose whom to
        // connect to, so the key to verify against is the one it already holds
        // (peerPublicKey), never what the response claims.
        val peerEphemeralPublicKey = try {
            cryptoService.decodeAndVerifyEphemeralPublicKey(peerPublicKey, frame.ephemeralPublicKey, frame.signature)
        } catch (e: Exception) {
            BeaconLog.w(TAG, "Malformed handshake response", e)
            null
        }
        if (peerEphemeralPublicKey == null) {
            BeaconLog.w(TAG, "Handshake signature verification failed")
            _state.value = ChatConnectionState.FAILED
            gatt?.disconnect()
            return
        }
        val key = cryptoService.deriveSessionKey(ourKeyPair.private, peerEphemeralPublicKey)
        sessionKey = key
        _state.value = ChatConnectionState.READY

        // docs/07 §8: gossip is kicked off unconditionally once READY, this connection
        // might exist purely for a direct chat send, purely for relay gossip (D-034), or
        // both, gossip doesn't need to know which.
        val session = RelayGossipSession(
            identity = identity,
            conversationRepository = conversationRepository,
            messageRepository = messageRepository,
            peerRepository = peerRepository,
            relayEnvelopeRepository = relayEnvelopeRepository,
            sessionKey = key,
            scope = scope,
            sendFrame = { frame -> enqueueWrite(PendingWrite.Relay(frame.encode())) }
        )
        relayGossipSession = session
        session.start()
    }

    private fun handleMessage(frame: ChatFrame.EncryptedMessage) {
        val key = sessionKey ?: return
        val plaintext = decryptOrNull(key, frame.payload) ?: return
        val (messageId, content) = ChatMessagePlaintext.decodeMessage(plaintext)
        scope.launch {
            // D-120: the same rule as ChatGattServer: acked always, kept unless blocked.
            if (IncomingPolicy.keepsMessages(peerRepository.contactStatus(peerPublicKey))) {
                messageRepository.receiveIncoming(conversationId, messageId, content)
            }
            val ackPayload = cryptoService.encrypt(key, ChatMessagePlaintext.encodeAck(messageId))
            enqueueWrite(PendingWrite.Ack(ChatFrame.EncryptedAck(ackPayload).encode()))
        }
    }

    private fun handleAck(frame: ChatFrame.EncryptedAck) {
        val key = sessionKey ?: return
        val plaintext = decryptOrNull(key, frame.payload) ?: return
        val messageId = ChatMessagePlaintext.decodeAck(plaintext)
        scope.launch {
            messageRepository.getById(messageId)?.let { messageRepository.markDelivered(it) }
        }
    }

    private fun decryptOrNull(key: SecretKey, payload: ByteArray): ByteArray? =
        try {
            cryptoService.decrypt(key, payload)
        } catch (e: Exception) {
            BeaconLog.w(TAG, "Decryption failed", e)
            null
        }

    private companion object {
        const val TAG = "ChatConnection"
    }
}
