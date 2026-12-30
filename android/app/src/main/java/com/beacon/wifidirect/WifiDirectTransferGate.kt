package com.beacon.wifidirect

import java.util.concurrent.atomic.AtomicReference

/**
 * D-103: Wi-Fi Direct carries one transfer at a time on this phone, in either direction.
 * A phone is in at most one Wi-Fi Direct group, and both hosting (receive) and joining
 * (send) start by removing whatever group is up. Before this, a photo sent while another
 * was arriving tore down the group the other phone had just joined, and each side's
 * resends kept cutting the other's off.
 *
 * The slot is held by one attachment's message id, from the moment its offer goes out
 * (sender) or is accepted (receiver) until its transfer ends. Claiming and releasing by
 * id makes a release that comes twice, or late, harmless.
 */
object WifiDirectTransferGate {
    private val holder = AtomicReference<String?>(null)

    // True if this attachment now holds the slot. False if any transfer holds it,
    // including another try of this same attachment still running.
    fun tryClaim(messageId: String): Boolean = holder.compareAndSet(null, messageId)

    fun release(messageId: String) {
        holder.compareAndSet(messageId, null)
    }

    fun isBusy(): Boolean = holder.get() != null
}
