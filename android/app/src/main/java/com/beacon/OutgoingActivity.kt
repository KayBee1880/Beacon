package com.beacon

import com.beacon.ble.ChatActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * D-118: decides when an open chat tells the other phone you're typing or recording, so
 * a keystroke doesn't turn into a Bluetooth write. Typing is sent when it starts and again
 * at most every 3 seconds while keys keep coming, and "stopped" once 5 seconds pass with
 * none, or the text is sent or cleared. Recording is sent when it starts and every 3
 * seconds until it ends. The receiver drops an indicator after 6 seconds without one of
 * these (ACTIVITY_EXPIRY_MS), so a lost "stopped" fixes itself.
 *
 * Used from the main thread only. now and send are passed in so a test can drive it.
 */
class OutgoingActivity(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val send: (ChatActivity?) -> Unit
) {
    private var current: ChatActivity? = null
    private var lastSentAt = 0L
    private var timer: Job? = null

    // A keystroke that leaves text in the box.
    fun typing() {
        if (current == ChatActivity.RECORDING) return
        if (current != ChatActivity.TYPING || now() - lastSentAt >= REFRESH_MS) emit(ChatActivity.TYPING)
        timer?.cancel()
        timer = scope.launch {
            delay(TYPING_IDLE_MS)
            stop()
        }
    }

    fun recording() {
        emit(ChatActivity.RECORDING)
        timer?.cancel()
        timer = scope.launch {
            while (true) {
                delay(REFRESH_MS)
                emit(ChatActivity.RECORDING)
            }
        }
    }

    // Sent, cleared, recording over, or the chat closed. Says so only if something was said.
    fun stop() {
        timer?.cancel()
        timer = null
        if (current != null) emit(null)
    }

    private fun emit(activity: ChatActivity?) {
        current = activity
        lastSentAt = now()
        send(activity)
    }

    companion object {
        const val REFRESH_MS = 3_000L
        const val TYPING_IDLE_MS = 5_000L
    }
}
