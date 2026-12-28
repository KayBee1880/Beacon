package com.beacon.ble

import java.util.concurrent.ConcurrentHashMap

// D-075: how long a successful identity resolve of one BLE address is trusted before that
// address is connected to and read again. Advertisements from it in between only refresh
// its signal strength and last-seen time, no connection. A new address (phones rotate
// them) always gets a fresh resolve regardless, so this only bounds repeat work for an
// address already known. Provisional, docs/05-style, pending real battery data.
const val RESOLVE_REFRESH_MS = 60_000L

// After a resolve that didn't complete (connection dropped, a read failed, the peer isn't
// running Beacon's identity service): wait this long before trying the same address again,
// rather than retrying on its very next advertisement.
const val RESOLVE_RETRY_AFTER_FAILURE_MS = 10_000L

// D-081: the most a single resolve (connect, discover services, four reads) may take
// before BleCentralRole abandons it and counts it as failed. A healthy one takes well
// under 3 seconds on real phones.
const val RESOLVE_TIMEOUT_MS = 15_000L

// D-082: pause between a resolve connection coming up and asking for its service list.
const val DISCOVER_SERVICES_DELAY_MS = 600L

// How often an advertisement from an already-resolved address may refresh that peer's
// lastSeenAt in the database. Comfortably inside NEARBY_GRACE_PERIOD_MS (30s), so a peer
// still in range never drops off the Nearby list between refreshes, without writing to
// the database on every single advertisement.
const val SEEN_REFRESH_MS = 10_000L

/**
 * D-075: decides, per BLE address, whether a scan result should open a resolve connection,
 * refresh an already-resolved peer's last-seen time, or do nothing. Before this, the only
 * guard was "not already resolving right now", so a nearby peer was reconnected to on
 * nearly every advertisement once each resolve finished (116 connections in about five
 * minutes on the first two-phone test, 2026-12-28).
 *
 * Thread-safe (scan callbacks and GATT callbacks arrive on different threads); takes its
 * clock as a parameter so the JVM test suite can drive time directly.
 */
class ResolveSchedule(private val now: () -> Long) {

    private val resolving = ConcurrentHashMap.newKeySet<String>()
    private val nextResolveAllowedAt = ConcurrentHashMap<String, Long>()
    private val nextSeenRefreshAt = ConcurrentHashMap<String, Long>()

    /** True if the caller should start a resolve now; it then owns [onResolveFinished]. */
    fun tryStartResolve(address: String): Boolean {
        val allowedAt = nextResolveAllowedAt[address]
        if (allowedAt != null && now() < allowedAt) return false
        return resolving.add(address)
    }

    fun onResolveFinished(address: String, succeeded: Boolean) {
        val finishedAt = now()
        nextResolveAllowedAt[address] =
            finishedAt + if (succeeded) RESOLVE_REFRESH_MS else RESOLVE_RETRY_AFTER_FAILURE_MS
        if (succeeded) nextSeenRefreshAt[address] = finishedAt + SEEN_REFRESH_MS
        resolving.remove(address)
    }

    /**
     * For a scan result that didn't start a resolve: true if this already-resolved address
     * is due a last-seen refresh. Never true for an address that hasn't resolved.
     */
    fun shouldRefreshSeen(address: String): Boolean {
        val dueAt = nextSeenRefreshAt[address] ?: return false
        val current = now()
        if (current < dueAt) return false
        nextSeenRefreshAt[address] = current + SEEN_REFRESH_MS
        return true
    }

    fun clear() {
        resolving.clear()
        nextResolveAllowedAt.clear()
        nextSeenRefreshAt.clear()
    }
}
