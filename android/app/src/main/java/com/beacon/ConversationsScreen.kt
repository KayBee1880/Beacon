package com.beacon

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.beacon.ble.PeerDiscovery
import com.beacon.data.ContactStatus
import com.beacon.data.isBlocked
import com.beacon.data.Conversation
import com.beacon.data.ConversationRepository
import com.beacon.data.Message
import com.beacon.data.MessageDirection
import com.beacon.data.MessageRepository
import com.beacon.data.IncomingPolicy
import com.beacon.data.Peer
import com.beacon.data.PeerRepository
import com.beacon.ui.Avatar
import com.beacon.ui.BackHeader
import com.beacon.ui.AvatarRing
import com.beacon.ui.BeaconColors
import com.beacon.ui.BeaconIcons
import com.beacon.ui.EmptyState
import com.beacon.ui.FilterPill
import com.beacon.ui.PresenceDot
import com.beacon.ui.RingedAvatar
import com.beacon.ui.TabHeader
import com.beacon.ui.Tag
import com.beacon.ui.formatListTime
import com.beacon.voice.isVoiceNote
import com.beacon.ble.ChatActivity
import com.beacon.ble.PeerActivity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

private data class ChatRowState(
    val conversation: Conversation,
    val peer: Peer,
    val latest: Message?,
    val reachability: PeerReachability
)

private data class AroundYouPeer(val peer: Peer, val signal: SignalStrength)

// D-091: the chat list's folders, by reach. D-111: read state now shows as a count on each
// row instead of a folder of its own.
private enum class ChatFilter { ALL, IN_RANGE, OUT_OF_RANGE }

// D-088: the Chats tab, Beacon's home screen. The old Nearby list (Milestone 2's
// PeerDiscoveryScreen) is now the "Around you" row of ringed avatars across the top, so the
// people you can reach right now and the conversations you already have sit on one
// screen. Below it, every conversation (Milestone 5) with its newest message (D-090).
@Composable
fun ConversationsScreen(
    conversationRepository: ConversationRepository,
    messageRepository: MessageRepository,
    peerRepository: PeerRepository,
    peerDiscovery: PeerDiscovery,
    // D-111: unread incoming messages per conversation id (BeaconApp collects it once for
    // this list and the Chats tab's badge).
    unreadByConversation: Map<String, Int>,
    onPeerSelected: (Peer) -> Unit,
    onAddContact: () -> Unit,
    // D-121: the "Message requests" row at the top of the list.
    onOpenRequests: () -> Unit,
    // D-122: a row's long press menu removes a chat's notification too.
    messageNotifier: MessageNotifier
) {
    val removal = rememberChatRemoval(peerRepository, conversationRepository, messageRepository, messageNotifier)
    // D-118: who is typing or recording to this phone right now.
    val activityByPeer by PeerActivity.tracker.activity.collectAsState()
    val aroundYou by remember(peerRepository, peerDiscovery) {
        combine(peerRepository.observeAll(), peerDiscovery.rssiByPeerId) { peers, rssiByPeerId ->
            val now = System.currentTimeMillis()
            peers
                // D-121: someone blocked isn't shown as around you.
                .filter { !it.contactStatus.isBlocked }
                .filter { classifyReachability(it, now) == PeerReachability.DIRECT }
                .map { peer -> AroundYouPeer(peer, bucketRssi(rssiByPeerId[peer.id] ?: Int.MIN_VALUE)) }
                .sortedBy { it.signal.ordinal }
        }
    }.collectAsState(initial = emptyList())

    val allRows by remember(conversationRepository, peerRepository, messageRepository) {
        chatRowsFlow(conversationRepository, peerRepository, messageRepository)
    }.collectAsState(initial = emptyList())
    // D-121: someone who isn't a contact and has written goes under Requests instead.
    val rows = allRows.filter { IncomingPolicy.showsInChats(it.peer.contactStatus, it.latest != null) }
    val requestRows = allRows.filter { IncomingPolicy.isMessageRequest(it.peer.contactStatus, it.latest != null) }

    var filter by rememberSaveable { mutableStateOf(ChatFilter.ALL) }
    val visibleRows = when (filter) {
        ChatFilter.ALL -> rows
        ChatFilter.IN_RANGE -> rows.filter { it.reachability == PeerReachability.DIRECT }
        ChatFilter.OUT_OF_RANGE -> rows.filter { it.reachability != PeerReachability.DIRECT }
    }

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item(key = "header") {
            TabHeader(title = stringResource(R.string.chats_wordmark), wordmark = true) {
                // D-094: add someone from their QR code or link.
                IconButton(onClick = onAddContact) {
                    Icon(
                        BeaconIcons.AddPerson,
                        contentDescription = stringResource(R.string.chats_add_contact),
                        tint = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
        item(key = "around-you") {
            AroundYouRow(aroundYou, onPeerSelected)
        }
        item(key = "filters") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 4.dp, bottom = 10.dp)
            ) {
                item {
                    FilterPill(stringResource(R.string.chats_filter_all), filter == ChatFilter.ALL) { filter = ChatFilter.ALL }
                }
                item {
                    FilterPill(stringResource(R.string.chats_filter_in_range), filter == ChatFilter.IN_RANGE) { filter = ChatFilter.IN_RANGE }
                }
                item {
                    FilterPill(stringResource(R.string.chats_filter_out_of_range), filter == ChatFilter.OUT_OF_RANGE) { filter = ChatFilter.OUT_OF_RANGE }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        if (requestRows.isNotEmpty()) {
            item(key = "requests") {
                RequestsRow(
                    requestRows,
                    unread = requestRows.sumOf { unreadByConversation[it.conversation.id] ?: 0 },
                    onClick = onOpenRequests
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
        if (visibleRows.isEmpty()) {
            item(key = "empty") {
                if (rows.isEmpty()) {
                    EmptyState(
                        icon = BeaconIcons.Chats,
                        title = stringResource(R.string.chats_empty_title),
                        body = stringResource(R.string.chats_empty_body)
                    )
                } else {
                    EmptyState(
                        icon = BeaconIcons.Chats,
                        title = stringResource(R.string.chats_filter_empty_title),
                        body = stringResource(R.string.chats_filter_empty_body)
                    )
                }
            }
        } else {
            items(visibleRows, key = { it.conversation.id }) { row ->
                ChatRow(
                    row,
                    unread = unreadByConversation[row.conversation.id] ?: 0,
                    // D-120: only a contact's typing is shown.
                    activity = activityByPeer[row.peer.id]?.takeIf { IncomingPolicy.showsActivity(row.peer.contactStatus) },
                    onClick = { onPeerSelected(row.peer) },
                    onRemove = { action -> removal.ask(row, action) }
                )
            }
        }
    }
}

// D-122: what a row's long press menu is asking to be confirmed, and the dialog for it,
// shared by the chat list and the Requests screen. The removal itself is the chat's own
// (removeChat): block first if asked, then the conversation and its files.
private class ChatRemovalState {
    var pending by mutableStateOf<Pair<ChatRowState, RequestAction>?>(null)
    fun ask(row: ChatRowState, action: RequestAction) {
        pending = row to action
    }
}

@Composable
private fun rememberChatRemoval(
    peerRepository: PeerRepository,
    conversationRepository: ConversationRepository,
    messageRepository: MessageRepository,
    messageNotifier: MessageNotifier
): ChatRemovalState {
    val state = remember { ChatRemovalState() }
    val scope = rememberCoroutineScope()
    state.pending?.let { (row, action) ->
        RequestActionDialog(
            action = action,
            name = row.peer.displayName,
            isContact = row.peer.contactStatus == ContactStatus.ACCEPTED,
            onConfirm = {
                state.pending = null
                scope.launch {
                    removeChat(
                        peerRepository,
                        conversationRepository,
                        messageRepository,
                        messageNotifier,
                        row.peer.id,
                        row.conversation.id,
                        block = action == RequestAction.BLOCK
                    )
                }
            },
            onDismiss = { state.pending = null }
        )
    }
    return state
}

// Every conversation with its person and newest message, newest first.
private fun chatRowsFlow(
    conversationRepository: ConversationRepository,
    peerRepository: PeerRepository,
    messageRepository: MessageRepository
): Flow<List<ChatRowState>> =
    combine(
        conversationRepository.observeAll(),
        peerRepository.observeAll(),
        messageRepository.observeLatestByConversation()
    ) { conversations, peers, latestByConversation ->
        val now = System.currentTimeMillis()
        val peersById = peers.associateBy { it.id }
        // mapNotNull, not a forced lookup: the FK cascade (Conversation -> Peer,
        // ON DELETE CASCADE) means a Conversation should never outlive its Peer row,
        // but these are independent Flows that don't emit in lockstep, so a brief
        // inconsistency between them costs nothing to guard against.
        conversations.mapNotNull { conversation ->
            peersById[conversation.peerId]?.let { peer ->
                ChatRowState(conversation, peer, latestByConversation[conversation.id], classifyReachability(peer, now))
            }
        }
    }

// D-121: one row above the chats while anyone is waiting: who, and how many unread.
@Composable
private fun RequestsRow(requests: List<ChatRowState>, unread: Int, onClick: () -> Unit) {
    val names = requests.take(3).joinToString(", ") { it.peer.displayName }
    val subtitle = if (requests.size > 3) stringResource(R.string.requests_row_more, names, requests.size - 3) else names
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(54.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(BeaconIcons.AddPerson, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(24.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                stringResource(R.string.requests_row_title),
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                maxLines = 1
            )
            Spacer(Modifier.height(3.dp))
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (unread > 0) {
            Spacer(Modifier.width(8.dp))
            UnreadBadge(unread)
        }
        Spacer(Modifier.width(4.dp))
        Icon(BeaconIcons.Chevron, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(20.dp))
    }
}

// D-121: messages from people who aren't contacts yet. Opening one shows the chat with
// Accept, Delete and Block in place of the message box (ChatScreen's RequestBar).
@Composable
fun MessageRequestsScreen(
    conversationRepository: ConversationRepository,
    messageRepository: MessageRepository,
    peerRepository: PeerRepository,
    unreadByConversation: Map<String, Int>,
    onPeerSelected: (Peer) -> Unit,
    onBack: () -> Unit,
    messageNotifier: MessageNotifier
) {
    val removal = rememberChatRemoval(peerRepository, conversationRepository, messageRepository, messageNotifier)
    val allRows by remember(conversationRepository, peerRepository, messageRepository) {
        chatRowsFlow(conversationRepository, peerRepository, messageRepository)
    }.collectAsState(initial = emptyList())
    val requestRows = allRows.filter { IncomingPolicy.isMessageRequest(it.peer.contactStatus, it.latest != null) }

    Column(modifier = Modifier.fillMaxSize()) {
        BackHeader(title = stringResource(R.string.requests_title), onBack = onBack)
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            item(key = "explainer") {
                Text(
                    stringResource(R.string.requests_explainer),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
                )
            }
            if (requestRows.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        icon = BeaconIcons.AddPerson,
                        title = stringResource(R.string.requests_empty_title),
                        body = stringResource(R.string.requests_empty_body)
                    )
                }
            } else {
                items(requestRows, key = { it.conversation.id }) { row ->
                    ChatRow(
                        row,
                        unread = unreadByConversation[row.conversation.id] ?: 0,
                        activity = null,
                        onClick = { onPeerSelected(row.peer) },
                        onRemove = { action -> removal.ask(row, action) }
                    )
                }
            }
        }
    }
}

@Composable
private fun AroundYouRow(peers: List<AroundYouPeer>, onPeerSelected: (Peer) -> Unit) {
    Column(modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)) {
        Text(
            stringResource(R.string.around_you_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
        )
        if (peers.isEmpty()) {
            LookingForPeople()
        } else {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(peers, key = { it.peer.id }) { nearby ->
                    AroundYouPerson(nearby, onClick = { onPeerSelected(nearby.peer) })
                }
            }
        }
    }
}

@Composable
private fun AroundYouPerson(nearby: AroundYouPeer, onClick: () -> Unit) {
    val description = stringResource(R.string.around_you_person_description, nearby.peer.displayName, signalStrengthText(nearby.signal))
    Column(
        modifier = Modifier
            .width(72.dp)
            .clickable(onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
            }
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        RingedAvatar(nearby.peer.id, nearby.peer.displayName, size = 64.dp, ring = AvatarRing.IN_RANGE)
        Spacer(Modifier.height(6.dp))
        Text(
            nearby.peer.displayName,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

// Shown while nobody is in range: a softly pulsing dashed ring, so it reads as "still
// looking" rather than as an error.
@Composable
private fun LookingForPeople() {
    val pulse by rememberInfiniteTransition(label = "looking").animateFloat(
        initialValue = 0.45f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100), RepeatMode.Reverse),
        label = "looking-alpha"
    )
    val faint = BeaconColors.Faint
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .drawBehind {
                    val strokePx = 2.5.dp.toPx()
                    drawCircle(
                        color = faint,
                        radius = (size.minDimension - strokePx) / 2f,
                        style = Stroke(width = strokePx, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 7f)))
                    )
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                BeaconIcons.Broadcast,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(26.dp).alpha(pulse)
            )
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(stringResource(R.string.around_you_empty_title), style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.around_you_empty_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// D-122: a tap opens the chat; a long press opens the same Delete chat and Block menu as
// a long press on the person in their chat.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatRow(
    row: ChatRowState,
    unread: Int,
    activity: ChatActivity?,
    onClick: () -> Unit,
    onRemove: (RequestAction) -> Unit
) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var menuOpen by remember { mutableStateOf(false) }
    val inRange = row.reachability == PeerReachability.DIRECT
    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        menuOpen = true
                    },
                    onLongClickLabel = stringResource(R.string.chat_person_menu_label)
                )
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box {
                Avatar(row.peer.id, row.peer.displayName, size = 54.dp)
                if (inRange) {
                    PresenceDot(
                        color = BeaconColors.Online,
                        outline = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.align(Alignment.BottomEnd)
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        row.peer.displayName,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.ExtraBold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(Modifier.width(8.dp))
                    // D-111: the time turns to the accent color while there's something unread.
                    Text(
                        formatListTime(context, row.conversation.lastMessageAt),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (unread > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.height(3.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (row.reachability == PeerReachability.MESH_ONLY) {
                        Tag(stringResource(R.string.chats_tag_via_mesh))
                        Spacer(Modifier.width(6.dp))
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        // D-118: while they're typing or recording, that replaces the preview.
                        if (activity != null) {
                            Text(
                                activityStatusText(activity),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1
                            )
                        } else {
                            PreviewLine(row.latest, unread = unread > 0)
                        }
                    }
                    if (unread > 0) {
                        Spacer(Modifier.width(8.dp))
                        UnreadBadge(unread)
                    }
                }
            }
        }
        ChatOptionsMenu(
            expanded = menuOpen,
            onDismiss = { menuOpen = false },
            name = row.peer.displayName,
            canBlock = !row.peer.contactStatus.isBlocked,
            onDeleteChat = { onRemove(RequestAction.DELETE) },
            onBlock = { onRemove(RequestAction.BLOCK) }
        )
    }
}

// D-090: the newest message, one line. Your own messages lead with their delivery tick,
// attachments with a photo or file icon and "Photo" or the file's name.
@Composable
private fun PreviewLine(latest: Message?, unread: Boolean) {
    // D-111: unread previews in full color and bolder, so they stand out down the list.
    val muted = if (unread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    val previewStyle = if (unread) {
        MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold)
    } else {
        MaterialTheme.typography.bodyMedium
    }
    if (latest == null) {
        Text(stringResource(R.string.chats_preview_empty), style = MaterialTheme.typography.bodyMedium, color = muted, maxLines = 1)
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (latest.direction == MessageDirection.OUTGOING) {
            MessageStatusIcon(latest.status, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(4.dp))
        }
        val text = if (latest.attachmentState != null) {
            val isImage = latest.attachmentMimeType?.startsWith("image/") == true
            // D-115: a voice note says so, rather than showing its file name.
            val isVoiceNote = latest.isVoiceNote()
            Icon(
                when {
                    isImage -> BeaconIcons.Image
                    isVoiceNote -> BeaconIcons.Mic
                    else -> BeaconIcons.File
                },
                contentDescription = null,
                tint = muted,
                modifier = Modifier.size(15.dp)
            )
            Spacer(Modifier.width(4.dp))
            when {
                isImage -> stringResource(R.string.chats_preview_photo)
                isVoiceNote -> stringResource(R.string.chats_preview_voice_note)
                else -> latest.attachmentFileName ?: stringResource(R.string.chats_preview_file)
            }
        } else {
            latest.content
        }
        Text(text, style = previewStyle, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

// D-111: how many messages in this chat are unread; 99+ past that.
@Composable
private fun UnreadBadge(count: Int) {
    // Through Resources rather than pluralStringResource, which this Compose version may
    // still mark experimental.
    val description = LocalContext.current.resources.getQuantityString(R.plurals.chats_unread_description, count, count)
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 22.dp, minHeight = 22.dp)
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary)
            .clearAndSetSemantics { contentDescription = description }
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            if (count > 99) "99+" else count.toString(),
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
            color = MaterialTheme.colorScheme.onPrimary
        )
    }
}
