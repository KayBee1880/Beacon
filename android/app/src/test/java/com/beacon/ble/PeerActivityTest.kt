package com.beacon.ble

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// D-118: the one byte activity frame, and the receiver's record of who is typing.
@OptIn(ExperimentalCoroutinesApi::class)
class PeerActivityTest {

    @Test
    fun `typing, recording and stopped survive encoding and decoding`() {
        for (activity in listOf(ChatActivity.TYPING, ChatActivity.RECORDING, null)) {
            assertEquals(ActivityUpdate(activity), ChatActivityPlaintext.decode(ChatActivityPlaintext.encode(activity)))
        }
    }

    @Test
    fun `an unknown byte or the wrong length is rejected`() {
        assertNull(ChatActivityPlaintext.decode(byteArrayOf(9)))
        assertNull(ChatActivityPlaintext.decode(ByteArray(0)))
        assertNull(ChatActivityPlaintext.decode(byteArrayOf(1, 1)))
    }

    @Test
    fun `a report shows until stopped`() = runTest {
        val tracker = PeerActivityTracker(backgroundScope)

        tracker.report("ama", ChatActivity.TYPING)
        assertEquals(mapOf("ama" to ChatActivity.TYPING), tracker.activity.value)

        tracker.report("ama", ChatActivity.RECORDING)
        assertEquals(ChatActivity.RECORDING, tracker.activity.value["ama"])

        tracker.report("ama", null)
        assertEquals(emptyMap<String, ChatActivity>(), tracker.activity.value)
    }

    @Test
    fun `a report with nothing after it runs out`() = runTest {
        val tracker = PeerActivityTracker(backgroundScope, expiryMs = 6_000)
        tracker.report("ama", ChatActivity.TYPING)

        advanceTimeBy(5_999)
        runCurrent()
        assertEquals(ChatActivity.TYPING, tracker.activity.value["ama"])

        advanceTimeBy(2)
        runCurrent()
        assertNull(tracker.activity.value["ama"])
    }

    @Test
    fun `each new report starts the expiry over, per person`() = runTest {
        val tracker = PeerActivityTracker(backgroundScope, expiryMs = 6_000)
        tracker.report("ama", ChatActivity.TYPING)
        tracker.report("kojo", ChatActivity.TYPING)

        advanceTimeBy(4_000)
        tracker.report("ama", ChatActivity.TYPING)
        advanceTimeBy(4_000)
        runCurrent()

        assertEquals(ChatActivity.TYPING, tracker.activity.value["ama"])
        assertNull(tracker.activity.value["kojo"])
    }
}
