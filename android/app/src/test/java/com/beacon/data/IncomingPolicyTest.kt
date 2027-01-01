package com.beacon.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-120: what this phone does with what arrives, by who it's from. Null is someone not on
 * file at all, treated like someone not accepted.
 */
class IncomingPolicyTest {

    private val notAccepted = listOf(ContactStatus.NOT_ACCEPTED, null)
    // D-122: both blocked states behave the same; they differ only in where Unblock puts them.
    private val blocked = listOf(ContactStatus.BLOCKED, ContactStatus.BLOCKED_CONTACT)

    @Test
    fun messagesAreKeptFromEveryoneButSomeoneBlocked() {
        assertTrue(IncomingPolicy.keepsMessages(ContactStatus.ACCEPTED))
        notAccepted.forEach { assertTrue(IncomingPolicy.keepsMessages(it)) }
        blocked.forEach { assertFalse(IncomingPolicy.keepsMessages(it)) }
    }

    @Test
    fun photosAndTypingOnlyFromAContact() {
        assertTrue(IncomingPolicy.acceptsAttachments(ContactStatus.ACCEPTED))
        assertTrue(IncomingPolicy.showsActivity(ContactStatus.ACCEPTED))
        (notAccepted + blocked).forEach { status ->
            assertFalse(IncomingPolicy.acceptsAttachments(status))
            assertFalse(IncomingPolicy.showsActivity(status))
        }
    }

    @Test
    fun aStrangerWhoHasWrittenIsARequest() {
        notAccepted.forEach { status ->
            assertTrue(IncomingPolicy.isMessageRequest(status, hasMessages = true))
            assertFalse(IncomingPolicy.showsInChats(status, hasMessages = true))
        }
    }

    @Test
    fun anEmptyChatWithAStrangerStaysInChats() {
        // You opened someone nearby and haven't written yet.
        assertFalse(IncomingPolicy.isMessageRequest(ContactStatus.NOT_ACCEPTED, hasMessages = false))
        assertTrue(IncomingPolicy.showsInChats(ContactStatus.NOT_ACCEPTED, hasMessages = false))
    }

    @Test
    fun aContactIsInChatsAndSomeoneBlockedIsNowhere() {
        listOf(true, false).forEach { hasMessages ->
            assertTrue(IncomingPolicy.showsInChats(ContactStatus.ACCEPTED, hasMessages))
            assertFalse(IncomingPolicy.isMessageRequest(ContactStatus.ACCEPTED, hasMessages))
            blocked.forEach { status ->
                assertFalse(IncomingPolicy.showsInChats(status, hasMessages))
                assertFalse(IncomingPolicy.isMessageRequest(status, hasMessages))
            }
        }
    }
}
