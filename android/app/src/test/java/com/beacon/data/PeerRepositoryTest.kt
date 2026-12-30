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

        assertEquals(before, dao.get("ama-id"))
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
}
