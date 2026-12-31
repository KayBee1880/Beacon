package com.beacon.ble

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// D-118: what the other person is doing in a chat right now, as shown under their name.
enum class ChatActivity { TYPING, RECORDING }

// D-118: how long an indicator lasts with nothing new from the sender. The sender refreshes
// every 3 seconds while it lasts (OutgoingActivity), so this only runs out when its "stopped"
// was lost or the link went quiet.
const val ACTIVITY_EXPIRY_MS = 6_000L

/** D-118: the plaintext inside a decrypted activity frame (0x0B): one byte. */
data class ActivityUpdate(val activity: ChatActivity?)

object ChatActivityPlaintext {
    private const val STOPPED: Byte = 0
    private const val TYPING: Byte = 1
    private const val RECORDING: Byte = 2

    fun encode(activity: ChatActivity?): ByteArray = byteArrayOf(
        when (activity) {
            null -> STOPPED
            ChatActivity.TYPING -> TYPING
            ChatActivity.RECORDING -> RECORDING
        }
    )

    // Null for anything but exactly one known byte.
    fun decode(plaintext: ByteArray): ActivityUpdate? {
        if (plaintext.size != 1) return null
        return when (plaintext[0]) {
            STOPPED -> ActivityUpdate(null)
            TYPING -> ActivityUpdate(ChatActivity.TYPING)
            RECORDING -> ActivityUpdate(ChatActivity.RECORDING)
            else -> null
        }
    }
}

/**
 * D-118: who is typing or recording to this phone right now, by peer id. ChatGattServer
 * reports what arrives; the chat header, the chat itself and the chat list show it. Kept
 * in memory only: it means nothing once the moment has passed.
 */
class PeerActivityTracker(
    private val scope: CoroutineScope,
    private val expiryMs: Long = ACTIVITY_EXPIRY_MS
) {
    private val _activity = MutableStateFlow<Map<String, ChatActivity>>(emptyMap())
    val activity: StateFlow<Map<String, ChatActivity>> = _activity.asStateFlow()

    private val lock = Any()
    private val expiries = HashMap<String, Job>()

    // Null means they stopped. Each report starts the expiry over.
    fun report(peerId: String, activity: ChatActivity?) {
        synchronized(lock) {
            expiries.remove(peerId)?.cancel()
            if (activity == null) {
                _activity.update { it - peerId }
                return
            }
            _activity.update { it + (peerId to activity) }
            lateinit var expiry: Job
            expiry = scope.launch {
                delay(expiryMs)
                synchronized(lock) {
                    // A newer report has replaced this one: leave it to that one's expiry.
                    if (expiries[peerId] !== expiry) return@launch
                    expiries.remove(peerId)
                    _activity.update { it - peerId }
                }
            }
            expiries[peerId] = expiry
        }
    }

    fun clear(peerId: String) = report(peerId, null)
}

// D-118: the one tracker for the app, like WifiDirectTransferGate: ChatGattServer is built
// deep inside discovery, and the screens read it directly.
object PeerActivity {
    val tracker = PeerActivityTracker(CoroutineScope(SupervisorJob() + Dispatchers.Default))
}
