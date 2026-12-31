package com.beacon.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.SystemClock
import android.util.Base64
import com.beacon.crypto.IdentityKeyStore
import com.beacon.diagnostics.BeaconLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

// Permission checks happen upstream, gating whether start() is ever called; see BlePermissions.kt.
@SuppressLint("MissingPermission")
class BleCentralRole(
    private val context: Context,
    private val scope: CoroutineScope,
    // encryptionPublicKey is null if the peer doesn't yet expose one (pre-Milestone-6
    // build) or its signature failed verification (docs/07 §4); a resolve is not failed
    // outright for this, the peer's core identity already verified, only relaying to
    // them stays unavailable until a resolve succeeds with a verified key.
    private val onPeerResolved: suspend (
        publicKey: String,
        displayName: String,
        deviceAddress: String,
        encryptionPublicKey: String?
    ) -> Unit,
    // D-075: an advertisement from an address resolved within RESOLVE_REFRESH_MS, at most
    // once per SEEN_REFRESH_MS: the peer is still here, with no reconnect needed to know it.
    private val onPeerSeen: suspend (publicKey: String, deviceAddress: String) -> Unit
) {
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    // D-075: whether a scan result opens a resolve connection, only refreshes last-seen,
    // or does nothing; also still guards against a second resolve while one's in flight.
    // elapsedRealtime, not wall-clock time: these are intervals, and must not jump if the
    // user changes the phone's clock.
    private val resolveSchedule = ResolveSchedule { SystemClock.elapsedRealtime() }

    private val _rssiByPeerId = MutableStateFlow<Map<String, Int>>(emptyMap())
    val rssiByPeerId: StateFlow<Map<String, Int>> = _rssiByPeerId

    // D-018: which identity public key a given BLE device address resolved to, kept in
    // memory only (never persisted, a device's current BLE address is transient
    // background data, same treatment as RSSI above, not identity). This is what lets
    // BlePeripheralRole verify a chat handshake's signature against the right peer
    // without a second, redundant resolve connection.
    private val _identityPublicKeyByDeviceAddress = MutableStateFlow<Map<String, String>>(emptyMap())
    val identityPublicKeyByDeviceAddress: StateFlow<Map<String, String>> = _identityPublicKeyByDeviceAddress

    // D-077: the reverse direction, for connecting out to a peer: the address that peer
    // was most recently heard advertising from. The map above keeps every address a peer
    // has ever resolved at, oldest first, and phones change addresses (a restart of the
    // app alone starts advertising under a new one); connecting to an old one just sits
    // on "Connecting…". Updated on every resolve and every advertisement from a resolved
    // address, so it follows the peer as it rotates.
    private val _latestDeviceAddressByPeerId = MutableStateFlow<Map<String, String>>(emptyMap())
    val latestDeviceAddressByPeerId: StateFlow<Map<String, String>> = _latestDeviceAddressByPeerId

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device ?: return
            val address = device.address
            if (resolveSchedule.tryStartResolve(address)) {
                resolveIdentity(device, result.rssi)
                return
            }
            val publicKey = _identityPublicKeyByDeviceAddress.value[address] ?: return
            // Only written when it actually changes, so a peer advertising several times a
            // second doesn't push a new StateFlow value each time.
            if (_latestDeviceAddressByPeerId.value[publicKey] != address) {
                _latestDeviceAddressByPeerId.update { it + (publicKey to address) }
            }
            if (resolveSchedule.shouldRefreshSeen(address)) {
                _rssiByPeerId.update { it + (publicKey to result.rssi) }
                scope.launch { onPeerSeen(publicKey, address) }
            }
        }

        override fun onScanFailed(errorCode: Int) {
            BeaconLog.w(TAG, "Scan failed to start, error code $errorCode")
        }
    }

    fun start() {
        val filter = ScanFilter.Builder()
            .setServiceUuid(BeaconGattProfile.ADVERTISING_UUID)
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
            .build()
        bluetoothManager.adapter?.bluetoothLeScanner?.startScan(listOf(filter), settings, scanCallback)
    }

    fun stop() {
        // D-108: stop() now also runs as Bluetooth is turning off, and some Android
        // versions throw from stopScan once the adapter isn't fully on. The scan is gone
        // with the adapter anyway; the clean-up below still has to happen.
        try {
            bluetoothManager.adapter?.bluetoothLeScanner?.stopScan(scanCallback)
        } catch (e: IllegalStateException) {
            BeaconLog.d(TAG, "Scan already stopped with Bluetooth")
        }
        resolveSchedule.clear()
        _rssiByPeerId.value = emptyMap()
        _identityPublicKeyByDeviceAddress.value = emptyMap()
        _latestDeviceAddressByPeerId.value = emptyMap()
    }

    private fun resolveIdentity(device: BluetoothDevice, rssi: Int) {
        var resolvedPublicKey: String? = null
        var resolvedDisplayName: String? = null
        var resolvedEncryptionPublicKey: String? = null
        var succeeded = false
        // D-081: a resolve ends exactly once, either on the disconnect callback or on the
        // timeout below, whichever comes first.
        val finished = AtomicBoolean(false)
        var timeoutJob: Job? = null
        // D-082: which step this resolve is on, so a timeout says where it stalled. The
        // LG has no adb; its Diagnostics screen is the only place this shows up. Written
        // from GATT callback threads and read by the timeout; a stale read only means a
        // slightly out-of-date word in a warning, so no extra synchronization.
        var stage = "connecting"

        // A read that's refused never gets a callback, which would stall this resolve
        // until the timeout; refused means give up now.
        fun read(gatt: BluetoothGatt, characteristicUuid: UUID) {
            stage = "reading ${characteristicName(characteristicUuid)}"
            val characteristic = gatt
                .getService(BeaconGattProfile.IDENTITY_SERVICE_UUID)
                ?.getCharacteristic(characteristicUuid)
            if (characteristic == null) {
                BeaconLog.w(TAG, "Resolve of ${device.address}: no ${characteristicName(characteristicUuid)} characteristic")
                gatt.disconnect()
            } else if (!gatt.readCharacteristic(characteristic)) {
                BeaconLog.w(TAG, "Resolve of ${device.address}: $stage refused")
                gatt.disconnect()
            }
        }

        fun finish(gatt: BluetoothGatt) {
            if (!finished.compareAndSet(false, true)) return
            timeoutJob?.cancel()
            resolveSchedule.onResolveFinished(device.address, succeeded)
            gatt.close()
        }

        val gattCallback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                when (newState) {
                    BluetoothProfile.STATE_CONNECTED -> {
                        stage = "waiting to discover services"
                        // D-082: a short pause before service discovery, a widely used
                        // workaround for Android stacks that lose a discovery started
                        // while the link is still settling its connection parameters.
                        // Suspected on the LG G8 (Android 10), whose resolves of the S22
                        // stalled until D-081's timeout.
                        scope.launch {
                            delay(DISCOVER_SERVICES_DELAY_MS)
                            if (finished.get()) return@launch
                            stage = "discovering services"
                            if (!gatt.discoverServices()) {
                                BeaconLog.w(TAG, "Resolve of ${device.address}: discoverServices refused")
                                gatt.disconnect()
                            }
                        }
                    }
                    BluetoothProfile.STATE_DISCONNECTED -> finish(gatt)
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                if (gatt.getService(BeaconGattProfile.IDENTITY_SERVICE_UUID) == null) {
                    BeaconLog.w(TAG, "Resolve of ${device.address}: no identity service (discovery status $status)")
                    gatt.disconnect()
                } else {
                    read(gatt, BeaconGattProfile.PUBLIC_KEY_CHARACTERISTIC_UUID)
                }
            }

            // This 3-arg overload alone covers minSdk 26-34: the platform's API 33+ 4-arg override delegates to it.
            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override fun onCharacteristicRead(
                gatt: BluetoothGatt,
                characteristic: BluetoothGattCharacteristic,
                status: Int
            ) {
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    BeaconLog.w(TAG, "Resolve of ${device.address}: read of ${characteristic.uuid} failed, status $status")
                    gatt.disconnect()
                    return
                }
                val value = characteristic.value ?: run {
                    gatt.disconnect()
                    return
                }
                when (characteristic.uuid) {
                    BeaconGattProfile.PUBLIC_KEY_CHARACTERISTIC_UUID -> {
                        resolvedPublicKey = String(value, StandardCharsets.UTF_8)
                        read(gatt, BeaconGattProfile.DISPLAY_NAME_CHARACTERISTIC_UUID)
                    }
                    BeaconGattProfile.DISPLAY_NAME_CHARACTERISTIC_UUID -> {
                        resolvedDisplayName = String(value, StandardCharsets.UTF_8)
                        read(gatt, BeaconGattProfile.ENCRYPTION_PUBLIC_KEY_CHARACTERISTIC_UUID)
                    }
                    BeaconGattProfile.ENCRYPTION_PUBLIC_KEY_CHARACTERISTIC_UUID -> {
                        resolvedEncryptionPublicKey = String(value, StandardCharsets.UTF_8)
                        read(gatt, BeaconGattProfile.ENCRYPTION_PUBLIC_KEY_SIGNATURE_CHARACTERISTIC_UUID)
                    }
                    BeaconGattProfile.ENCRYPTION_PUBLIC_KEY_SIGNATURE_CHARACTERISTIC_UUID -> {
                        val publicKey = resolvedPublicKey
                        val displayName = resolvedDisplayName
                        val encryptionPublicKey = resolvedEncryptionPublicKey
                        val signatureBase64 = String(value, StandardCharsets.UTF_8)
                        if (publicKey != null && displayName != null) {
                            // D-030: verified here, once, at resolve time, not re-verified
                            // by every later caller that reads it back off the Peer row.
                            val verifiedEncryptionPublicKey = encryptionPublicKey?.takeIf {
                                verifyEncryptionPublicKey(publicKey, it, signatureBase64)
                            }
                            _rssiByPeerId.update { it + (publicKey to rssi) }
                            _identityPublicKeyByDeviceAddress.update { it + (device.address to publicKey) }
                            _latestDeviceAddressByPeerId.update { it + (publicKey to device.address) }
                            succeeded = true
                            scope.launch {
                                onPeerResolved(publicKey, displayName, device.address, verifiedEncryptionPublicKey)
                            }
                        }
                        gatt.disconnect()
                    }
                }
            }
        }

        // null means the request never reached the stack (e.g. Bluetooth turned off), so no
        // callback will ever arrive to finish this resolve: finish it here instead, or the
        // address would stay "resolving" and never be tried again.
        val gatt = device.connectGatt(context, false, gattCallback) ?: run {
            resolveSchedule.onResolveFinished(device.address, succeeded = false)
            return
        }
        // D-081: a resolve whose connection or reads stall never reaches the disconnect
        // callback, and an address left "resolving" is never tried again. Seen on the LG
        // G8 on 2026-12-28: it connected to the S22 and then went silent, never finding it.
        timeoutJob = scope.launch {
            delay(RESOLVE_TIMEOUT_MS)
            if (!finished.get()) {
                BeaconLog.w(TAG, "Resolve of ${device.address} timed out after ${RESOLVE_TIMEOUT_MS}ms while $stage")
                gatt.disconnect()
                finish(gatt)
            }
        }
    }


    // D-082: readable names for the Diagnostics warnings above.
    private fun characteristicName(uuid: UUID): String = when (uuid) {
        BeaconGattProfile.PUBLIC_KEY_CHARACTERISTIC_UUID -> "public key"
        BeaconGattProfile.DISPLAY_NAME_CHARACTERISTIC_UUID -> "display name"
        BeaconGattProfile.ENCRYPTION_PUBLIC_KEY_CHARACTERISTIC_UUID -> "encryption key"
        BeaconGattProfile.ENCRYPTION_PUBLIC_KEY_SIGNATURE_CHARACTERISTIC_UUID -> "encryption key signature"
        else -> uuid.toString()
    }

    private fun verifyEncryptionPublicKey(peerPublicKey: String, encryptionPublicKeyBase64: String, signatureBase64: String): Boolean =
        try {
            val encryptionPublicKeyBytes = Base64.decode(encryptionPublicKeyBase64, Base64.NO_WRAP)
            val signatureBytes = Base64.decode(signatureBase64, Base64.NO_WRAP)
            IdentityKeyStore.verify(peerPublicKey, encryptionPublicKeyBytes, signatureBytes)
        } catch (e: Exception) {
            BeaconLog.w(TAG, "Malformed encryption key or signature", e)
            false
        }

    private companion object {
        const val TAG = "BleCentralRole"
    }
}
