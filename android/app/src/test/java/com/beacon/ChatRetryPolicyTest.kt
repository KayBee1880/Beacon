package com.beacon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** D-085: the chat screen's automatic retry schedule. */
class ChatRetryPolicyTest {

    @Test
    fun `retries wait 2, 5 and then 10 seconds`() {
        assertEquals(2_000L, ChatRetryPolicy.delayBeforeRetry(1))
        assertEquals(5_000L, ChatRetryPolicy.delayBeforeRetry(2))
        assertEquals(10_000L, ChatRetryPolicy.delayBeforeRetry(3))
    }

    @Test
    fun `after three automatic retries it stops`() {
        assertNull(ChatRetryPolicy.delayBeforeRetry(4))
        assertNull(ChatRetryPolicy.delayBeforeRetry(10))
    }

    @Test
    fun `no failures yet means no retry delay`() {
        assertNull(ChatRetryPolicy.delayBeforeRetry(0))
    }
}
