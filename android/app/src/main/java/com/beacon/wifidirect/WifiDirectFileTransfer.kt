package com.beacon.wifidirect

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import com.beacon.diagnostics.BeaconLog
import com.beacon.crypto.CryptoService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import javax.crypto.SecretKey
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val TRANSFER_PORT = 8988
private const val SOCKET_TIMEOUT_MS = 15_000
private const val CONNECTION_TIMEOUT_MS = 30_000L
// D-099: the sender tries to join the receiver's group up to this many times. On the
// first real failure the receiver's group was on the air and found by the scan, but the
// LG never answered the association ("assoc_no_ack_received") and the S22's supplicant
// gave up after about 13 s. A fresh connect a moment later is the cheap cure.
private const val JOIN_ATTEMPTS = 3
// D-099: one join attempt's wait for groupFormed. The supplicant reports its own failure
// in about 13 s, so 20 s covers a slow success without wasting the retry budget.
private const val JOIN_ATTEMPT_TIMEOUT_MS = 20_000L
private const val JOIN_RETRY_DELAY_MS = 2_000L
// D-078: how long the hosting receiver waits for the sender to join its group and open
// the data socket. Joining means a scan plus a WPA2 handshake plus DHCP on the sender's
// side, all after the BLE response arrives, so this is the whole join budget, not just a
// socket accept. D-099: raised from 45 s so all JOIN_ATTEMPTS (3 x 20 s, plus clearing
// and the pauses between them, plus the data socket retries) fit inside it.
private const val ACCEPT_TIMEOUT_MS = 90_000
// D-078: a group client can see groupFormed before DHCP has given it an address, so the
// first socket connect can fail with the network still unreachable. A few short retries
// cover that gap without a separate "IP ready" signal.
private const val CLIENT_CONNECT_ATTEMPTS = 6
private const val CLIENT_CONNECT_RETRY_DELAY_MS = 1_000L
// D-080: after its last chunk the sender waits this long for the receiver's one-byte
// verdict. Covers the receiver draining what's still in flight and hashing the file.
private const val RESULT_TIMEOUT_MS = 30_000
// D-080: after writing its verdict, the receiver waits this long for the sender to close
// first, so its own group teardown can't cut the verdict off in flight.
private const val RESULT_LINGER_MS = 5_000
private const val RESULT_OK = 1
private const val RESULT_FAILED = 0
// docs/08 §5: provisional, unvalidated against any real transfer.
private const val CHUNK_SIZE_BYTES = 64 * 1024

/**
 * One-shot bulk transfer over Wi-Fi Direct (docs/08 §4/§5): construct fresh per attempt,
 * exactly like ChatConnection is fresh per chat, never reused across transfers.
 *
 * D-078: the receiver hosts. It creates its own group with a random network name and
 * passphrase (hostGroup), sends those back inside the encrypted BLE attachment response,
 * and waits as group owner (receive). The sender joins with exactly those credentials
 * (send). Neither side ever needs the other's Wi-Fi Direct device address, which matters
 * because Android hands a normal app only the anonymized 02:00:00:00:00:00 for its own
 * address, and joining with credentials needs no user confirmation dialog on either side.
 */
@SuppressLint("MissingPermission")
class WifiDirectFileTransfer(private val context: Context) {

    private val manager = context.getSystemService(Context.WIFI_P2P_SERVICE) as WifiP2pManager
    private val channel: WifiP2pManager.Channel = manager.initialize(context, context.mainLooper, null)
    private val cryptoService = CryptoService()

    // Receiver side, step 1: clears any leftover group, then creates this transfer's own.
    // Returns null when this device can't host (below API 29, Wi-Fi off, P2P busy), which
    // the caller turns into a declined response.
    suspend fun hostGroup(): WifiDirectGroup? {
        if (!isSupported()) return null
        // D-087: without it createGroup fails with a bare "reason 0" (ERROR); say why.
        if (!WifiDirectPermissions.allGranted(context)) {
            BeaconLog.w(TAG, "Can't receive the file: Nearby Wi-Fi devices permission not granted")
            return null
        }
        removeGroupAndWait()
        val group = WifiDirectGroup.random()
        val config = WifiP2pConfig.Builder()
            .setNetworkName(group.networkName)
            .setPassphrase(group.passphrase)
            .build()
        val created = suspendCancellableCoroutine { cont ->
            manager.createGroup(channel, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    if (cont.isActive) cont.resume(true)
                }
                override fun onFailure(reason: Int) {
                    BeaconLog.w(TAG, "createGroup failed, reason $reason")
                    if (cont.isActive) cont.resume(false)
                }
            })
        }
        if (!created) return null
        // createGroup's onSuccess only means the request was accepted; the group itself
        // comes up a moment later. Answering before it exists would send the sender
        // scanning for a network that isn't on the air yet.
        val info = awaitConnectionInfo { it.groupFormed && it.isGroupOwner }
        if (info == null) {
            BeaconLog.w(TAG, "Hosted group never formed")
            removeGroup()
            return null
        }
        return group
    }

    // Receiver side, step 2: runs only after hostGroup returned a group and the response
    // carrying it has been sent. Always the group owner here, so always the server socket.
    suspend fun receive(sessionKey: SecretKey, destinationFile: File, expectedSizeBytes: Long, expectedHash: ByteArray): Boolean {
        return try {
            val received = withContext(Dispatchers.IO) {
                acceptDataSocket().use { socket ->
                    // D-080: without a read timeout a sender that vanishes mid-transfer
                    // (its FIN lost with its group) leaves this read blocked forever.
                    socket.soTimeout = SOCKET_TIMEOUT_MS
                    val ok = receiveChunks(socket, sessionKey, destinationFile, expectedSizeBytes, expectedHash)
                    reportResult(socket, ok)
                    ok
                }
            }
            if (!received) destinationFile.delete()
            received
        } catch (e: Exception) {
            BeaconLog.w(TAG, "Attachment receive failed", e)
            destinationFile.delete()
            false
        } finally {
            removeGroup()
        }
    }

    // Sender side: joins the receiver's group with the credentials from its response,
    // then connects to the group owner, which is always the receiver.
    // Everything past connection setup here is blocking socket/file I/O:
    // withContext(Dispatchers.IO) keeps that off whatever dispatcher the caller is on,
    // which for a UI-triggered send can be Compose's own Main-dispatched scope.
    suspend fun send(group: WifiDirectGroup, sessionKey: SecretKey, file: File): Boolean {
        if (!isSupported()) return false
        return try {
            removeGroupAndWait()
            val info = joinWithRetries(group)
                ?: throw IllegalStateException("never joined the receiver's group after $JOIN_ATTEMPTS attempts")
            val confirmed = withContext(Dispatchers.IO) {
                connectDataSocket(info).use { socket -> sendChunks(socket, sessionKey, file) }
            }
            if (!confirmed) BeaconLog.w(TAG, "Attachment send not confirmed by the receiver")
            confirmed
        } catch (e: Exception) {
            BeaconLog.w(TAG, "Attachment send failed", e)
            false
        } finally {
            removeGroup()
        }
    }

    // D-099: one join can fail at the radio level even with the group on the air, so try
    // again with a clean slate: drop the half-made connection and any group, pause, and
    // connect again. A connect() refused outright (busy) counts as a failed attempt too.
    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun joinWithRetries(group: WifiDirectGroup): WifiP2pInfo? {
        for (attempt in 1..JOIN_ATTEMPTS) {
            if (attempt > 1) {
                BeaconLog.w(TAG, "Couldn't join the receiver's group, trying again ($attempt of $JOIN_ATTEMPTS)")
                cancelConnectAndWait()
                removeGroupAndWait()
                delay(JOIN_RETRY_DELAY_MS)
            }
            try {
                joinGroup(group)
            } catch (e: IllegalStateException) {
                BeaconLog.w(TAG, "Join attempt $attempt failed: ${e.message}")
                continue
            }
            val info = awaitConnectionInfo(JOIN_ATTEMPT_TIMEOUT_MS) { it.groupFormed && !it.isGroupOwner }
            if (info != null) return info
        }
        return null
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun joinGroup(group: WifiDirectGroup) {
        val config = WifiP2pConfig.Builder()
            .setNetworkName(group.networkName)
            .setPassphrase(group.passphrase)
            .build()
        suspendCancellableCoroutine<Unit> { cont ->
            manager.connect(channel, config, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    if (cont.isActive) cont.resume(Unit)
                }
                override fun onFailure(reason: Int) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("connect() failed, reason $reason"))
                }
            })
        }
    }

    // A bounded wait for the connection broadcast to report the state this side is after.
    // The broadcast is sticky, so registering can deliver the last known state at once;
    // the predicate is what keeps a stale "no group" from being mistaken for the result.
    private suspend fun awaitConnectionInfo(
        timeoutMs: Long = CONNECTION_TIMEOUT_MS,
        isWanted: (WifiP2pInfo) -> Boolean
    ): WifiP2pInfo? =
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(receiverContext: Context, intent: Intent) {
                        if (intent.action != WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION) return
                        @Suppress("DEPRECATION")
                        val info = intent.getParcelableExtra<WifiP2pInfo>(WifiP2pManager.EXTRA_WIFI_P2P_INFO)
                        if (info != null && isWanted(info) && cont.isActive) {
                            context.unregisterReceiver(this)
                            cont.resume(info)
                        }
                    }
                }
                context.registerReceiver(receiver, IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION))
                cont.invokeOnCancellation {
                    try {
                        context.unregisterReceiver(receiver)
                    } catch (e: IllegalArgumentException) {
                        // Already unregistered by a successful resume racing this cancellation; harmless.
                    }
                }
            }
        }

    // One fixed port, agreed by both sides simply by both being this same class.
    private fun acceptDataSocket(): Socket =
        ServerSocket(TRANSFER_PORT).use { serverSocket ->
            serverSocket.soTimeout = ACCEPT_TIMEOUT_MS
            serverSocket.accept()
        }

    private suspend fun connectDataSocket(info: WifiP2pInfo): Socket {
        var lastError: Exception? = null
        repeat(CLIENT_CONNECT_ATTEMPTS) { attempt ->
            try {
                return Socket().apply {
                    connect(InetSocketAddress(info.groupOwnerAddress, TRANSFER_PORT), SOCKET_TIMEOUT_MS)
                }
            } catch (e: Exception) {
                lastError = e
                if (attempt < CLIENT_CONNECT_ATTEMPTS - 1) delay(CLIENT_CONNECT_RETRY_DELAY_MS)
            }
        }
        throw lastError ?: IllegalStateException("data socket never connected")
    }

    // D-080: returns true only once the receiver has said it got the whole file and its
    // hash matched. flush() only means the bytes reached this phone's own send buffer;
    // closing and removing the group right after it cut the first real transfer off.
    private fun sendChunks(socket: Socket, sessionKey: SecretKey, file: File): Boolean {
        val out = DataOutputStream(socket.getOutputStream())
        FileInputStream(file).use { input ->
            val buffer = ByteArray(CHUNK_SIZE_BYTES)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                val plaintext = if (read == buffer.size) buffer else buffer.copyOf(read)
                val ciphertext = cryptoService.encrypt(sessionKey, plaintext)
                out.writeInt(ciphertext.size)
                out.write(ciphertext)
            }
        }
        out.flush()
        socket.soTimeout = RESULT_TIMEOUT_MS
        return socket.getInputStream().read() == RESULT_OK
    }

    // D-080: the receiver's verdict, then a short wait for the sender to close first.
    // Best effort: if the sender is already gone there's nothing more to do.
    private fun reportResult(socket: Socket, ok: Boolean) {
        try {
            socket.getOutputStream().apply {
                write(if (ok) RESULT_OK else RESULT_FAILED)
                flush()
            }
            socket.soTimeout = RESULT_LINGER_MS
            socket.getInputStream().read()
        } catch (e: Exception) {
            // Sender gone or slow to close; the verdict either arrived or it didn't.
        }
    }

    // Stops once expectedSizeBytes worth of plaintext has been read, per docs/08 §5;
    // returns false (a "failed", not thrown, outcome, docs/08's own posture on untrusted
    // input) on a short read, a decrypt failure, or a final hash mismatch.
    private fun receiveChunks(
        socket: Socket,
        sessionKey: SecretKey,
        destinationFile: File,
        expectedSizeBytes: Long,
        expectedHash: ByteArray
    ): Boolean {
        val input = DataInputStream(socket.getInputStream())
        val digest = MessageDigest.getInstance("SHA-256")
        var totalRead = 0L

        FileOutputStream(destinationFile).use { output ->
            while (totalRead < expectedSizeBytes) {
                val ciphertextLength = try {
                    input.readInt()
                } catch (e: Exception) {
                    BeaconLog.w(TAG, "Attachment transfer ended early", e)
                    return false
                }
                if (ciphertextLength <= 0) return false
                val ciphertext = ByteArray(ciphertextLength)
                input.readFully(ciphertext)
                val plaintext = try {
                    cryptoService.decrypt(sessionKey, ciphertext)
                } catch (e: Exception) {
                    BeaconLog.w(TAG, "Attachment chunk decryption failed", e)
                    return false
                }
                output.write(plaintext)
                digest.update(plaintext)
                totalRead += plaintext.size
            }
        }

        if (totalRead != expectedSizeBytes) return false
        return digest.digest().contentEquals(expectedHash)
    }

    private fun removeGroup() {
        manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
            override fun onSuccess() {}
            override fun onFailure(reason: Int) {
                BeaconLog.w(TAG, "removeGroup failed, reason $reason")
            }
        })
    }

    // Before hosting or joining: a group left over from an earlier transfer would make
    // createGroup/connect fail as busy. Failure here just means there was no group.
    private suspend fun removeGroupAndWait() {
        suspendCancellableCoroutine<Unit> { cont ->
            manager.removeGroup(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    if (cont.isActive) cont.resume(Unit)
                }
                override fun onFailure(reason: Int) {
                    if (cont.isActive) cont.resume(Unit)
                }
            })
        }
    }

    // D-099: before a retry, stops a join the supplicant may still be working on, so the
    // next connect() isn't refused as busy. Failure here just means nothing was pending.
    private suspend fun cancelConnectAndWait() {
        suspendCancellableCoroutine<Unit> { cont ->
            manager.cancelConnect(channel, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    if (cont.isActive) cont.resume(Unit)
                }
                override fun onFailure(reason: Int) {
                    if (cont.isActive) cont.resume(Unit)
                }
            })
        }
    }

    companion object {
        private const val TAG = "WifiDirectFileTransfer"

        // WifiP2pConfig.Builder, which hosting and joining both need, arrived in API 29;
        // attachments were already scoped to API 29+ (docs/08 §3), this keeps that limit.
        @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.Q)
        fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
    }
}
