package com.beacon

import com.beacon.ble.PeerDiscovery
import com.beacon.data.Identity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-112: the screen and BeaconService both hold discovery; it runs while either does,
 * and stops only when both have let go.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DiscoveryKeeperTest {

    private class FakePeerDiscovery : PeerDiscovery {
        override val rssiByPeerId: StateFlow<Map<String, Int>> = MutableStateFlow(emptyMap())
        override val latestDeviceAddressByPeerId: StateFlow<Map<String, String>> = MutableStateFlow(emptyMap())
        var running: Identity? = null
        var starts = 0
        override fun start(identity: Identity) { running = identity; starts++ }
        override fun stop() { running = null }
    }

    private fun identity(name: String) = Identity(
        publicKey = "key-$name",
        keystoreAlias = "alias",
        displayName = name,
        createdAt = 0L,
        encryptionPublicKey = "enc",
        encryptionPrivateKey = "priv",
        encryptionPublicKeySignature = "sig"
    )

    private val screen = Any()
    private val service = Any()

    @Test
    fun `discovery runs while either holds it and stops when both let go`() = runTest(UnconfinedTestDispatcher()) {
        val discovery = FakePeerDiscovery()
        val keeper = DiscoveryKeeper(MutableStateFlow(identity("Ama")), discovery, backgroundScope)

        keeper.hold(screen)
        keeper.hold(service)
        assertEquals(1, discovery.starts)

        // The screen closes with the switch on: the service keeps it going.
        keeper.release(screen)
        assertEquals("Ama", discovery.running?.displayName)
        assertTrue(keeper.isRunning)

        keeper.release(service)
        assertNull(discovery.running)
        assertFalse(keeper.isRunning)
    }

    @Test
    fun `holding twice or releasing what was never held changes nothing`() = runTest(UnconfinedTestDispatcher()) {
        val discovery = FakePeerDiscovery()
        val keeper = DiscoveryKeeper(MutableStateFlow(identity("Ama")), discovery, backgroundScope)

        keeper.release(service)
        keeper.hold(screen)
        keeper.hold(screen)
        assertEquals(1, discovery.starts)

        keeper.release(service)
        assertTrue(keeper.isRunning)
        keeper.release(screen)
        assertNull(discovery.running)
    }

    @Test
    fun `discovery waits for an identity and starts once one exists`() = runTest(UnconfinedTestDispatcher()) {
        val discovery = FakePeerDiscovery()
        val identities = MutableStateFlow<Identity?>(null)
        val keeper = DiscoveryKeeper(identities, discovery, backgroundScope)

        keeper.hold(screen)
        assertNull(discovery.running)

        identities.value = identity("Ama")
        assertEquals("Ama", discovery.running?.displayName)
    }

    @Test
    fun `held again after a full release, discovery starts again`() = runTest(UnconfinedTestDispatcher()) {
        val discovery = FakePeerDiscovery()
        val keeper = DiscoveryKeeper(MutableStateFlow(identity("Ama")), discovery, backgroundScope)

        keeper.hold(service)
        keeper.release(service)
        keeper.hold(screen)
        assertEquals(2, discovery.starts)
        assertEquals("Ama", discovery.running?.displayName)
    }
}
