package com.beacon.wifidirect

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-078: the hosted group's credentials must always be ones Android will accept. */
class WifiDirectGroupTest {

    @Test
    fun `random groups are always valid`() {
        repeat(200) { assertTrue(WifiDirectGroup.random().isValid()) }
    }

    @Test
    fun `random groups differ from one another`() {
        val first = WifiDirectGroup.random()
        val second = WifiDirectGroup.random()

        assertNotEquals(first.passphrase, second.passphrase)
    }

    @Test
    fun `a name without the DIRECT prefix and two alphanumerics is invalid`() {
        assertFalse(WifiDirectGroup("Beacon", "longenoughpass").isValid())
        assertFalse(WifiDirectGroup("DIRECT-", "longenoughpass").isValid())
        assertFalse(WifiDirectGroup("DIRECT-a!", "longenoughpass").isValid())
    }

    @Test
    fun `a name over 32 bytes is invalid`() {
        assertFalse(WifiDirectGroup("DIRECT-ab-" + "x".repeat(23), "longenoughpass").isValid())
    }

    @Test
    fun `a passphrase outside 8 to 63 printable ASCII characters is invalid`() {
        assertFalse(WifiDirectGroup("DIRECT-ab-Beacon", "short").isValid())
        assertFalse(WifiDirectGroup("DIRECT-ab-Beacon", "x".repeat(64)).isValid())
        assertFalse(WifiDirectGroup("DIRECT-ab-Beacon", "passéword").isValid())
        assertTrue(WifiDirectGroup("DIRECT-ab-Beacon", "x".repeat(8)).isValid())
        assertTrue(WifiDirectGroup("DIRECT-ab-Beacon", "x".repeat(63)).isValid())
    }

    @Test
    fun `toString never shows the passphrase`() {
        val group = WifiDirectGroup.random()

        assertFalse(group.toString().contains(group.passphrase))
    }
}
