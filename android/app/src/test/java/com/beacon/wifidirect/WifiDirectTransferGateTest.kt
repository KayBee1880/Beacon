package com.beacon.wifidirect

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// D-103: the gate is one object for the whole app, so every test leaves it free.
class WifiDirectTransferGateTest {

    @After
    fun freeTheGate() {
        WifiDirectTransferGate.release("a")
        WifiDirectTransferGate.release("b")
    }

    @Test
    fun `only one transfer holds the slot at a time`() {
        assertTrue(WifiDirectTransferGate.tryClaim("a"))
        assertTrue(WifiDirectTransferGate.isBusy())
        assertFalse(WifiDirectTransferGate.tryClaim("b"))
    }

    @Test
    fun `a second try of the same attachment can't claim the slot it already holds`() {
        assertTrue(WifiDirectTransferGate.tryClaim("a"))
        assertFalse(WifiDirectTransferGate.tryClaim("a"))
    }

    @Test
    fun `only the holder's release frees the slot`() {
        assertTrue(WifiDirectTransferGate.tryClaim("a"))
        WifiDirectTransferGate.release("b")
        assertTrue(WifiDirectTransferGate.isBusy())
        WifiDirectTransferGate.release("a")
        assertFalse(WifiDirectTransferGate.isBusy())
        assertTrue(WifiDirectTransferGate.tryClaim("b"))
    }

    @Test
    fun `releasing twice is harmless`() {
        assertTrue(WifiDirectTransferGate.tryClaim("a"))
        WifiDirectTransferGate.release("a")
        assertTrue(WifiDirectTransferGate.tryClaim("b"))
        WifiDirectTransferGate.release("a")
        assertTrue(WifiDirectTransferGate.isBusy())
    }
}
