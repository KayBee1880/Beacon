package com.beacon

import com.beacon.ble.ChatActivity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

// D-118: when an open chat tells the other phone you're typing or recording.
@OptIn(ExperimentalCoroutinesApi::class)
class OutgoingActivityTest {

    private fun TestScope.outgoing(sent: MutableList<ChatActivity?>) =
        OutgoingActivity(backgroundScope, now = { testScheduler.currentTime }) { sent += it }

    @Test
    fun `typing is sent once, then at most every 3 seconds while keys keep coming`() = runTest {
        val sent = mutableListOf<ChatActivity?>()
        val activity = outgoing(sent)

        repeat(10) {
            activity.typing()
            advanceTimeBy(500)
        }

        // Keys at 0, 0.5 … 4.5 s: sent at 0 and again at 3 s.
        assertEquals(listOf(ChatActivity.TYPING, ChatActivity.TYPING), sent)
    }

    @Test
    fun `five seconds without a key says stopped, once`() = runTest {
        val sent = mutableListOf<ChatActivity?>()
        val activity = outgoing(sent)

        activity.typing()
        advanceTimeBy(5_001)
        runCurrent()
        activity.stop()

        assertEquals(listOf(ChatActivity.TYPING, null), sent)
    }

    @Test
    fun `stop with nothing said sends nothing`() = runTest {
        val sent = mutableListOf<ChatActivity?>()
        outgoing(sent).stop()
        assertEquals(emptyList<ChatActivity?>(), sent)
    }

    @Test
    fun `recording is repeated every 3 seconds until it stops, and typing doesn't interrupt it`() = runTest {
        val sent = mutableListOf<ChatActivity?>()
        val activity = outgoing(sent)

        activity.recording()
        activity.typing()
        advanceTimeBy(7_000)
        runCurrent()
        activity.stop()
        advanceTimeBy(10_000)
        runCurrent()

        assertEquals(listOf(ChatActivity.RECORDING, ChatActivity.RECORDING, ChatActivity.RECORDING, null), sent)
    }
}
