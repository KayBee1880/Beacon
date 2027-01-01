package com.beacon.data

import com.beacon.PeerReachability
import com.beacon.classifyReachability
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * D-094 and D-096: peers you know without having met them, from a contact card or from a
 * message that reached you through the mesh. Both must read as known but not nearby, carry
 * the encryption key that lets you write back, and never disturb a peer already on file.
 */
class PeerRepositoryTest {

    private val dao = FakePeerDao()
    private val repository = PeerRepository(dao)

    @Test
    fun contactCardAddsAKnownButNeverMetPeerWithTheirKey() = runTest {
        repository.recordFromContactCard("ama-id", "Ama", "ama-enc")

        val peer = requireNotNull(dao.get("ama-id"))
        assertEquals("Ama", peer.displayName)
        assertEquals("ama-enc", peer.encryptionPublicKey)
        assertEquals(0L, peer.firstSeenAt)
        assertEquals(0L, peer.lastSeenAt)
        assertEquals(PeerReachability.MESH_ONLY, classifyReachability(peer, now = 10_000L))
    }

    @Test
    fun contactCardNeverTouchesAPeerYouHaveMet() = runTest {
        repository.recordSeen("ama-id", "Ama", seenAt = 5_000L, encryptionPublicKey = "ama-enc")
        val before = requireNotNull(dao.get("ama-id"))

        repository.recordFromContactCard("ama-id", "Someone else", "other-enc")

        // D-119: only their contact status changes; name, key and sightings stay.
        assertEquals(before.copy(contactStatus = ContactStatus.ACCEPTED), dao.get("ama-id"))
    }

    @Test
    fun contactCardFillsInAKeyThePeerWasMissing() = runTest {
        repository.recordSeen("ama-id", "Ama", seenAt = 5_000L, encryptionPublicKey = null)

        repository.recordFromContactCard("ama-id", "Ama", "ama-enc")

        val peer = requireNotNull(dao.get("ama-id"))
        assertEquals("ama-enc", peer.encryptionPublicKey)
        assertEquals(5_000L, peer.lastSeenAt)
        assertEquals(5_000L, peer.firstSeenAt)
    }

    @Test
    fun relayKnownPeerKeepsTheOriginKey() = runTest {
        repository.recordKnownFromRelay("kojo-id", "Kojo", "kojo-enc")

        val peer = requireNotNull(dao.get("kojo-id"))
        assertEquals("kojo-enc", peer.encryptionPublicKey)
        assertEquals(0L, peer.lastSeenAt)
    }

    @Test
    fun relayKnownPeerWithoutAKeyStillGetsARow() = runTest {
        repository.recordKnownFromRelay("kojo-id", "Kojo")

        assertNull(requireNotNull(dao.get("kojo-id")).encryptionPublicKey)
    }

    @Test
    fun relayFillsInAMissingKeyButNeverReplacesOne() = runTest {
        repository.recordKnownFromRelay("kojo-id", "Kojo")
        repository.recordKnownFromRelay("kojo-id", "Kojo", "kojo-enc")
        repository.recordKnownFromRelay("kojo-id", "Kojo", "other-enc")

        assertEquals("kojo-enc", requireNotNull(dao.get("kojo-id")).encryptionPublicKey)
    }

    // D-119: who counts as a contact.
    @Test
    fun contactCardMakesThemAContact() = runTest {
        repository.recordFromContactCard("ama-id", "Ama", "ama-enc")

        assertEquals(ContactStatus.ACCEPTED, repository.contactStatus("ama-id"))
    }

    @Test
    fun beingSeenNearbyOrThroughTheMeshNeverMakesSomeoneAContact() = runTest {
        repository.recordSeen("ama-id", "Ama", seenAt = 5_000L)
        repository.recordKnownFromRelay("kojo-id", "Kojo", "kojo-enc")

        assertEquals(ContactStatus.NOT_ACCEPTED, repository.contactStatus("ama-id"))
        assertEquals(ContactStatus.NOT_ACCEPTED, repository.contactStatus("kojo-id"))
        assertNull(repository.contactStatus("nobody"))
    }

    @Test
    fun beingSeenAgainKeepsAcceptOrBlockAndFirstSeen() = runTest {
        repository.recordSeen("ama-id", "Ama", seenAt = 5_000L, encryptionPublicKey = "ama-enc")
        repository.accept("ama-id")
        repository.recordSeen("ama-id", "Ama B", seenAt = 9_000L, encryptionPublicKey = null)
        repository.markSeen("ama-id", 12_000L)

        val peer = requireNotNull(dao.get("ama-id"))
        assertEquals(ContactStatus.ACCEPTED, peer.contactStatus)
        assertEquals("Ama B", peer.displayName)
        assertEquals("ama-enc", peer.encryptionPublicKey)
        assertEquals(5_000L, peer.firstSeenAt)
        assertEquals(12_000L, peer.lastSeenAt)

        repository.block("ama-id")
        repository.recordSeen("ama-id", "Ama", seenAt = 20_000L)
        // D-122: they were a contact, and that's remembered while blocked.
        assertEquals(ContactStatus.BLOCKED_CONTACT, repository.contactStatus("ama-id"))
    }

    @Test
    fun sendingAcceptsSomeoneButNeverUnblocksThem() = runTest {
        repository.recordSeen("ama-id", "Ama", seenAt = 5_000L)
        repository.recordSeen("kojo-id", "Kojo", seenAt = 5_000L)
        repository.block("kojo-id")

        repository.acceptOnSend("ama-id")
        repository.acceptOnSend("kojo-id")

        assertEquals(ContactStatus.ACCEPTED, repository.contactStatus("ama-id"))
        assertEquals(ContactStatus.BLOCKED, repository.contactStatus("kojo-id"))
    }

    @Test
    fun unblockingMakesThemARequestAgainNotAContact() = runTest {
        repository.recordSeen("kojo-id", "Kojo", seenAt = 5_000L)
        repository.block("kojo-id")

        repository.unblock("kojo-id")

        assertEquals(ContactStatus.NOT_ACCEPTED, repository.contactStatus("kojo-id"))
    }

    // D-122: Unblock puts someone back where they were.
    @Test
    fun unblockingAFormerContactMakesThemAContactAgain() = runTest {
        repository.recordFromContactCard("ama-id", "Ama", "ama-enc")

        repository.block("ama-id")
        assertEquals(ContactStatus.BLOCKED_CONTACT, repository.contactStatus("ama-id"))
        repository.block("ama-id")
        assertEquals(ContactStatus.BLOCKED_CONTACT, repository.contactStatus("ama-id"))
        repository.acceptOnSend("ama-id")
        assertEquals(ContactStatus.BLOCKED_CONTACT, repository.contactStatus("ama-id"))

        repository.unblock("ama-id")
        assertEquals(ContactStatus.ACCEPTED, repository.contactStatus("ama-id"))
    }

    @Test
    fun unblockingSomeoneNotBlockedChangesNothing() = runTest {
        repository.recordSeen("ama-id", "Ama", seenAt = 5_000L)
        repository.recordFromContactCard("kojo-id", "Kojo", "kojo-enc")

        repository.unblock("ama-id")
        repository.unblock("kojo-id")

        assertEquals(ContactStatus.NOT_ACCEPTED, repository.contactStatus("ama-id"))
        assertEquals(ContactStatus.ACCEPTED, repository.contactStatus("kojo-id"))
    }
}
