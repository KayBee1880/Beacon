package com.beacon.ble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * D-073: the rule that replaced "look the sender up by BLE address". The signature check
 * that follows it needs a real Keystore key (D-057), so it's covered by the instrumented
 * suite's CryptoServiceKeystoreTest, not here; this is only the accept/refuse decision.
 */
class HandshakeIdentityTest {

    private val discovered = listOf("key-of-s22", "key-of-lg")

    @Test
    fun `a claimed key this device discovered is accepted as that key`() {
        assertEquals("key-of-lg", HandshakeIdentity.acceptedKey("key-of-lg", discovered))
    }

    @Test
    fun `a claimed key this device never discovered is refused`() {
        // Exactly the attack the address lookup used to stop: a device bundling a key of
        // its own choosing into the handshake. Never accepted without discovery behind it.
        assertNull(HandshakeIdentity.acceptedKey("key-chosen-by-an-attacker", discovered))
    }

    @Test
    fun `nothing is accepted before any discovery has happened`() {
        assertNull(HandshakeIdentity.acceptedKey("key-of-lg", emptyList()))
    }

    @Test
    fun `an empty claim is refused`() {
        assertNull(HandshakeIdentity.acceptedKey("", discovered + ""))
    }
}
