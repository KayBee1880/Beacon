package com.beacon

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.OpenableColumns
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.beacon.ble.ActiveChatConnections
import com.beacon.ble.ChatConnection
import com.beacon.ble.ChatActivity
import com.beacon.ble.ChatConnectionState
import com.beacon.ble.PeerActivity
import com.beacon.ble.PeerDiscovery
import com.beacon.ble.sha256
import com.beacon.contact.ContactCardCodec
import com.beacon.data.AttachmentState
import com.beacon.data.ConversationRepository
import com.beacon.data.ContactStatus
import com.beacon.data.Identity
import com.beacon.data.isBlocked
import com.beacon.data.IncomingPolicy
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
import com.beacon.ui.beaconIdOf
import com.beacon.ui.formatDayLabel
import com.beacon.ui.formatTime
import com.beacon.ui.localDateOf
import com.beacon.wifidirect.WifiDirectPermissions
import com.beacon.voice.VoiceNotePlayer
import com.beacon.voice.VoiceNotes
import com.beacon.voice.VoiceRecorder
import com.beacon.voice.isVoiceNote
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
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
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
    // D-118: whether to tell the other phone when you're typing or recording.
    shareTyping: Boolean,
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

    // D-118: "typing…" and "recording audio…". Yours go to the other phone over the live
    // link only, never through the mesh, and only with the You tab switch on; theirs
    // arrive at this phone's GATT server and are read from PeerActivity.
    val currentShareTyping by rememberUpdatedState(shareTyping)
    val outgoingActivity = remember(peer.id) {
        OutgoingActivity(scope, now = SystemClock::elapsedRealtime) { activity ->
            if (currentShareTyping || activity == null) {
                connection.takeIf { connectionState == ChatConnectionState.READY }?.sendActivity(activity)
            }
        }
    }
    DisposableEffect(peer.id) { onDispose { outgoingActivity.stop() } }
    LaunchedEffect(resumed) { if (!resumed) outgoingActivity.stop() }
    val peerActivity by remember(peer.id) {
        PeerActivity.tracker.activity.map { it[peer.id] }.distinctUntilChanged()
    }.collectAsState(initial = null)

    // D-115: voice notes. One recorder and one player for this chat; both stop when it
    // closes. The recording goes straight into the file it's sent from, named by the id
    // its message will have, like a picked photo's copy (docs/08 §9).
    val haptics = LocalHapticFeedback.current
    val voiceRecorder = remember { VoiceRecorder(context.applicationContext) }
    val voicePlayer = remember { VoiceNotePlayer() }
    val recordingMode = remember { mutableStateOf(RecordingMode.NONE) }
    var recordingId by remember { mutableStateOf<String?>(null) }
    var recordingElapsedMs by remember { mutableLongStateOf(0L) }
    DisposableEffect(Unit) {
        onDispose {
            voiceRecorder.cancel()
            voicePlayer.release()
        }
    }
    // Asked for the first time the mic is held, the same on demand way Add contact asks
    // for the camera. The press that asks doesn't record; the next one does.
    val micPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) Toast.makeText(context, R.string.voice_mic_refused, Toast.LENGTH_LONG).show()
    }

    fun finishRecording() {
        if (recordingMode.value == RecordingMode.NONE) return
        recordingMode.value = RecordingMode.NONE
        outgoingActivity.stop()
        val messageId = recordingId ?: return
        recordingId = null
        val file = voiceNoteFile(context, messageId)
        val mimeType = voiceRecorder.mimeType
        val durationMs = voiceRecorder.finish()
        // D-115: a press too short to be a note is almost always a mistaken tap.
        if (durationMs == null || durationMs < VoiceNotes.MIN_DURATION_MS) {
            file.delete()
            Toast.makeText(context, R.string.voice_too_short, Toast.LENGTH_SHORT).show()
            return
        }
        val activeConversationId = conversationId ?: run {
            file.delete()
            return
        }
        // D-110's rule for photos: with no connection the note waits on the clock, and
        // resendFailedAttachments sends it when this chat next connects.
        val activeConnection = connection.takeIf { connectionState == ChatConnectionState.READY }
        scope.launch {
            val message = saveRecordedVoiceNote(messageId, file, mimeType, activeConversationId, messageRepository)
            if (message != null && activeConnection != null) activeConnection.sendAttachment(message)
        }
    }

    fun cancelRecording() {
        if (recordingMode.value == RecordingMode.NONE) return
        recordingMode.value = RecordingMode.NONE
        outgoingActivity.stop()
        recordingId = null
        voiceRecorder.cancel()
    }

    // True once recording has started. locked: from TalkBack's tap, which can't hold.
    fun startRecording(locked: Boolean): Boolean {
        if (recordingMode.value != RecordingMode.NONE || conversationId == null) return false
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return false
        }
        voicePlayer.stop()
        val messageId = UUID.randomUUID().toString()
        // The recorder's own caps are a backstop behind the timer below.
        if (!voiceRecorder.start(voiceNoteFile(context, messageId), onLimitReached = { finishRecording() })) {
            Toast.makeText(context, R.string.voice_mic_unavailable, Toast.LENGTH_SHORT).show()
            return false
        }
        recordingId = messageId
        recordingElapsedMs = 0L
        recordingMode.value = if (locked) RecordingMode.LOCKED else RecordingMode.HOLDING
        outgoingActivity.recording()
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        return true
    }

    // The timer, and D-115's 60 second limit: the note stops and is sent.
    val isRecording = recordingMode.value != RecordingMode.NONE
    LaunchedEffect(isRecording) {
        while (recordingMode.value != RecordingMode.NONE) {
            recordingElapsedMs = voiceRecorder.elapsedMs()
            if (recordingElapsedMs >= VoiceNotes.MAX_DURATION_MS) {
                finishRecording()
                break
            }
            delay(RECORDING_TICK_MS)
        }
    }
    // Leaving Beacon mid-recording: Android cuts the microphone off for an app in the
    // background. A held note is dropped, since the finger that held it is gone; a
    // locked one is sent with what it has.
    LaunchedEffect(resumed) {
        if (resumed) return@LaunchedEffect
        when (recordingMode.value) {
            RecordingMode.HOLDING -> cancelRecording()
            RecordingMode.LOCKED -> finishRecording()
            RecordingMode.NONE -> Unit
        }
    }

    // D-088: whether this peer has a live Bluetooth link right now, the same test the
    // signal line below already uses; drives the header avatar's ring.
    val ring = if (signal != null) AvatarRing.IN_RANGE else AvatarRing.NONE

    // D-095: whether text can go through the mesh when there's no live connection, which
    // needs this peer's encryption key on file. Observed rather than read once: the key
    // can arrive while the chat is open (the peer resolves, or messages us via the mesh).
    // D-121: the row as it is now, also for whether they're a contact, which can change
    // while the chat is open (Accept, or a card added on the other screen).
    val livePeer by remember(peer.id, peerRepository) {
        peerRepository.observeAll().map { peers -> peers.firstOrNull { it.id == peer.id } ?: peer }.distinctUntilChanged()
    }.collectAsState(initial = peer)
    val meshAvailable = livePeer.encryptionPublicKey != null
    // D-121: someone who isn't a contact has written: Accept, Delete and Block take the
    // message box's place until one is chosen. Writing first yourself makes them a
    // contact, so an empty chat with someone nearby still shows the box.
    val isRequest = IncomingPolicy.isMessageRequest(
        livePeer.contactStatus,
        hasMessages = messages.any { it.direction == MessageDirection.INCOMING }
    )
    var pendingRequestAction by remember(peer.id) { mutableStateOf<RequestAction?>(null) }
    val removeConversation: (block: Boolean) -> Unit = { block ->
        val id = conversationId
        scope.launch {
            removeChat(peerRepository, conversationRepository, messageRepository, messageNotifier, peer.id, id, block)
            onBack()
        }
    }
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

    // D-118: when their typing bubble appears and you're already at the newest message,
    // bring it into view; if you've scrolled up to read, leave you there.
    LaunchedEffect(peerActivity != null) {
        if (peerActivity == null) return@LaunchedEffect
        val layout = listState.layoutInfo
        val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: return@LaunchedEffect
        if (lastVisible >= layout.totalItemsCount - 2) listState.animateScrollToItem(layout.totalItemsCount - 1)
    }

    // D-120: only a contact's typing is shown.
    val currentPeerActivity = peerActivity?.takeIf { IncomingPolicy.showsActivity(livePeer.contactStatus) }
    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant)) {
        ChatHeader(
            peer = peer,
            ring = ring,
            statusText = when {
                currentPeerActivity != null -> activityStatusText(currentPeerActivity)
                outOfRange && meshAvailable -> stringResource(R.string.chat_status_mesh)
                else -> chatStatusText(connectionState, retryPhase, signal)
            },
            statusColor = when {
                currentPeerActivity != null -> MaterialTheme.colorScheme.primary
                outOfRange && meshAvailable -> BeaconColors.Faint
                else -> chatStatusColor(connectionState, retryPhase)
            },
            showRetry = retryPhase == RetryPhase.GAVE_UP,
            onRetry = { retryRequest++ },
            onBack = onBack,
            // D-122: a long press on them opens Delete chat and Block. Both ask first.
            canBlock = !livePeer.contactStatus.isBlocked,
            onDeleteChat = { pendingRequestAction = RequestAction.DELETE },
            onBlock = { pendingRequestAction = RequestAction.BLOCK }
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
                    is ChatItem.Bubble -> MessageRow(item.message, item.startsRun, saveToGallery, voicePlayer)
                }
            }
            // D-118: three dots (or a mic) in a bubble of theirs, as other messengers show.
            currentPeerActivity?.let { activity ->
                item(key = "peer-activity") { ActivityBubble(activity, peer.displayName) }
            }
        }

        if (isRequest) {
            RequestBar(
                peer = livePeer,
                onAccept = { scope.launch { peerRepository.accept(peer.id) } },
                onDelete = { pendingRequestAction = RequestAction.DELETE },
                onBlock = { pendingRequestAction = RequestAction.BLOCK }
            )
        } else MessageInput(
            textEnabled = connected || meshAvailable,
            // D-110: a photo can be picked at any time; without a connection it waits.
            attachEnabled = conversationId != null,
            throughMesh = !connected && meshAvailable,
            // D-115: like a photo, a voice note can be recorded at any time.
            voiceEnabled = conversationId != null,
            recording = recordingMode.value,
            currentRecording = { recordingMode.value },
            recordingElapsedMs = recordingElapsedMs,
            onRecordStart = { locked -> startRecording(locked) },
            onRecordLock = { if (recordingMode.value == RecordingMode.HOLDING) recordingMode.value = RecordingMode.LOCKED },
            onRecordFinish = { finishRecording() },
            onRecordCancel = { cancelRecording() },
            onTextChanged = { text -> if (text.isBlank()) outgoingActivity.stop() else outgoingActivity.typing() },
            onSend = { text ->
                outgoingActivity.stop()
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

    pendingRequestAction?.let { action ->
        RequestActionDialog(
            action = action,
            name = livePeer.displayName,
            isContact = livePeer.contactStatus == ContactStatus.ACCEPTED,
            onConfirm = {
                pendingRequestAction = null
                removeConversation(action == RequestAction.BLOCK)
            },
            onDismiss = { pendingRequestAction = null }
        )
    }
}

// D-121: in place of the message box while a chat is a message request.
@Composable
private fun RequestBar(peer: Peer, onAccept: () -> Unit, onDelete: () -> Unit, onBlock: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 14.dp)
    ) {
        Text(
            stringResource(R.string.request_bar_title, peer.displayName),
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold)
        )
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.request_bar_id, beaconIdOf(peer.id)),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(4.dp))
        Text(
            stringResource(R.string.request_bar_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onBlock,
                shape = RoundedCornerShape(22.dp),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                modifier = Modifier.weight(1f)
            ) { Text(stringResource(R.string.request_block)) }
            OutlinedButton(
                onClick = onDelete,
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier.weight(1f)
            ) { Text(stringResource(R.string.request_delete)) }
            Button(
                onClick = onAccept,
                shape = RoundedCornerShape(22.dp),
                modifier = Modifier.weight(1f)
            ) { Text(stringResource(R.string.request_accept)) }
        }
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
    onBack: () -> Unit,
    canBlock: Boolean,
    onDeleteChat: () -> Unit,
    onBlock: () -> Unit
) {
    val haptics = LocalHapticFeedback.current
    var menuOpen by remember { mutableStateOf(false) }
    val menuLabel = stringResource(R.string.chat_person_menu_label)
    val openMenu = {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        menuOpen = true
    }
    Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BackButton(onBack)
            // D-122: long press only, as the person asked; a tap does nothing. TalkBack
            // offers the same menu as a long press action.
            Box(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(14.dp))
                        .pointerInput(Unit) { detectTapGestures(onLongPress = { openMenu() }) }
                        .semantics { onLongClick(label = menuLabel) { openMenu(); true } }
                        .padding(end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RingedAvatar(peer.id, peer.displayName, size = 44.dp, ring = ring)
                    Spacer(Modifier.width(10.dp))
                    Column {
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
                }
                ChatOptionsMenu(
                    expanded = menuOpen,
                    onDismiss = { menuOpen = false },
                    name = peer.displayName,
                    canBlock = canBlock,
                    onDeleteChat = onDeleteChat,
                    onBlock = onBlock
                )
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

// D-115: where a voice note is recorded to, and later sent from or played from: the same
// folder and naming as every other attachment.
private fun voiceNoteFile(context: Context, messageId: String): File = File(context.filesDir, "attachments/$messageId")

// D-115: the finished recording becomes an outgoing attachment row, Sending until it goes.
// Null (and the file gone) if it came out over the receiver's size limit, which the
// recorder's own cap should never let happen.
private suspend fun saveRecordedVoiceNote(
    messageId: String,
    file: File,
    mimeType: String,
    conversationId: String,
    messageRepository: MessageRepository
): Message? {
    val bytes = withContext(Dispatchers.IO) { file.takeIf { it.isFile }?.readBytes() } ?: return null
    if (bytes.isEmpty() || bytes.size > VoiceNotes.MAX_BYTES) {
        withContext(Dispatchers.IO) { file.delete() }
        return null
    }
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
    return messageRepository.createOutgoingAttachment(
        messageId = messageId,
        conversationId = conversationId,
        fileName = VoiceNotes.fileName(stamp, mimeType),
        mimeType = mimeType,
        sizeBytes = bytes.size.toLong(),
        contentHash = sha256(bytes),
        localPath = file.absolutePath
    )
}

// D-115: where a recording stands. HOLDING: the finger is on the mic, letting go sends.
// LOCKED: slid up, so it carries on hands free until Send or the bin is tapped.
private enum class RecordingMode { NONE, HOLDING, LOCKED }

private const val RECORDING_TICK_MS = 100L
private val VOICE_CANCEL_SLIDE = 110.dp
private val VOICE_LOCK_SLIDE = 80.dp

// "0:07", "1:00".
private fun formatVoiceDuration(ms: Long): String {
    val seconds = (ms / 1000).coerceAtLeast(0)
    return String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60)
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
        // D-110: waiting photos (picked with no connection) as well as failed ones.
        // D-116: voice notes first, even while a transfer holds this phone's one Wi-Fi
        // Direct slot (D-103), which everything else waits out instead of queueing behind.
        val next = AttachmentResendOrder.next(
            unsent = messageRepository.getUnsentOutgoingAttachments(conversationId),
            triesById = triesById,
            triesPerConnection = AttachmentResendPolicy.TRIES_PER_CONNECTION,
            wifiDirectBusy = WifiDirectTransferGate.isBusy()
        )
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
private fun MessageRow(message: Message, startsRun: Boolean, onSaveToGallery: (Message) -> Unit, voicePlayer: VoiceNotePlayer) {
    val isOutgoing = message.direction == MessageDirection.OUTGOING
    val maxBubbleWidth = (LocalConfiguration.current.screenWidthDp * 0.78f).dp
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = if (startsRun) 10.dp else 3.dp),
        horizontalArrangement = if (isOutgoing) Arrangement.End else Arrangement.Start
    ) {
        // docs/08 §10: an attachment message reuses this row's existing
        // outgoing/incoming alignment, only the bubble's content branches, a chat with
        // attachments still reads as one continuous thread, not a separate screen.
        if (message.attachmentState != null && message.isVoiceNote()) {
            VoiceNoteBubble(message, maxBubbleWidth, voicePlayer)
        } else if (message.attachmentState != null) {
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

// D-115: a voice note's bubble: play or pause, how far it has played, and its length,
// with the same ticks as a text. Playable once its file is on this phone (your own, or a
// received one whose hash matched); until then it says Receiving, or Failed.
@Composable
private fun VoiceNoteBubble(message: Message, maxWidth: Dp, player: VoiceNotePlayer) {
    val isOutgoing = message.direction == MessageDirection.OUTGOING
    val colors = bubbleColors(message)
    val attachmentState = message.attachmentState ?: return
    val playable = attachmentState == AttachmentState.LOCAL || attachmentState == AttachmentState.RECEIVED
    val path = message.attachmentLocalPath
    val durationMs by produceState<Long?>(initialValue = null, path, playable) {
        value = if (playable && path != null) withContext(Dispatchers.IO) { VoiceNotePlayer.durationMs(path) } else null
    }
    val active = player.activeMessageId == message.id
    val playing = active && player.isPlaying
    var positionMs by remember { mutableIntStateOf(0) }
    LaunchedEffect(active, playing) {
        if (!active) {
            positionMs = 0
            return@LaunchedEffect
        }
        positionMs = player.positionMs()
        while (playing) {
            delay(VOICE_PROGRESS_TICK_MS)
            positionMs = player.positionMs()
        }
    }
    val progress = durationMs?.takeIf { it > 0 }?.let { (positionMs.toFloat() / it).coerceIn(0f, 1f) } ?: 0f
    val detail = when {
        !playable -> attachmentStateText(attachmentState)
        active -> formatVoiceDuration(positionMs.toLong())
        else -> durationMs?.let(::formatVoiceDuration) ?: ""
    }
    val detailColor = if (!isOutgoing && attachmentState == AttachmentState.FAILED) BeaconColors.Danger else colors.meta
    val playLabel = stringResource(if (playing) R.string.voice_pause_description else R.string.voice_play_description)
    val noteLabel = stringResource(R.string.voice_note_label)

    Row(
        modifier = Modifier
            .width(minOf(maxWidth, ATTACHMENT_BUBBLE_WIDTH))
            .clip(if (isOutgoing) OutgoingBubbleShape else IncomingBubbleShape)
            .background(colors.background)
            .padding(start = 8.dp, end = 10.dp, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(colors.tile)
                .clickable(enabled = playable && path != null, role = Role.Button) {
                    if (path != null) player.toggle(message.id, path)
                }
                .semantics { contentDescription = if (playable) playLabel else noteLabel },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                when {
                    !playable -> BeaconIcons.Mic
                    playing -> BeaconIcons.Pause
                    else -> BeaconIcons.Play
                },
                contentDescription = null,
                tint = colors.tileIcon,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Box(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(colors.meta.copy(alpha = 0.3f))
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(progress)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(colors.content)
                )
            }
            Row(modifier = Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(detail, style = MaterialTheme.typography.labelSmall, color = detailColor, modifier = Modifier.weight(1f))
                MetaLine(message, colors.meta)
            }
        }
    }
}

private const val VOICE_PROGRESS_TICK_MS = 50L

@Composable
internal fun activityStatusText(activity: ChatActivity): String = stringResource(
    when (activity) {
        ChatActivity.TYPING -> R.string.chat_status_typing
        ChatActivity.RECORDING -> R.string.chat_status_recording
    }
)

// D-118: their bubble at the bottom of the chat while they type (three dots rising in
// turn) or record (a mic, then the dots).
@Composable
private fun ActivityBubble(activity: ChatActivity, name: String) {
    val colors = MaterialTheme.colorScheme
    val description = stringResource(
        if (activity == ChatActivity.TYPING) R.string.chat_activity_typing_description else R.string.chat_activity_recording_description,
        name
    )
    val phase by rememberInfiniteTransition(label = "activityDots").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(ACTIVITY_DOTS_CYCLE_MS, easing = LinearEasing)),
        label = "activityDotsPhase"
    )
    Row(modifier = Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.Start) {
        Row(
            modifier = Modifier
                .clip(IncomingBubbleShape)
                .background(colors.surface)
                .padding(horizontal = 16.dp, vertical = 14.dp)
                .semantics { contentDescription = description },
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (activity == ChatActivity.RECORDING) {
                Icon(BeaconIcons.Mic, contentDescription = null, tint = colors.primary, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
            }
            repeat(3) { index ->
                // Each dot peaks a third of a cycle after the one before.
                val wave = ((phase - index / 3f) % 1f + 1f) % 1f
                val lift = if (wave < 0.5f) wave * 2f else (1f - wave) * 2f
                Box(
                    Modifier
                        .padding(horizontal = 2.5.dp)
                        .size(7.dp)
                        .graphicsLayer {
                            translationY = -lift * 4.dp.toPx()
                            alpha = 0.35f + 0.65f * lift
                        }
                        .clip(CircleShape)
                        .background(colors.onSurfaceVariant)
                )
            }
        }
    }
}

private const val ACTIVITY_DOTS_CYCLE_MS = 1200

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
// beside it, which is the mic while nothing is typed (D-115). Attaching needs a live connection (attachEnabled): docs/08 §10's offer and
// response, and the file itself over Wi-Fi Direct, are phone to phone. Text also works
// without one when it can go through the mesh (D-095); the hint says which.
@Composable
private fun MessageInput(
    textEnabled: Boolean,
    attachEnabled: Boolean,
    throughMesh: Boolean,
    voiceEnabled: Boolean,
    recording: RecordingMode,
    currentRecording: () -> RecordingMode,
    recordingElapsedMs: Long,
    onRecordStart: (locked: Boolean) -> Boolean,
    onRecordLock: () -> Unit,
    onRecordFinish: () -> Unit,
    onRecordCancel: () -> Unit,
    onTextChanged: (String) -> Unit,
    onSend: (String) -> Unit,
    onAttach: () -> Unit
) {
    var text by remember { mutableStateOf("") }
    val enabled = textEnabled
    val canSend = enabled && text.isNotBlank()
    // D-115: with nothing typed, the send button is the mic, as in other messengers.
    val showMic = recording != RecordingMode.NONE || (voiceEnabled && text.isBlank())
    var slideX by remember { mutableFloatStateOf(0f) }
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
            if (recording != RecordingMode.NONE) {
                RecordingBar(recording, recordingElapsedMs, slideX, onRecordCancel)
            } else {
                IconButton(onClick = onAttach, enabled = attachEnabled) {
                    Icon(BeaconIcons.Plus, contentDescription = stringResource(R.string.chat_attach_description))
                }
                TextField(
                    value = text,
                    onValueChange = {
                        text = it
                        onTextChanged(it)
                    },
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
        }
        Spacer(Modifier.width(8.dp))
        Box(contentAlignment = Alignment.Center) {
            if (showMic) {
                MicButton(
                    recording = recording,
                    currentRecording = currentRecording,
                    onRecordStart = onRecordStart,
                    onRecordLock = onRecordLock,
                    onRecordFinish = onRecordFinish,
                    onRecordCancel = onRecordCancel,
                    onSlide = { slideX = it }
                )
            } else {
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
            // Above the held mic: slide up here to keep recording without holding.
            if (recording == RecordingMode.HOLDING) {
                LockHint(Modifier.align(Alignment.TopCenter).offset(y = (-84).dp))
            }
        }
    }
}

// D-115: hold to record, let go to send, slide left to cancel, slide up to lock. Once
// locked the button is Send. TalkBack can't hold and slide, so its tap starts a locked
// recording, and a second tap sends it.
@Composable
private fun MicButton(
    recording: RecordingMode,
    currentRecording: () -> RecordingMode,
    onRecordStart: (locked: Boolean) -> Boolean,
    onRecordLock: () -> Unit,
    onRecordFinish: () -> Unit,
    onRecordCancel: () -> Unit,
    onSlide: (Float) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val cancelPx = with(density) { VOICE_CANCEL_SLIDE.toPx() }
    val lockPx = with(density) { VOICE_LOCK_SLIDE.toPx() }
    // The gesture below runs for the button's whole life, so it reads the latest of these.
    val start by rememberUpdatedState(onRecordStart)
    val lock by rememberUpdatedState(onRecordLock)
    val finish by rememberUpdatedState(onRecordFinish)
    val cancel by rememberUpdatedState(onRecordCancel)
    val mode by rememberUpdatedState(currentRecording)
    val slide by rememberUpdatedState(onSlide)
    val scale by animateFloatAsState(if (recording == RecordingMode.HOLDING) 1.22f else 1f, label = "micScale")
    val description = stringResource(if (recording == RecordingMode.LOCKED) R.string.voice_send_action else R.string.voice_record_description)
    val actionLabel = stringResource(if (recording == RecordingMode.LOCKED) R.string.voice_send_action else R.string.voice_record_action)

    Box(
        modifier = Modifier
            .size(56.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(colors.primary)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    if (mode() == RecordingMode.LOCKED) {
                        finish()
                        return@awaitEachGesture
                    }
                    if (!start(false)) return@awaitEachGesture
                    while (true) {
                        val event = awaitPointerEvent()
                        // Stopped by itself at the time limit, or the app left the screen.
                        if (mode() != RecordingMode.HOLDING) break
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change == null || !change.pressed) {
                            finish()
                            break
                        }
                        val offset = change.position - down.position
                        slide(offset.x.coerceAtMost(0f))
                        change.consume()
                        if (offset.x < -cancelPx) {
                            cancel()
                            break
                        }
                        if (offset.y < -lockPx) {
                            lock()
                            break
                        }
                    }
                    slide(0f)
                }
            }
            .semantics {
                contentDescription = description
                onClick(label = actionLabel) {
                    if (mode() == RecordingMode.LOCKED) finish() else start(true)
                    true
                }
            },
        contentAlignment = Alignment.Center
    ) {
        Icon(
            if (recording == RecordingMode.LOCKED) BeaconIcons.Send else BeaconIcons.Mic,
            contentDescription = null,
            tint = colors.onPrimary,
            modifier = Modifier.size(if (recording == RecordingMode.LOCKED) 22.dp else 24.dp)
        )
    }
}

// D-115: what the message box shows while recording: a pulsing red dot and the timer,
// amber for the last 10 seconds; then "Slide to cancel" (following the finger) while
// held, or a bin to throw the note away once locked.
@Composable
private fun RecordingBar(recording: RecordingMode, elapsedMs: Long, slideX: Float, onCancel: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val cancelPx = with(LocalDensity.current) { VOICE_CANCEL_SLIDE.toPx() }
    val pulse by rememberInfiniteTransition(label = "recordingDot").animateFloat(
        initialValue = 1f,
        targetValue = 0.25f,
        animationSpec = infiniteRepeatable(tween(600), RepeatMode.Reverse),
        label = "recordingDotAlpha"
    )
    val timerColor = if (elapsedMs >= VoiceNotes.WARN_AFTER_MS) BeaconColors.Amber else colors.onSurface
    Row(
        modifier = Modifier.fillMaxWidth().height(56.dp).padding(end = 18.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (recording == RecordingMode.LOCKED) {
            IconButton(onClick = onCancel) {
                Icon(BeaconIcons.Trash, contentDescription = stringResource(R.string.voice_cancel_description), tint = BeaconColors.Danger)
            }
        } else {
            Spacer(Modifier.width(14.dp))
        }
        Box(
            Modifier
                .size(10.dp)
                .graphicsLayer { alpha = pulse }
                .clip(CircleShape)
                .background(BeaconColors.Danger)
        )
        Spacer(Modifier.width(8.dp))
        Text(formatVoiceDuration(elapsedMs), style = MaterialTheme.typography.bodyLarge, color = timerColor)
        Spacer(Modifier.weight(1f))
        if (recording == RecordingMode.HOLDING) {
            Row(
                modifier = Modifier
                    .offset { IntOffset(slideX.roundToInt(), 0) }
                    .graphicsLayer { alpha = 1f - (-slideX / cancelPx).coerceIn(0f, 1f) * 0.8f },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(BeaconIcons.Back, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.voice_slide_to_cancel), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        } else {
            Text(stringResource(R.string.voice_recording), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
    }
}

// D-115: a small pill above the held mic, pointing up at where the lock is.
@Composable
private fun LockHint(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val description = stringResource(R.string.voice_lock_hint)
    Column(
        modifier = modifier
            .shadow(2.dp, RoundedCornerShape(20.dp))
            .clip(RoundedCornerShape(20.dp))
            .background(colors.surface)
            .padding(horizontal = 10.dp, vertical = 10.dp)
            .semantics { contentDescription = description },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(BeaconIcons.Lock, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Spacer(Modifier.height(4.dp))
        Icon(BeaconIcons.ChevronUp, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(16.dp))
    }
}
