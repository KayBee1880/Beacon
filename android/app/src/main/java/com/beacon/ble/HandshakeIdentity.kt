package com.beacon.ble

/**
 * D-073: which identity an incoming handshake may be treated as coming from.
 *
 * The claimed key comes from the handshake frame itself, so on its own it proves nothing.
 * It is accepted only if this device's own discovery already resolved that exact key
 * (read it over GATT from the peer's identity service), keeping D-018's rule that the key
 * a signature is checked against must come from an independent, already-trusted channel.
 * The caller still verifies the handshake signature against the returned key; a device
 * claiming someone else's key fails there, since it can't sign as them.
 *
 * Pure function, no Android types, so it is covered by the plain JVM test suite.
 */
object HandshakeIdentity {

    /** The key to verify the handshake against, or null if this device never resolved it. */
    fun acceptedKey(claimedIdentityPublicKey: String, resolvedIdentityPublicKeys: Collection<String>): String? =
        claimedIdentityPublicKey.takeIf { it.isNotEmpty() && it in resolvedIdentityPublicKeys }
}
