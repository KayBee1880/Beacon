package com.beacon

import com.beacon.ble.PeerDiscovery
import com.beacon.data.Identity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * D-112: Bluetooth discovery runs while anything holds it: Beacon's screen while it
 * exists, and BeaconService while it runs (when "Receive with Beacon closed" is on). With
 * the switch off only the screen holds it, so discovery behaves as it did before D-112;
 * with it on, the service keeps it going after the screen closes. One owner of start and
 * stop, so the two never fight over it.
 *
 * Main thread only: called from composition and from the service's callbacks, and
 * PeerDiscovery's start and stop expect the main thread. The scope must run there too.
 */
class DiscoveryKeeper(
    private val identities: Flow<Identity?>,
    private val peerDiscovery: PeerDiscovery,
    private val scope: CoroutineScope
) {
    private val holders = mutableSetOf<Any>()
    private var job: Job? = null

    val isRunning: Boolean get() = job != null

    fun hold(holder: Any) {
        if (!holders.add(holder) || holders.size > 1) return
        // Discovery needs this phone's identity; on a new install it appears after setup.
        job = scope.launch {
            identities.distinctUntilChanged().collect { identity ->
                peerDiscovery.stop()
                if (identity != null) peerDiscovery.start(identity)
            }
        }
    }

    fun release(holder: Any) {
        if (!holders.remove(holder) || holders.isNotEmpty()) return
        job?.cancel()
        job = null
        peerDiscovery.stop()
    }
}
