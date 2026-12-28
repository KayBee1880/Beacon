package com.beacon.ble

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * D-075: the fix for the reconnect loop seen on the first two-phone test (2026-12-28),
 * where a nearby peer was reconnected to on nearly every advertisement. Time is driven
 * by hand through a fake clock, no sleeping.
 */
class ResolveScheduleTest {

    private var now = 1_000_000L
    private val schedule = ResolveSchedule { now }
    private val address = "AA:BB:CC:DD:EE:FF"

    @Test
    fun `an address never seen before is resolved`() {
        assertTrue(schedule.tryStartResolve(address))
    }

    @Test
    fun `a second resolve is not started while one is in flight`() {
        schedule.tryStartResolve(address)

        assertFalse(schedule.tryStartResolve(address))
    }

    @Test
    fun `a successfully resolved address is not reconnected to on its next advertisement`() {
        schedule.tryStartResolve(address)
        schedule.onResolveFinished(address, succeeded = true)

        now += 1_000
        assertFalse(schedule.tryStartResolve(address))
    }

    @Test
    fun `a successfully resolved address is resolved again once the refresh window passes`() {
        schedule.tryStartResolve(address)
        schedule.onResolveFinished(address, succeeded = true)

        now += RESOLVE_REFRESH_MS - 1
        assertFalse(schedule.tryStartResolve(address))
        now += 1
        assertTrue(schedule.tryStartResolve(address))
    }

    @Test
    fun `a failed resolve is retried after the shorter failure backoff`() {
        schedule.tryStartResolve(address)
        schedule.onResolveFinished(address, succeeded = false)

        now += RESOLVE_RETRY_AFTER_FAILURE_MS - 1
        assertFalse(schedule.tryStartResolve(address))
        now += 1
        assertTrue(schedule.tryStartResolve(address))
    }

    @Test
    fun `a different address is unaffected by another address's schedule`() {
        schedule.tryStartResolve(address)
        schedule.onResolveFinished(address, succeeded = true)

        assertTrue(schedule.tryStartResolve("11:22:33:44:55:66"))
    }

    @Test
    fun `last seen is refreshed periodically for a resolved address, not on every advertisement`() {
        schedule.tryStartResolve(address)
        schedule.onResolveFinished(address, succeeded = true)

        now += SEEN_REFRESH_MS - 1
        assertFalse(schedule.shouldRefreshSeen(address))
        now += 1
        assertTrue(schedule.shouldRefreshSeen(address))
        // Immediately after a refresh, the next advertisement doesn't trigger another.
        assertFalse(schedule.shouldRefreshSeen(address))
    }

    @Test
    fun `the seen refresh interval keeps a peer inside the nearby grace period`() {
        // A peer in range must never drop off the Nearby list between refreshes.
        assertTrue(SEEN_REFRESH_MS < com.beacon.NEARBY_GRACE_PERIOD_MS)
    }

    @Test
    fun `an address that never resolved is never refreshed as seen`() {
        assertFalse(schedule.shouldRefreshSeen(address))

        schedule.tryStartResolve(address)
        schedule.onResolveFinished(address, succeeded = false)
        now += SEEN_REFRESH_MS
        assertFalse(schedule.shouldRefreshSeen(address))
    }

    @Test
    fun `clear forgets everything`() {
        schedule.tryStartResolve(address)
        schedule.onResolveFinished(address, succeeded = true)

        schedule.clear()

        assertTrue(schedule.tryStartResolve(address))
    }
}
