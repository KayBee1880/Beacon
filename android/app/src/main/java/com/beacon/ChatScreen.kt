package com.beacon

import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.beacon.ble.ActiveChatConnections
import com.beacon.ble.ChatConnection
import com.beacon.ble.ChatConnectionState
import com.beacon.ble.PeerDiscovery
import com.beacon.contact.ContactCardCodec
import com.beacon.data.AttachmentState
import com.beacon.data.ConversationRepository
import com.beacon.data.Identity
import com.beacon.data.Message
import com.beacon.data.MessageDirection
import com.beacon.data.MessageRepository
import com.beacon.data.MessageStatus
import com.beacon.data.Peer
import com.beacon.data.PeerRepository
import com.beacon.data.RelayEnvelopeRepository
import com.beacon.ui.AvatarRing
import com.beacon.ui.BackButton
import com.beacon.ui.BeaconColors
import com.beacon.ui.BeaconIcons
import com.beacon.ui.RingedAvatar
import com.beacon.ui.formatDayLabel
import com.beacon.ui.formatTime
import com.beacon.ui.localDateOf
import com.beacon.wifidirect.WifiDirectPermissions
import com.beacon.wifidirect.WifiDirectTransferGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import kotlin.random.Random

// Journey 3's chat screen, opened by tapping a peer on the Chats tab (D-088). Owns exactly
// one ChatConnection (docs/04) for the peer it was opened with, a fresh instance every
// time this composable enters composition for a given peer.id, torn down on exit.
@Composable
fun ChatScreen(
    identity: Identity,
    peer: Peer,
    peerDiscovery: PeerDiscovery,
    conversationRepository: ConversationRepository,
    messageRepository: MessageRepository,
    peerRepository: PeerRepository,
    relayEnvelopeRepository: RelayEnvelopeRepository,
    activeChatConnections: ActiveChatConnections,
    messageNotifier: MessageNotifier,
    gallerySaver: GallerySaver,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // D-113: a long press on a photo or video bubble. Says how it went, since nothing in
    // the chat itself changes.
    val saveToGallery: (Message) -> Unit = { message ->
        scope.launch {
            val result = when {
                !GallerySaver.isSupported -> R.string.gallery_needs_android_10
                gallerySaver.save(message) -> R.string.gallery_saved
                else -> R.string.gallery_save_failed
            }
            Toast.makeText(context, result, Toast.LENGTH_SHORT).show()
        }
    }

    var conversationId by remember(peer.id) { mutableStateOf<String?>(null) }
    var connectionState by remember(peer.id) { mutableStateOf(ChatConnectionState.CONNECTING) }
    var connection by remember(peer.id) { mutableStateOf<ChatConnection?>(null) }
    // D-085: bumping this restarts the whole connect-and-retry loop (the Retry button).
    var retryRequest by remember(peer.id) { mutableStateOf(0) }
    var retryPhase by remember(peer.id) { mutableStateOf(RetryPhase.NONE) }
    // D-095: true while an attempt is still waiting for discovery to find this peer
    // nearby, which for someone far away (or a contact never met) is most of the time.
    var findingPeer by remember(peer.id) { mutableStateOf(false) }

    LaunchedEffect(peer.id, retryRequest) {
        val effectScope = this
        retryPhase = RetryPhase.NONE
        val conversation = conversationRepository.getOrCreate(peer.id)
        conversationId = conversation.id
        val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager

        // One attempt: find the peer's address, connect, and stay connected for as long
        // as the link lasts. True if it ever reached READY, so a chat that worked and then
        // dropped starts its retries over instead of using up the ones a failure would.
        suspend fun attempt(): Boolean {
            // D-077: the address this peer was most recently heard from. D-085: if
            // discovery hasn't resolved the peer yet, wait for it rather than failing on
            // the spot, which is what made a freshly opened chat say "Connection failed".
            findingPeer = true
            val deviceAddress = withTimeoutOrNull(ChatRetryPolicy.ADDRESS_WAIT_MS) {
                peerDiscovery.latestDeviceAddressByPeerId.mapNotNull { it[peer.id] }.first()
            }
            findingPeer = false
            if (deviceAddress == null) {
                connectionState = ChatConnectionState.FAILED
                return false
            }
            val device = bluetoothManager.adapter.getRemoteDevice(deviceAddress)

            val chatConnection = ChatConnection(
                context = context,
                identity = identity,
                peerPublicKey = peer.id,
                conversationId = conversation.id,
                conversationRepository = conversationRepository,
                messageRepository = messageRepository,
                peerRepository = peerRepository,
                relayEnvelopeRepository = relayEnvelopeRepository,
                scope = effectScope
            )
            // D-024: if a background retry already holds a connection to this peer, don't
            // open a second one. D-085: that's now just a failed attempt; the background
            // one finishes within its own timeout and the next attempt gets in.
            if (!activeChatConnections.tryRegister(peer.id, chatConnection)) {
                connectionState = ChatConnectionState.FAILED
                return false
            }
            connection = chatConnection
            val mirror = effectScope.launch { chatConnection.state.collect { connectionState = it } }
            var attachmentResend: Job? = null
            try {
                chatConnection.connect(device)
                val reached = withTimeoutOrNull(ChatRetryPolicy.ATTEMPT_TIMEOUT_MS) {
                    chatConnection.state.first { it == ChatConnectionState.READY || it.isFinished() }
                }
                if (reached != ChatConnectionState.READY) return false
                // D-101: messages written while the person was out of range (in the mesh,
                // one tick) or that failed to go earlier go directly now. While this chat
                // holds the connection the background retry stays out of the way (D-024),
                // so without this they waited for the mesh even with the person right here.
                // The receiver ignores a second copy by id, and the direct ack marks them
                // Delivered and takes them out of the mesh.
                messageRepository.getUndeliveredTextForConversation(conversation.id)
                    .forEach { chatConnection.sendMessage(it) }
                // D-102: photos and files that failed go again while this link lasts.
                attachmentResend = effectScope.launch {
                    resendFailedAttachments(conversation.id, chatConnection, messageRepository)
                }
                chatConnection.state.first { it.isFinished() }
                return true
            } finally {
                attachmentResend?.cancel()
                mirror.cancel()
                activeChatConnections.unregister(peer.id, chatConnection)
                chatConnection.disconnect()
                if (connection === chatConnection) connection = null
                if (!connectionState.isFinished()) connectionState = ChatConnectionState.FAILED
            }
        }

        var failedAttempts = 0
        while (true) {
            connectionState = ChatConnectionState.CONNECTING
            if (attempt()) failedAttempts = 0
            failedAttempts++
            val wait = ChatRetryPolicy.delayBeforeRetry(failedAttempts) ?: break
            retryPhase = RetryPhase.WAITING
            delay(wait)
            retryPhase = RetryPhase.NONE
        }
        retryPhase = RetryPhase.GAVE_UP
    }

    // D-108: a chat that gave up (say, while one phone's Bluetooth was off) tries again by
    // itself as soon as discovery hears the person from a new address, which is what a
    // phone coming back looks like: its Bluetooth or Beacon restarted, or this phone's
    // discovery did. Only a new address, not "still known", so a person who is here but
    // can't be connected to doesn't start the loop over and over.
    LaunchedEffect(peer.id, retryPhase) {
        if (retryPhase != RetryPhase.GAVE_UP) return@LaunchedEffect
        peerDiscovery.latestDeviceAddressByPeerId
            .map { it[peer.id] }
            .distinctUntilChanged()
            .drop(1)
            .filterNotNull()
            .first()
        retryRequest++
    }

    DisposableEffect(peer.id) {
        onDispose {
            connection?.let { activeChatConnections.unregister(peer.id, it) }
            connection?.disconnect()
        }
    }

    val messages by remember(conversationId) {
        conversationId?.let { messageRepository.observeForConversation(it) } ?: emptyFlow<List<Message>>()
    }.collectAsState(initial = emptyList())

    // D-111: while this chat is actually on screen (open, and Beacon in the foreground),
    // what arrives in it is seen: it's marked read, its notification is removed, and the
    // notifier leaves new messages here alone. Not while Beacon is in the background with
    // this chat open, or while the photo picker covers it.
    val lifecycleOwner = LocalLifecycleOwner.current
    var resumed by remember { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            resumed = lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val visibleConversationId = conversationId.takeIf { resumed }
    DisposableEffect(visibleConversationId) {
        messageNotifier.visibleConversationId = visibleConversationId
        onDispose {
            if (messageNotifier.visibleConversationId == visibleConversationId) messageNotifier.visibleConversationId = null
        }
    }
    LaunchedEffect(visibleConversationId, messages) {
        val id = visibleConversationId ?: return@LaunchedEffect
        conversationRepository.markRead(id)
        messageNotifier.cancel(id)
    }

    // D-051: blank whenever this peer has no live RSSI, either they've never been
    // resolved directly (a conversation opened from ConversationsScreen with a mesh-only
    // peer) or they were resolved once to open this chat but have since gone out of range;
    // reuses the exact same bucketing MeshScreen and the Chats tab already share.
    val rssiByPeerId by peerDiscovery.rssiByPeerId.collectAsState()
    val signal = rssiByPeerId[peer.id]?.let { bucketRssi(it) }

    // docs/08 §10: attachment permissions are requested here, on demand, the first time
    // the attach button is actually tapped, not folded into BeaconApp's app-wide gate,
    // most users may never send a file at all.
    val filePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val activeConversationId = conversationId ?: return@rememberLauncherForActivityResult
        // D-110: picking works without a connection too. The photo is saved on the clock
        // (SENDING) and goes when this chat next connects: resendFailedAttachments picks
        // up waiting photos as well as failed ones.
        val activeConnection = connection.takeIf { connectionState == ChatConnectionState.READY }
        scope.launch {
            val message = copyPickedFileAsAttachment(context, uri, activeConversationId, messageRepository)
            if (message != null && activeConnection != null) activeConnection.sendAttachment(message)
        }
    }
    val wifiPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results.values.all { it }) filePickerLauncher.launch(arrayOf("*/*"))
    }

    // D-088: whether this peer has a live Bluetooth link right now, the same test the
    // signal line below already uses; drives the header avatar's ring.
    val ring = if (signal != null) AvatarRing.IN_RANGE else AvatarRing.NONE

    // D-095: whether text can go through the mesh when there's no live connection, which
    // needs this peer's encryption key on file. Observed rather than read once: the key
    // can arrive while the chat is open (the peer resolves, or messages us via the mesh).
    val meshAvailable by remember(peer.id, peerRepository) {
        peerRepository.observeAll().map { peers -> peers.firstOrNull { it.id == peer.id }?.encryptionPublicKey != null }
    }.collectAsState(initial = peer.encryptionPublicKey != null)
    val connected = connectionState == ChatConnectionState.READY
    val outOfRange = !connected && (findingPeer || connectionState.isFinished() || retryPhase != RetryPhase.NONE)
    val chatItems = remember(messages) { buildChatItems(messages) }
    val listState = rememberLazyListState()
    var initialScrollDone by remember(peer.id) { mutableStateOf(false) }

    // Keep the newest message in view: jump there when the chat first loads, then glide
    // down as each new one arrives. Index 0 is the encryption notice, so the last chat
    // item sits at chatItems.size.
    LaunchedEffect(chatItems.size) {
        if (chatItems.isEmpty()) return@LaunchedEffect
        if (initialScrollDone) {
            listState.animateScrollToItem(chatItems.size)
        } else {
            listState.scrollToItem(chatItems.size)
            initialScrollDone = true
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant)) {
        ChatHeader(
            peer = peer,
            ring = ring,
            statusText = if (outOfRange && meshAvailable) {
                stringResource(R.string.chat_status_mesh)
            } else {
                chatStatusText(connectionState, retryPhase, signal)
            },
            statusColor = if (outOfRange && meshAvailable) BeaconColors.Faint else chatStatusColor(connectionState, retryPhase),
            showRetry = retryPhase == RetryPhase.GAVE_UP,
            onRetry = { retryRequest++ },
            onBack = onBack
        )

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp)
        ) {
            item(key = "encryption-notice") { EncryptionNotice() }
            if (chatItems.isEmpty()) {
                item(key = "empty") {
                    Text(
                        stringResource(R.string.chat_empty_greeting, peer.displayName),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 32.dp)
                    )
                }
            }
            items(chatItems, key = { it.key }) { item ->
                when (item) {
                    is ChatItem.Day -> DayChip(item.date)
                    is ChatItem.Bubble -> MessageRow(item.message, item.startsRun, saveToGallery)
                }
            }
        }

        MessageInput(
            textEnabled = connected || meshAvailable,
            // D-110: a photo can be picked at any time; without a connection it waits.
            attachEnabled = conversationId != null,
            throughMesh = !connected && meshAvailable,
            onSend = { text ->
                val activeConversationId = conversationId ?: return@MessageInput
                val activeConnection = connection
                scope.launch {
                    if (connected && activeConnection != null) {
                        val message = messageRepository.createOutgoing(activeConversationId, text)
                        activeConnection.sendMessage(message)
                    } else {
                        // D-095: no live link, so straight into the mesh.
                        messageRepository.sendThroughMesh(activeConversationId, text)
                    }
                }
            },
            onAttach = {
                if (WifiDirectPermissions.allGranted(context)) {
                    filePickerLauncher.launch(arrayOf("*/*"))
                } else {
                    wifiPermissionLauncher.launch(WifiDirectPermissions.required())
                }
            }
        )
    }
}

@Composable
private fun ChatHeader(
    peer: Peer,
    ring: AvatarRing,
    statusText: String,
    statusColor: Color,
    showRetry: Boolean,
    onRetry: () -> Unit,
    onBack: () -> Unit
) {
    Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BackButton(onBack)
            RingedAvatar(peer.id, peer.displayName, size = 44.dp, ring = ring)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    peer.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(statusColor))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        statusText,
                        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            // D-085: only once the automatic retries have run out.
            if (showRetry) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .clickable(role = Role.Button, onClick = onRetry)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        BeaconIcons.Retry,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(R.string.chat_retry_button),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

// The header's one-line status: the connection state, or "Trying again…" between two
// attempts (D-085), plus the live signal (D-051) once connected.
@Composable
private fun chatStatusText(state: ChatConnectionState, retryPhase: RetryPhase, signal: SignalStrength?): String {
    if (retryPhase == RetryPhase.WAITING) return stringResource(R.string.chat_status_retrying)
    val status = connectionStatusText(state)
    return if (state == ChatConnectionState.READY && signal != null) {
        stringResource(R.string.chat_status_with_signal, status, signalStrengthText(signal))
    } else {
        status
    }
}

@Composable
private fun chatStatusColor(state: ChatConnectionState, retryPhase: RetryPhase): Color = when {
    retryPhase == RetryPhase.WAITING -> BeaconColors.Amber
    state == ChatConnectionState.READY -> BeaconColors.Online
    state == ChatConnectionState.CONNECTING || state == ChatConnectionState.HANDSHAKING -> BeaconColors.Amber
    else -> BeaconColors.Faint
}

@Composable
private fun EncryptionNotice() {
    Box(modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp), contentAlignment = Alignment.Center) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(BeaconIcons.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                stringResource(R.string.chat_encryption_notice),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DayChip(date: LocalDate) {
    val context = LocalContext.current
    Box(modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 4.dp), contentAlignment = Alignment.Center) {
        Text(
            formatDayLabel(context, date),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(BeaconColors.DayChip)
                .padding(horizontal = 12.dp, vertical = 4.dp)
        )
    }
}

// What the chat list is made of: a date chip whenever the day changes, then bubbles.
// startsRun marks the first bubble after a change of sender, which gets more space above
// it, so back-to-back messages from one person read as one group.
private sealed interface ChatItem {
    val key: String

    data class Day(val date: LocalDate) : ChatItem {
        override val key = "day-$date"
    }

    data class Bubble(val message: Message, val startsRun: Boolean) : ChatItem {
        override val key = message.id
    }
}

private fun buildChatItems(messages: List<Message>): List<ChatItem> {
    val items = mutableListOf<ChatItem>()
    // Each date's chip once at most: messages are in createdAt order, so a date only
    // comes back if the phone's clock was moved, and a repeated key would crash the list.
    val datesShown = mutableSetOf<LocalDate>()
    var previousDate: LocalDate? = null
    var previousDirection: MessageDirection? = null
    for (message in messages) {
        val date = localDateOf(message.createdAt)
        val newDay = date != previousDate
        if (newDay && datesShown.add(date)) items += ChatItem.Day(date)
        items += ChatItem.Bubble(message, startsRun = newDay || message.direction != previousDirection)
        previousDate = date
        previousDirection = message.direction
    }
    return items
}

// docs/08 §9: app-private storage, named by the same messageId that will travel in the
// offer, so the sending side's own local file and the eventual Message row always agree
// on where the bytes are. Hashing while copying (a running MessageDigest.update per
// chunk) avoids a second full read of the file just to compute what CryptoService.encrypt
// and the receiver's own verification (docs/08 §5) both need.
private suspend fun copyPickedFileAsAttachment(
    context: Context,
    uri: Uri,
    conversationId: String,
    messageRepository: MessageRepository
): Message? {
    val contentResolver = context.contentResolver
    val fileName = queryDisplayName(context, uri) ?: uri.lastPathSegment ?: "file"
    val mimeType = contentResolver.getType(uri) ?: "application/octet-stream"
    val messageId = UUID.randomUUID().toString()
    val destinationFile = File(context.filesDir, "attachments/$messageId")
    destinationFile.parentFile?.mkdirs()

    val digest = MessageDigest.getInstance("SHA-256")
    var sizeBytes = 0L
    val input = contentResolver.openInputStream(uri) ?: return null
    input.use { stream ->
        FileOutputStream(destinationFile).use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read <= 0) break
                output.write(buffer, 0, read)
                digest.update(buffer, 0, read)
                sizeBytes += read
            }
        }
    }

    return messageRepository.createOutgoingAttachment(
        messageId = messageId,
        conversationId = conversationId,
        fileName = fileName,
        mimeType = mimeType,
        sizeBytes = sizeBytes,
        contentHash = digest.digest(),
        localPath = destinationFile.absolutePath
    )
}

private fun queryDisplayName(context: Context, uri: Uri): String? =
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        val nameColumn = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        if (nameColumn >= 0 && cursor.moveToFirst()) cursor.getString(nameColumn) else null
    }

// Same three string resources the Chats tab's Around you row uses for the exact
// same buckets (D-051): a live signal reading means the same thing wherever it's shown.
@Composable
internal fun signalStrengthText(signal: SignalStrength): String = stringResource(
    when (signal) {
        SignalStrength.STRONG -> R.string.signal_strong
        SignalStrength.MEDIUM -> R.string.signal_medium
        SignalStrength.WEAK -> R.string.signal_weak
    }
)

// D-085: where ChatScreen's automatic retries stand. WAITING is the pause between two
// attempts; GAVE_UP shows the Retry button.
private enum class RetryPhase { NONE, WAITING, GAVE_UP }

// D-102: how an open, connected chat offers failed photos and files again. Tries are
// counted per connection, so a photo that used them up on a weak link gets fresh ones the
// next time the chat connects. Provisional, like the other timing constants, until more
// real-device runs say otherwise.
private object AttachmentResendPolicy {
    const val TRIES_PER_CONNECTION = 3
    // Pause after a failed try before the next, so a link that just got worse has a
    // moment to recover, and the radio isn't kept busy back to back. D-103: plus a random
    // extra, so two phones resending to each other at once don't keep colliding in step.
    const val DELAY_AFTER_FAILURE_MS = 20_000L
    const val DELAY_JITTER_MS = 15_000L
    // How often to look for newly failed attachments when there's nothing to resend.
    const val CHECK_INTERVAL_MS = 10_000L
    // How often to look at the one being resent, and how long to wait for it at most.
    // A transfer is bounded by WifiDirectFileTransfer's own timeouts, well under this.
    const val POLL_INTERVAL_MS = 2_000L
    const val FINISH_WAIT_MS = 5 * 60_000L
}

// D-102: offers this conversation's failed attachments again, oldest first and one at a
// time: Wi-Fi Direct carries one transfer at a time, and the receiver hosts a group per
// offer. Runs until the connection ends (the caller cancels it). A transfer already under
// way keeps going after that; it belongs to ChatConnection, not to this loop.
private suspend fun resendFailedAttachments(
    conversationId: String,
    connection: ChatConnection,
    messageRepository: MessageRepository
) {
    val triesById = HashMap<String, Int>()
    while (true) {
        // D-103: a transfer already under way (a photo arriving, or one being sent) holds
        // this phone's one Wi-Fi Direct slot; wait it out instead of queueing behind it.
        if (WifiDirectTransferGate.isBusy()) {
            delay(AttachmentResendPolicy.CHECK_INTERVAL_MS)
            continue
        }
        // D-110: waiting photos (picked with no connection) as well as failed ones.
        val next = messageRepository.getUnsentOutgoingAttachments(conversationId)
            .firstOrNull { (triesById[it.id] ?: 0) < AttachmentResendPolicy.TRIES_PER_CONNECTION }
        if (next == null) {
            delay(AttachmentResendPolicy.CHECK_INTERVAL_MS)
            continue
        }
        triesById[next.id] = (triesById[next.id] ?: 0) + 1
        connection.sendAttachment(messageRepository.prepareAttachmentResend(next))
        val outcome = withTimeoutOrNull(AttachmentResendPolicy.FINISH_WAIT_MS) {
            var status = messageRepository.getById(next.id)?.status
            while (status == MessageStatus.SENDING || status == MessageStatus.SENT) {
                delay(AttachmentResendPolicy.POLL_INTERVAL_MS)
                status = messageRepository.getById(next.id)?.status
            }
            status
        }
        if (outcome != MessageStatus.DELIVERED) {
            delay(AttachmentResendPolicy.DELAY_AFTER_FAILURE_MS + Random.nextLong(AttachmentResendPolicy.DELAY_JITTER_MS))
        }
    }
}

private fun ChatConnectionState.isFinished(): Boolean =
    this == ChatConnectionState.FAILED || this == ChatConnectionState.DISCONNECTED

@Composable
private fun connectionStatusText(state: ChatConnectionState): String = stringResource(
    when (state) {
        ChatConnectionState.CONNECTING -> R.string.chat_status_connecting
        ChatConnectionState.HANDSHAKING -> R.string.chat_status_handshaking
        ChatConnectionState.READY -> R.string.chat_status_ready
        ChatConnectionState.FAILED -> R.string.chat_status_failed
        ChatConnectionState.DISCONNECTED -> R.string.chat_status_disconnected
    }
)

private val OutgoingBubbleShape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 6.dp, bottomStart = 20.dp)
private val IncomingBubbleShape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp, bottomEnd = 20.dp, bottomStart = 6.dp)

// D-088: the colors of one bubble. Yours are violet; a message of yours that failed turns
// a soft red, so it stands out in the thread without having to read its status line.
private data class BubbleColors(val background: Color, val content: Color, val meta: Color, val tile: Color, val tileIcon: Color)

@Composable
private fun bubbleColors(message: Message): BubbleColors {
    val colors = MaterialTheme.colorScheme
    return when {
        message.direction == MessageDirection.INCOMING ->
            BubbleColors(colors.surface, colors.onSurface, colors.onSurfaceVariant, BeaconColors.ChatGround, colors.primary)
        message.status == MessageStatus.FAILED ->
            BubbleColors(BeaconColors.DangerTint, colors.onSurface, BeaconColors.Danger, colors.surface, BeaconColors.Danger)
        else ->
            BubbleColors(colors.primary, colors.onPrimary, BeaconColors.MetaOnPrimary, Color.White.copy(alpha = 0.18f), colors.onPrimary)
    }
}

@Composable
private fun MessageRow(message: Message, startsRun: Boolean, onSaveToGallery: (Message) -> Unit) {
    val isOutgoing = message.direction == MessageDirection.OUTGOING
    val maxBubbleWidth = (LocalConfiguration.current.screenWidthDp * 0.78f).dp
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = if (startsRun) 10.dp else 3.dp),
        horizontalArrangement = if (isOutgoing) Arrangement.End else Arrangement.Start
    ) {
        // docs/08 §10: an attachment message reuses this row's existing
        // outgoing/incoming alignment, only the bubble's content branches, a chat with
        // attachments still reads as one continuous thread, not a separate screen.
        if (message.attachmentState != null) {
            AttachmentBubble(message, maxBubbleWidth, onSaveToGallery)
        } else {
            TextBubble(message, maxBubbleWidth)
        }
    }
}

@Composable
private fun TextBubble(message: Message, maxWidth: Dp) {
    val isOutgoing = message.direction == MessageDirection.OUTGOING
    val colors = bubbleColors(message)
    Column(
        modifier = Modifier
            .widthIn(max = maxWidth)
            .clip(if (isOutgoing) OutgoingBubbleShape else IncomingBubbleShape)
            .background(colors.background)
            .padding(start = 14.dp, end = 12.dp, top = 9.dp, bottom = 7.dp)
    ) {
        MessageText(message.content, colors.content)
        MetaLine(message, colors.meta, Modifier.align(Alignment.End))
    }
}

// D-105: a message's text. Long-press copies the whole message, and a Beacon contact link
// in it is underlined and opens Add contact when tapped (through the same path as a link
// tapped in another app, MainActivity's ACTION_VIEW handling). Before this a message could
// be neither copied nor tapped, so a contact sent in a Beacon chat was stuck there.
@Composable
private fun MessageText(content: String, color: Color) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val linkRange = remember(content) { ContactCardCodec.findLinkRange(content) }
    val text = remember(content, linkRange) {
        buildAnnotatedString {
            append(content)
            if (linkRange != null) {
                addStyle(
                    SpanStyle(textDecoration = TextDecoration.Underline, fontWeight = FontWeight.Medium),
                    linkRange.first,
                    linkRange.last + 1
                )
            }
        }
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = color,
        onTextLayout = { layout = it },
        modifier = Modifier.pointerInput(content) {
            detectTapGestures(
                onTap = { position ->
                    val range = linkRange ?: return@detectTapGestures
                    val offset = layout?.getOffsetForPosition(position) ?: return@detectTapGestures
                    if (offset in range) openContactLink(context, content.substring(range))
                },
                onLongPress = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    copyMessage(context, content)
                }
            )
        }
    )
}

private fun openContactLink(context: Context, link: String) {
    val open = Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(context.packageName)
    try {
        context.startActivity(open)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, R.string.add_error_not_beacon, Toast.LENGTH_SHORT).show()
    }
}

private fun copyMessage(context: Context, content: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.chat_message_clip_label), content))
    // Android 13 and later show their own confirmation when something is copied.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, R.string.chat_message_copied, Toast.LENGTH_SHORT).show()
    }
}

// Time, and for your own messages the delivery tick (D-083's status, drawn as an icon):
// a clock while sending, one tick once sent, two once the other phone confirms it, and
// a warning with the word "Failed".
@Composable
private fun MetaLine(message: Message, color: Color, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Row(modifier = modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        if (message.direction == MessageDirection.OUTGOING && message.status == MessageStatus.FAILED) {
            Text(messageStatusText(message.status), style = MaterialTheme.typography.labelSmall, color = color)
            Spacer(Modifier.width(4.dp))
        }
        Text(formatTime(context, message.createdAt), style = MaterialTheme.typography.labelSmall, color = color)
        if (message.direction == MessageDirection.OUTGOING) {
            Spacer(Modifier.width(3.dp))
            MessageStatusIcon(message.status, tint = color)
        }
    }
}

// D-089: shared with the chat list's preview line, so a tick means the same thing on both.
@Composable
internal fun MessageStatusIcon(status: MessageStatus, tint: Color) {
    val description = messageStatusText(status)
    when (status) {
        MessageStatus.SENDING -> Icon(BeaconIcons.Clock, description, tint = tint, modifier = Modifier.size(13.dp))
        MessageStatus.SENT -> Icon(BeaconIcons.Tick, description, tint = tint, modifier = Modifier.size(15.dp))
        MessageStatus.DELIVERED -> Icon(BeaconIcons.DoubleTick, description, tint = tint, modifier = Modifier.size(width = 18.dp, height = 11.dp))
        MessageStatus.FAILED -> Icon(BeaconIcons.Alert, description, tint = BeaconColors.Danger, modifier = Modifier.size(14.dp))
    }
}

// D-092: a photo shows a preview of itself in the bubble once its bytes are on this phone
// (your own copy, or a finished, hash-checked download); anything else shows a file tile.
// Tapping either opens it in another app (D-083/D-084). D-113: a long press on a photo or
// video saves it to the gallery's Beacon album.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AttachmentBubble(message: Message, maxWidth: Dp, onSaveToGallery: (Message) -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val isOutgoing = message.direction == MessageDirection.OUTGOING
    val colors = bubbleColors(message)
    val attachmentState = message.attachmentState ?: return
    // D-083: the file is on this phone whenever it's the sender's own copy (LOCAL) or a
    // finished, hash-checked download (RECEIVED); only then can it be opened.
    val openable = attachmentState == AttachmentState.LOCAL || attachmentState == AttachmentState.RECEIVED
    val isImage = message.attachmentMimeType?.startsWith("image/") == true
    val path = message.attachmentLocalPath
    val thumbnail by produceState<ImageBitmap?>(initialValue = null, path, openable, isImage) {
        value = if (openable && isImage && path != null) {
            withContext(Dispatchers.IO) { decodeThumbnail(path, THUMBNAIL_MAX_PX) }
        } else {
            null
        }
    }
    val tapToOpen = stringResource(R.string.attachment_tap_to_open)
    val saveLabel = stringResource(R.string.attachment_save_to_gallery)
    val savable = openable && GallerySaver.isGalleryMedia(message.attachmentMimeType)
    val sizeText = message.attachmentSizeBytes?.let { Formatter.formatShortFileSize(context, it) }
    // D-083: a sender's own copy is always LOCAL, so its attachment state says nothing
    // about the transfer; the bubble's tick does. An incoming one says where it stands.
    val stateText = when {
        openable -> tapToOpen
        else -> attachmentStateText(attachmentState)
    }
    val detail = listOfNotNull(sizeText, stateText).joinToString(" · ")
    val detailColor = if (!isOutgoing && attachmentState == AttachmentState.FAILED) BeaconColors.Danger else colors.meta

    Column(
        modifier = Modifier
            .width(minOf(maxWidth, ATTACHMENT_BUBBLE_WIDTH))
            .clip(if (isOutgoing) OutgoingBubbleShape else IncomingBubbleShape)
            .background(colors.background)
            .combinedClickable(
                enabled = openable,
                onClickLabel = tapToOpen,
                role = Role.Button,
                onLongClickLabel = if (savable) saveLabel else null,
                onLongClick = if (savable) {
                    {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        onSaveToGallery(message)
                    }
                } else {
                    null
                },
                onClick = { scope.launch { openAttachment(context, message) } }
            )
            .padding(5.dp)
    ) {
        if (isImage) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(160.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.tile),
                contentAlignment = Alignment.Center
            ) {
                val bitmap = thumbnail
                if (bitmap != null) {
                    Image(bitmap, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                } else {
                    Icon(BeaconIcons.Image, contentDescription = null, tint = colors.tileIcon, modifier = Modifier.size(36.dp))
                }
            }
            Column(modifier = Modifier.padding(start = 9.dp, end = 7.dp, top = 7.dp, bottom = 2.dp)) {
                AttachmentName(message, colors.content)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(detail, style = MaterialTheme.typography.labelSmall, color = detailColor, modifier = Modifier.weight(1f))
                    MetaLine(message, colors.meta)
                }
            }
        } else {
            Row(modifier = Modifier.padding(start = 4.dp, end = 6.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(colors.tile),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(BeaconIcons.File, contentDescription = null, tint = colors.tileIcon, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    AttachmentName(message, colors.content)
                    Text(detail, style = MaterialTheme.typography.labelSmall, color = detailColor)
                }
            }
            MetaLine(message, colors.meta, Modifier.align(Alignment.End).padding(end = 7.dp, bottom = 2.dp))
        }
    }
}

@Composable
private fun AttachmentName(message: Message, color: Color) {
    Text(
        message.attachmentFileName ?: stringResource(R.string.chats_preview_file),
        style = MaterialTheme.typography.labelLarge,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

private val ATTACHMENT_BUBBLE_WIDTH = 240.dp
private const val THUMBNAIL_MAX_PX = 720

// D-092: a downscaled copy for the bubble, never the full photo: decoded at the smallest
// power-of-two step that still covers maxPx, then turned upright using the photo's own
// EXIF orientation (a phone camera often saves portrait shots sideways and says so there).
// Null when the file isn't a decodable image or memory runs short; the bubble then keeps
// its plain photo tile, it never fails the chat.
private fun decodeThumbnail(path: String, maxPx: Int): ImageBitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sampleSize = 1
        while (bounds.outWidth / (sampleSize * 2) >= maxPx && bounds.outHeight / (sampleSize * 2) >= maxPx) {
            sampleSize *= 2
        }
        val bitmap = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sampleSize })
            ?: return null
        val rotation = when (ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        val upright = if (rotation == 0f) {
            bitmap
        } else {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(rotation) }, true)
        }
        upright.asImageBitmap()
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }
}

// D-083: hands the file to whatever app on this phone views its type, through a
// FileProvider link that grants that app read access to this one file only.
//
// D-084: the link points at a temporary copy under the attachment's own file name, not
// at the stored file. Attachments are stored by message id with no extension, and the
// LG G8's viewer refused one ("Cannot open file") even with the right mime type, going by
// the name instead; the S22's viewer opened the same kind of link fine. The copy lives in
// the cache, is replaced on the next open, and the stored file is never touched.
private suspend fun openAttachment(context: Context, message: Message) {
    val mimeType = message.attachmentMimeType ?: "application/octet-stream"
    val shareable = withContext(Dispatchers.IO) {
        val file = message.attachmentLocalPath?.let(::File)
        if (file == null || !file.exists()) return@withContext null
        val openDir = File(context.cacheDir, OPENED_ATTACHMENTS_DIR)
        openDir.deleteRecursively()
        openDir.mkdirs()
        file.copyTo(File(openDir, AttachmentFileNames.forViewer(message.attachmentFileName, mimeType)), overwrite = true)
    }
    if (shareable == null) {
        Toast.makeText(context, R.string.attachment_missing, Toast.LENGTH_SHORT).show()
        return
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", shareable)
    val intent = Intent(Intent.ACTION_VIEW)
        .setDataAndType(uri, mimeType)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, R.string.attachment_no_viewer, Toast.LENGTH_SHORT).show()
    }
}

// Must match the cache-path entry in res/xml/attachment_paths.xml.
private const val OPENED_ATTACHMENTS_DIR = "opened_attachments"

@Composable
private fun attachmentStateText(state: AttachmentState): String = stringResource(
    when (state) {
        AttachmentState.LOCAL -> R.string.attachment_state_local
        AttachmentState.OFFERED -> R.string.attachment_state_offered
        AttachmentState.TRANSFERRING -> R.string.attachment_state_transferring
        AttachmentState.RECEIVED -> R.string.attachment_state_received
        AttachmentState.FAILED -> R.string.attachment_state_failed
    }
)

@Composable
private fun messageStatusText(status: MessageStatus): String = stringResource(
    when (status) {
        MessageStatus.SENDING -> R.string.message_status_sending
        MessageStatus.SENT -> R.string.message_status_sent
        MessageStatus.DELIVERED -> R.string.message_status_delivered
        MessageStatus.FAILED -> R.string.message_status_failed
    }
)

// D-088: a rounded message box with the attach button inside it and a round send button
// beside it. Attaching needs a live connection (attachEnabled): docs/08 §10's offer and
// response, and the file itself over Wi-Fi Direct, are phone to phone. Text also works
// without one when it can go through the mesh (D-095); the hint says which.
@Composable
private fun MessageInput(
    textEnabled: Boolean,
    attachEnabled: Boolean,
    throughMesh: Boolean,
    onSend: (String) -> Unit,
    onAttach: () -> Unit
) {
    var text by remember { mutableStateOf("") }
    val enabled = textEnabled
    val canSend = enabled && text.isNotBlank()
    val sendLabel = stringResource(R.string.chat_send_button)
    val colors = MaterialTheme.colorScheme

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surfaceVariant)
            .padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 10.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .shadow(1.dp, RoundedCornerShape(28.dp))
                .clip(RoundedCornerShape(28.dp))
                .background(colors.surface)
                .padding(start = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onAttach, enabled = attachEnabled) {
                Icon(BeaconIcons.Plus, contentDescription = stringResource(R.string.chat_attach_description))
            }
            TextField(
                value = text,
                onValueChange = { text = it },
                enabled = enabled,
                placeholder = {
                    Text(
                        stringResource(
                            when {
                                !enabled -> R.string.chat_message_hint_waiting
                                throughMesh -> R.string.chat_message_hint_mesh
                                else -> R.string.chat_message_hint
                            }
                        ),
                        style = MaterialTheme.typography.bodyLarge
                    )
                },
                textStyle = MaterialTheme.typography.bodyLarge,
                maxLines = 5,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent,
                    focusedPlaceholderColor = colors.onSurfaceVariant,
                    unfocusedPlaceholderColor = colors.onSurfaceVariant,
                    disabledPlaceholderColor = colors.onSurfaceVariant
                ),
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(if (canSend) colors.primary else colors.primary.copy(alpha = 0.35f))
                .clickable(enabled = canSend, role = Role.Button) {
                    val trimmed = text.trim()
                    if (trimmed.isNotEmpty()) {
                        onSend(trimmed)
                        text = ""
                    }
                }
                .semantics { contentDescription = sendLabel },
            contentAlignment = Alignment.Center
        ) {
            Icon(BeaconIcons.Send, contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(22.dp))
        }
    }
}
