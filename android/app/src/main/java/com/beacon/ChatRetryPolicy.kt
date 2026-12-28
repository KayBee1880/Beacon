package com.beacon

/**
 * D-085: how ChatScreen keeps trying to reach a peer on its own before handing the choice
 * to the user. Before this, one failed connection (often only because the peer hadn't
 * discovered this phone yet, D-073) left the chat on "Connection failed" until the user
 * backed out to Nearby and opened it again.
 */
object ChatRetryPolicy {

    // Waits before automatic attempts 2, 3 and 4. Short at first, because the commonest
    // cause is the other phone needing a few seconds to discover this one.
    val AUTO_RETRY_DELAYS_MS = listOf(2_000L, 5_000L, 10_000L)

    // How long an attempt waits for discovery to report an address for the peer before
    // counting as failed. Covers opening a chat before ambient discovery has resolved
    // the peer, and the LG's occasional stalled resolve (D-081: up to 15 s, plus a retry).
    const val ADDRESS_WAIT_MS = 30_000L

    // The most one attempt may spend getting to READY. Android's own connect timeout and
    // ChatConnection's handshake timeout (D-074) normally end it well before this; this
    // is the backstop for a connect that never reports anything at all.
    const val ATTEMPT_TIMEOUT_MS = 45_000L

    /** The wait before the next automatic attempt, or null once they've all been used. */
    fun delayBeforeRetry(failedAttemptsSoFar: Int): Long? =
        AUTO_RETRY_DELAYS_MS.getOrNull(failedAttemptsSoFar - 1)
}
