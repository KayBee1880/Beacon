package com.beacon.ble

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.beacon.diagnostics.BeaconLog
import com.beacon.data.ConversationRepository
import com.beacon.data.Identity
import com.beacon.data.MessageRepository
import com.beacon.data.PeerRepository
import com.beacon.data.RelayEnvelopeRepository
import kotlinx.coroutines.CoroutineScope
import java.util.concurrent.ConcurrentHashMap

// Permission checks happen upstream, gating whether start() is ever called; see BlePermissions.kt.
@SuppressLint("MissingPermission")
class BlePeripheralRole(
    private val context: Context,
    private val scope: CoroutineScope,
    private val conversationRepository: ConversationRepository,
    private val messageRepository: MessageRepository,
    private val peerRepository: PeerRepository,
    private val relayEnvelopeRepository: RelayEnvelopeRepository,
    private val resolvedIdentityPublicKeys: () -> Collection<String>
) {
    private val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

    private var advertiser: BluetoothLeAdvertiser? = null
    private var gattServer: BluetoothGattServer? = null
    private var chatGattServer: ChatGattServer? = null
    private var txCharacteristic: BluetoothGattCharacteristic? = null

    private var publicKeyBytes: ByteArray = ByteArray(0)
    private var displayNameBytes: ByteArray = ByteArray(0)
    // Milestone 6 (D-030): served the same read-only way as the two fields above.
    private var encryptionPublicKeyBytes: ByteArray = ByteArray(0)
    private var encryptionPublicKeySignatureBytes: ByteArray = ByteArray(0)

    // Devices that have written ENABLE_NOTIFICATION_VALUE to TX's CCCD: notifying a
    // device that hasn't subscribed yet would silently go nowhere, so this is checked
    // before every notify attempt (see sendToDevice below).
    private val subscribedDeviceAddresses = ConcurrentHashMap.newKeySet<String>()

    // D-100: frames cross the link in pieces sized to each link's MTU. Writes from each
    // connected device are put back together per device; notifications to each device go
    // one at a time, the next only after onNotificationSent, since Android drops or
    // refuses a notification sent while another to that device is still in flight.
    private val reassemblerByDeviceAddress = ConcurrentHashMap<String, FrameReassembler>()
    private val maxValueBytesByDeviceAddress = ConcurrentHashMap<String, Int>()
    private val notifyLock = Any()
    private val notifyQueueByDeviceAddress = HashMap<String, ArrayDeque<ByteArray>>()
    private val notifyInFlightAddresses = HashSet<String>()
    // D-104: a count of notifications started per device, so a watchdog can tell whether
    // the one it was set for is still waiting for onNotificationSent.
    private val notifySequenceByDeviceAddress = HashMap<String, Long>()
    // D-104: how many onNotificationSent callbacks per device to ignore because the
    // watchdog already moved on without them; a late one would otherwise start a second
    // piece while one is in flight.
    private val lateCallbacksToIgnoreByDeviceAddress = HashMap<String, Int>()
    private val watchdogHandler = Handler(Looper.getMainLooper())

    // D-072: Android tracks only one in-flight addService per GATT server, so services are
    // registered one at a time, each only after the previous one's onServiceAdded, and
    // advertising waits until the last one is in. start() runs on the main thread and
    // onServiceAdded on a Binder thread, hence the lock.
    private val serviceSetupLock = Any()
    private val pendingServices = ArrayDeque<BluetoothGattService>()
    private var pendingAdvertisement: Pair<AdvertiseSettings, AdvertiseData>? = null

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            BeaconLog.w(TAG, "Advertising failed to start, error code $errorCode")
        }
    }

    private val gattServerCallback = object : BluetoothGattServerCallback() {
        override fun onServiceAdded(status: Int, service: BluetoothGattService) {
            val next: BluetoothGattService?
            val advertisement: Pair<AdvertiseSettings, AdvertiseData>?
            synchronized(serviceSetupLock) {
                // Not the service we're waiting on: a late callback from a server stop()
                // already closed (stop() empties the queue), nothing to advance.
                if (pendingServices.firstOrNull()?.uuid != service.uuid) return
                pendingServices.removeFirst()
                if (status != BluetoothGatt.GATT_SUCCESS) {
                    pendingServices.clear()
                    pendingAdvertisement = null
                    BeaconLog.w(TAG, "GATT service ${service.uuid} failed to register, status $status; not advertising")
                    return
                }
                next = pendingServices.firstOrNull()
                advertisement = if (next == null) pendingAdvertisement.also { pendingAdvertisement = null } else null
            }
            if (next != null) {
                addServiceOrAbort(next)
            } else if (advertisement != null) {
                BeaconLog.d(TAG, "All GATT services registered; starting advertising")
                advertiser?.startAdvertising(advertisement.first, advertisement.second, advertiseCallback)
            }
        }

        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                subscribedDeviceAddresses.remove(device.address)
                reassemblerByDeviceAddress.remove(device.address)
                maxValueBytesByDeviceAddress.remove(device.address)
                synchronized(notifyLock) {
                    notifyQueueByDeviceAddress.remove(device.address)
                    notifyInFlightAddresses.remove(device.address)
                    notifySequenceByDeviceAddress.remove(device.address)
                    lateCallbacksToIgnoreByDeviceAddress.remove(device.address)
                }
                chatGattServer?.onDeviceDisconnected(device)
            }
        }

        // D-100: the central asks for a bigger MTU right after connecting (ChatConnection);
        // until this arrives, pieces stay at the default size.
        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            maxValueBytesByDeviceAddress[device.address] = FrameChunks.maxValueBytesForMtu(mtu)
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            // D-104: the callback for a piece the watchdog already gave up waiting for.
            val late = synchronized(notifyLock) {
                val pending = lateCallbacksToIgnoreByDeviceAddress[device.address] ?: 0
                if (pending > 0) lateCallbacksToIgnoreByDeviceAddress[device.address] = pending - 1
                pending > 0
            }
            if (late) return
            if (status != BluetoothGatt.GATT_SUCCESS) {
                BeaconLog.w(TAG, "Notification to ${device.address} failed, status $status")
                synchronized(notifyLock) { dropRestOfFrame(device.address) }
            }
            sendNextNotification(device)
        }

        override fun onCharacteristicReadRequest(
            device: BluetoothDevice,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic
        ) {
            val value = when (characteristic.uuid) {
                BeaconGattProfile.PUBLIC_KEY_CHARACTERISTIC_UUID -> publicKeyBytes
                BeaconGattProfile.DISPLAY_NAME_CHARACTERISTIC_UUID -> displayNameBytes
                BeaconGattProfile.ENCRYPTION_PUBLIC_KEY_CHARACTERISTIC_UUID -> encryptionPublicKeyBytes
                BeaconGattProfile.ENCRYPTION_PUBLIC_KEY_SIGNATURE_CHARACTERISTIC_UUID -> encryptionPublicKeySignatureBytes
                else -> null
            }
            if (value == null) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                return
            }
            if (offset > value.size) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_INVALID_OFFSET, offset, null)
                return
            }
            gattServer?.sendResponse(
                device,
                requestId,
                BluetoothGatt.GATT_SUCCESS,
                offset,
                value.copyOfRange(offset, value.size)
            )
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray
        ) {
            // D-100: each write is one piece of a frame; ChatGattServer only ever sees whole
            // frames. Pieces are sized to fit one write, so a prepared (long) write never
            // comes from Beacon and isn't handled.
            var status = BluetoothGatt.GATT_SUCCESS
            if (characteristic.uuid == BeaconGattProfile.RX_CHARACTERISTIC_UUID && !preparedWrite) {
                val reassembler = reassemblerByDeviceAddress.getOrPut(device.address) { FrameReassembler() }
                val handled = reassembler.accept(value)?.let { frame -> chatGattServer?.onWrite(device, frame) } ?: true
                // D-106: refused on the frame's last piece, which is the write the sender
                // is waiting on to call the frame sent.
                if (!handled) status = BeaconGattProfile.SESSION_UNKNOWN_STATUS
            }
            if (responseNeeded) {
                gattServer?.sendResponse(device, requestId, status, offset, null)
            }
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice,
            requestId: Int,
            descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray
        ) {
            if (descriptor.uuid == BeaconGattProfile.CLIENT_CHARACTERISTIC_CONFIG_UUID) {
                if (value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)) {
                    subscribedDeviceAddresses.add(device.address)
                } else {
                    subscribedDeviceAddresses.remove(device.address)
                }
            }
            if (responseNeeded) {
                gattServer?.sendResponse(device, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
            }
        }
    }

    fun start(identity: Identity) {
        publicKeyBytes = identity.publicKey.toByteArray(Charsets.UTF_8)
        displayNameBytes = identity.displayName.toByteArray(Charsets.UTF_8)
        encryptionPublicKeyBytes = identity.encryptionPublicKey.toByteArray(Charsets.UTF_8)
        encryptionPublicKeySignatureBytes = identity.encryptionPublicKeySignature.toByteArray(Charsets.UTF_8)

        chatGattServer = ChatGattServer(
            context = context,
            identity = identity,
            conversationRepository = conversationRepository,
            messageRepository = messageRepository,
            peerRepository = peerRepository,
            relayEnvelopeRepository = relayEnvelopeRepository,
            resolvedIdentityPublicKeys = resolvedIdentityPublicKeys,
            scope = scope,
            sendToDevice = ::sendToDevice
        )

        val identityService = buildIdentityService()
        val messagingService = buildMessagingService()
        txCharacteristic = messagingService.getCharacteristic(BeaconGattProfile.TX_CHARACTERISTIC_UUID)

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        val data = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(BeaconGattProfile.ADVERTISING_UUID)
            .addServiceData(BeaconGattProfile.ADVERTISING_UUID, BeaconGattProfile.fingerprint(identity.publicKey))
            .build()

        advertiser = bluetoothManager.adapter?.bluetoothLeAdvertiser

        // Queue first, then open: onServiceAdded must find both the services and the
        // advertisement already waiting. Advertising itself starts from onServiceAdded.
        synchronized(serviceSetupLock) {
            pendingServices.clear()
            pendingServices.addLast(identityService)
            pendingServices.addLast(messagingService)
            pendingAdvertisement = settings to data
        }
        gattServer = bluetoothManager.openGattServer(context, gattServerCallback)
        if (gattServer == null) {
            synchronized(serviceSetupLock) {
                pendingServices.clear()
                pendingAdvertisement = null
            }
            BeaconLog.w(TAG, "openGattServer returned null; not advertising")
            return
        }
        addServiceOrAbort(identityService)
    }

    // addService returning false means the request never reached the stack, so no
    // onServiceAdded will follow: abandon the rest of the setup rather than wait forever.
    private fun addServiceOrAbort(service: BluetoothGattService) {
        if (gattServer?.addService(service) != true) {
            synchronized(serviceSetupLock) {
                pendingServices.clear()
                pendingAdvertisement = null
            }
            BeaconLog.w(TAG, "addService(${service.uuid}) was rejected; not advertising")
        }
    }

    fun stop() {
        synchronized(serviceSetupLock) {
            pendingServices.clear()
            pendingAdvertisement = null
        }
        // D-108: as in BleCentralRole.stop, this can run while Bluetooth is turning off,
        // when some Android versions throw instead of stopping what's already gone.
        try {
            advertiser?.stopAdvertising(advertiseCallback)
        } catch (e: IllegalStateException) {
            BeaconLog.d(TAG, "Advertising already stopped with Bluetooth")
        }
        advertiser = null
        gattServer?.close()
        gattServer = null
        chatGattServer = null
        txCharacteristic = null
        subscribedDeviceAddresses.clear()
        reassemblerByDeviceAddress.clear()
        maxValueBytesByDeviceAddress.clear()
        synchronized(notifyLock) {
            notifyQueueByDeviceAddress.clear()
            notifyInFlightAddresses.clear()
            notifySequenceByDeviceAddress.clear()
            lateCallbacksToIgnoreByDeviceAddress.clear()
        }
        watchdogHandler.removeCallbacksAndMessages(null)
    }

    // D-100: queues the frame's pieces for this device and starts sending if nothing to
    // it is in flight; onNotificationSent sends the rest one at a time.
    private fun sendToDevice(device: BluetoothDevice, bytes: ByteArray) {
        if (txCharacteristic == null) return
        if (device.address !in subscribedDeviceAddresses) {
            BeaconLog.w(TAG, "Not sending to ${device.address}: not subscribed to TX notifications")
            return
        }
        val maxValueBytes = maxValueBytesByDeviceAddress[device.address] ?: DEFAULT_MAX_VALUE_BYTES
        val chunks = FrameChunks.split(bytes, maxValueBytes)
        val startNow = synchronized(notifyLock) {
            notifyQueueByDeviceAddress.getOrPut(device.address) { ArrayDeque() }.addAll(chunks)
            notifyInFlightAddresses.add(device.address)
        }
        if (startNow) sendNextNotification(device)
    }

    // This 3-arg overload alone covers minSdk 26-34, same reasoning as BleCentralRole's
    // onCharacteristicRead: the platform's API 33+ overload delegates to it when unused.
    // Under notifyLock, so two devices' notifications can't swap the shared characteristic's
    // value between setValue and notify. A notification that doesn't start drops the rest
    // of its frame (the receiver throws the partial frame away when the next one's FIRST
    // piece arrives) and moves on to the next frame.
    @Suppress("DEPRECATION")
    private fun sendNextNotification(device: BluetoothDevice) {
        synchronized(notifyLock) {
            while (true) {
                val queue = notifyQueueByDeviceAddress[device.address]
                val chunk = queue?.removeFirstOrNull()
                val characteristic = txCharacteristic
                val server = gattServer
                if (chunk == null || characteristic == null || server == null) {
                    notifyQueueByDeviceAddress.remove(device.address)
                    notifyInFlightAddresses.remove(device.address)
                    return
                }
                characteristic.setValue(chunk)
                if (server.notifyCharacteristicChanged(device, characteristic, false)) {
                    armNotificationWatchdog(device)
                    return
                }
                BeaconLog.w(TAG, "Notification to ${device.address} didn't start; dropping the rest of that frame")
                dropRestOfFrame(device.address)
            }
        }
    }

    // Called with notifyLock held. D-104: every piece waits for onNotificationSent before
    // the next goes, and if that callback never comes, every later frame to this device
    // waits forever: on the two-phone test the LG stopped answering the S22 entirely
    // (no acks, no attachment answers) with nothing logged. If the callback hasn't come
    // in time, assume the piece went (it usually has; the callback is what got lost) and
    // carry on. A piece that really didn't go only costs its frame, which the receiver
    // drops when the next frame's first piece arrives.
    private fun armNotificationWatchdog(device: BluetoothDevice) {
        val sequence = (notifySequenceByDeviceAddress[device.address] ?: 0L) + 1
        notifySequenceByDeviceAddress[device.address] = sequence
        watchdogHandler.postDelayed({
            val stillWaiting = synchronized(notifyLock) {
                val waiting = device.address in notifyInFlightAddresses &&
                    notifySequenceByDeviceAddress[device.address] == sequence
                if (waiting) {
                    lateCallbacksToIgnoreByDeviceAddress[device.address] =
                        (lateCallbacksToIgnoreByDeviceAddress[device.address] ?: 0) + 1
                }
                waiting
            }
            if (stillWaiting) {
                BeaconLog.w(TAG, "No onNotificationSent from ${device.address} within ${NOTIFICATION_SENT_TIMEOUT_MS}ms; sending the next piece anyway")
                sendNextNotification(device)
            }
        }, NOTIFICATION_SENT_TIMEOUT_MS)
    }

    // Called with notifyLock held: skips the queued pieces up to the next frame's first.
    private fun dropRestOfFrame(deviceAddress: String) {
        val queue = notifyQueueByDeviceAddress[deviceAddress] ?: return
        while (queue.isNotEmpty() && !FrameChunks.isFirst(queue.first())) queue.removeFirst()
    }

    private fun buildIdentityService(): BluetoothGattService {
        val service = BluetoothGattService(
            BeaconGattProfile.IDENTITY_SERVICE_UUID,
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )
        service.addCharacteristic(
            BluetoothGattCharacteristic(
                BeaconGattProfile.PUBLIC_KEY_CHARACTERISTIC_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            )
        )
        service.addCharacteristic(
            BluetoothGattCharacteristic(
                BeaconGattProfile.DISPLAY_NAME_CHARACTERISTIC_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            )
        )
        service.addCharacteristic(
            BluetoothGattCharacteristic(
                BeaconGattProfile.ENCRYPTION_PUBLIC_KEY_CHARACTERISTIC_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            )
        )
        service.addCharacteristic(
            BluetoothGattCharacteristic(
                BeaconGattProfile.ENCRYPTION_PUBLIC_KEY_SIGNATURE_CHARACTERISTIC_UUID,
                BluetoothGattCharacteristic.PROPERTY_READ,
                BluetoothGattCharacteristic.PERMISSION_READ
            )
        )
        return service
    }

    // Milestone 3 (docs/04 §5): RX is write-only (central → peripheral), TX is
    // notify-only (peripheral → central); see ChatGattServer for the actual protocol
    // this service's bytes carry.
    private fun buildMessagingService(): BluetoothGattService {
        val service = BluetoothGattService(
            BeaconGattProfile.MESSAGING_SERVICE_UUID,
            BluetoothGattService.SERVICE_TYPE_PRIMARY
        )
        service.addCharacteristic(
            BluetoothGattCharacteristic(
                BeaconGattProfile.RX_CHARACTERISTIC_UUID,
                BluetoothGattCharacteristic.PROPERTY_WRITE,
                BluetoothGattCharacteristic.PERMISSION_WRITE
            )
        )
        val tx = BluetoothGattCharacteristic(
            BeaconGattProfile.TX_CHARACTERISTIC_UUID,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ
        )
        tx.addDescriptor(
            BluetoothGattDescriptor(
                BeaconGattProfile.CLIENT_CHARACTERISTIC_CONFIG_UUID,
                BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
            )
        )
        service.addCharacteristic(tx)
        return service
    }

    private companion object {
        const val TAG = "BlePeripheralRole"
        // D-104: a notification's onNotificationSent normally comes within a connection
        // interval or two (the test phones settle at 30 to 45 ms); this is well past that,
        // and short enough that even a phone that never sends the callback costs each
        // piece only a moment instead of the whole conversation.
        const val NOTIFICATION_SENT_TIMEOUT_MS = 600L
    }
}
