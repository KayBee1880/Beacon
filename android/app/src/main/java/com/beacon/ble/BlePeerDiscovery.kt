package com.beacon.ble

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.beacon.data.ConversationRepository
import com.beacon.diagnostics.BeaconLog
import com.beacon.data.Identity
import com.beacon.data.IdentityRepository
import com.beacon.data.MessageRepository
import com.beacon.data.PeerRepository
import com.beacon.data.RelayEnvelopeRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow

interface PeerDiscovery {
    val rssiByPeerId: StateFlow<Map<String, Int>>
    // D-077: where to connect to reach a peer right now (its most recent address). The
    // full address-to-identity map stays inside BleCentralRole: its only other use is
    // the handshake identity check (D-073), which takes just the keys.
    val latestDeviceAddressByPeerId: StateFlow<Map<String, String>>
    fun start(identity: Identity)
    fun stop()
}

class BlePeerDiscovery(
    context: Context,
    identityRepository: IdentityRepository,
    peerRepository: PeerRepository,
    conversationRepository: ConversationRepository,
    messageRepository: MessageRepository,
    relayEnvelopeRepository: RelayEnvelopeRepository,
    activeChatConnections: ActiveChatConnections,
    scope: CoroutineScope
) : PeerDiscovery {

    // D-021: reacts to central's resolves alongside PeerRepository, driving background
    // retries independently of any open ChatScreen.
    private val retryCoordinator = MessageRetryCoordinator(
        context = context,
        identityRepository = identityRepository,
        conversationRepository = conversationRepository,
        messageRepository = messageRepository,
        peerRepository = peerRepository,
        relayEnvelopeRepository = relayEnvelopeRepository,
        activeConnections = activeChatConnections,
        scope = scope
    )

    // D-034: reacts to every resolve, not just ones with a message waiting, the behavior
    // that actually makes this device part of a mesh rather than just a retrying sender.
    private val relayGossipCoordinator = RelayGossipCoordinator(
        context = context,
        identityRepository = identityRepository,
        conversationRepository = conversationRepository,
        messageRepository = messageRepository,
        peerRepository = peerRepository,
        relayEnvelopeRepository = relayEnvelopeRepository,
        activeConnections = activeChatConnections,
        scope = scope
    )

    private val central = BleCentralRole(
        context = context,
        scope = scope,
        onPeerResolved = { publicKey, displayName, deviceAddress, encryptionPublicKey ->
            peerRepository.recordSeen(publicKey, displayName, System.currentTimeMillis(), encryptionPublicKey)
            retryCoordinator.onPeerResolved(publicKey, deviceAddress)
            relayGossipCoordinator.onPeerResolved(publicKey, deviceAddress)
        },
        // D-075: the coordinators were previously poked on every (near-constant) resolve;
        // now resolves are at most once a minute per address, so a periodic "still here"
        // gives them the same chance to act in between. Each applies its own throttle
        // (pending-message backoff, D-034's five-minute gossip limit), so this is cheap.
        onPeerSeen = { publicKey, deviceAddress ->
            peerRepository.markSeen(publicKey, System.currentTimeMillis())
            retryCoordinator.onPeerResolved(publicKey, deviceAddress)
            relayGossipCoordinator.onPeerResolved(publicKey, deviceAddress)
        }
    )

    // Declared after central, deliberately: it needs central's resolved identities to
    // hand to ChatGattServer (D-073), so central has to exist first. Only the keys are
    // passed, not the addresses they were seen at, so the server can't fall back into
    // matching on an address that real phones rotate.
    private val peripheral = BlePeripheralRole(
        context = context,
        scope = scope,
        conversationRepository = conversationRepository,
        messageRepository = messageRepository,
        peerRepository = peerRepository,
        relayEnvelopeRepository = relayEnvelopeRepository,
        resolvedIdentityPublicKeys = { central.identityPublicKeyByDeviceAddress.value.values }
    )

    override val rssiByPeerId: StateFlow<Map<String, Int>> = central.rssiByPeerId
    override val latestDeviceAddressByPeerId: StateFlow<Map<String, String>> =
        central.latestDeviceAddressByPeerId

    // D-108: Bluetooth turned off takes the scan, the advertisement and the GATT server
    // down with it, and turned back on brings none of them back. Before this, a phone
    // whose Bluetooth had been off stayed invisible and deaf until Beacon's screen was
    // closed and reopened: messages waiting for it, or from it, never went. So discovery
    // follows the adapter: the roles stop when it goes off and start again when it's on.
    private val appContext = context.applicationContext
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
    // Set between start() and stop(); main thread only (start/stop come from DiscoveryKeeper
    // on the main thread, D-112, and the receiver below runs there too), so no locking.
    private var startedIdentity: Identity? = null
    private var rolesRunning = false

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> {
                    BeaconLog.d(TAG, "Bluetooth is on; starting discovery again")
                    startedIdentity?.let(::startRoles)
                }
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    if (rolesRunning) BeaconLog.d(TAG, "Bluetooth is going off; stopping discovery")
                    stopRoles()
                }
            }
        }
    }

    override fun start(identity: Identity) {
        startedIdentity = identity
        ContextCompat.registerReceiver(
            appContext,
            bluetoothStateReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        // Started with Bluetooth off: the receiver starts the roles once it's on.
        if (bluetoothManager.adapter?.isEnabled == true) startRoles(identity)
    }

    override fun stop() {
        startedIdentity = null
        try {
            appContext.unregisterReceiver(bluetoothStateReceiver)
        } catch (e: IllegalArgumentException) {
            // Not registered: stop() without a start(), nothing to undo.
        }
        stopRoles()
    }

    private fun startRoles(identity: Identity) {
        if (rolesRunning) return
        rolesRunning = true
        peripheral.start(identity)
        central.start()
    }

    private fun stopRoles() {
        if (!rolesRunning) return
        rolesRunning = false
        central.stop()
        peripheral.stop()
    }

    private companion object {
        const val TAG = "BlePeerDiscovery"
    }
}
