package com.beacon.wifidirect

import java.security.SecureRandom

/**
 * D-078: the credentials of the Wi-Fi Direct group a receiver hosts for one transfer. They
 * travel to the sender only inside the encrypted, BLE-authenticated attachment response,
 * so only the peer that made the offer can join. Fresh per transfer, never reused.
 */
data class WifiDirectGroup(val networkName: String, val passphrase: String) {

    // Android's WifiP2pConfig.Builder throws on a name or passphrase outside these rules,
    // so a response carrying one is refused here instead of crashing inside the Wi-Fi stack.
    fun isValid(): Boolean =
        NETWORK_NAME_PATTERN.matches(networkName) &&
            networkName.toByteArray(Charsets.UTF_8).size <= MAX_NETWORK_NAME_BYTES &&
            passphrase.length in PASSPHRASE_LENGTH_RANGE &&
            passphrase.all { it.code in PRINTABLE_ASCII }

    override fun toString(): String = "WifiDirectGroup(networkName=$networkName, passphrase=<redacted>)"

    companion object {
        private const val MAX_NETWORK_NAME_BYTES = 32
        private val PASSPHRASE_LENGTH_RANGE = 8..63
        private val PRINTABLE_ASCII = 0x20..0x7E
        private val NETWORK_NAME_PATTERN = Regex("^DIRECT-[a-zA-Z0-9]{2}.*")
        private const val ALPHANUMERIC = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789"
        private const val PASSPHRASE_LENGTH = 24
        private val secureRandom = SecureRandom()

        fun random(): WifiDirectGroup = WifiDirectGroup(
            networkName = "DIRECT-${randomAlphanumeric(2)}-Beacon",
            passphrase = randomAlphanumeric(PASSPHRASE_LENGTH)
        )

        private fun randomAlphanumeric(length: Int): String =
            String(CharArray(length) { ALPHANUMERIC[secureRandom.nextInt(ALPHANUMERIC.length)] })
    }
}
