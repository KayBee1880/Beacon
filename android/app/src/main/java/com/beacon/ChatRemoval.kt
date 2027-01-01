package com.beacon

import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.beacon.data.ContactStatus
import com.beacon.data.ConversationRepository
import com.beacon.data.MessageRepository
import com.beacon.data.PeerRepository
import com.beacon.ui.BeaconIcons
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

// D-121/D-122: Delete and Block, wherever they're offered: a request's bar, the long press
// menu on the person in their chat, and the long press menu on a row of the chat list.

// What a Delete or Block is waiting to be confirmed for.
internal enum class RequestAction { DELETE, BLOCK }

// Blocked first, so nothing arriving meanwhile lands in a new conversation. Delete, and
// Block on someone who wasn't a contact (a request), then remove the conversation, its
// messages and files. D-122: Block on a contact keeps the chat, hidden while they're
// blocked (IncomingPolicy.showsInChats), marked read so it doesn't count on the Chats
// badge, and back as it was when they're unblocked. Its notification goes either way.
// NonCancellable: leaving the screen half way must not leave the files gone but the chat
// still there.
internal suspend fun removeChat(
    peerRepository: PeerRepository,
    conversationRepository: ConversationRepository,
    messageRepository: MessageRepository,
    messageNotifier: MessageNotifier,
    peerId: String,
    conversationId: String?,
    block: Boolean
) = withContext(NonCancellable) {
    val wasContact = peerRepository.contactStatus(peerId) == ContactStatus.ACCEPTED
    if (block) peerRepository.block(peerId)
    if (conversationId != null) {
        if (block && wasContact) {
            conversationRepository.markRead(conversationId)
        } else {
            messageRepository.deleteConversation(conversationId)
        }
        messageNotifier.cancel(conversationId)
    }
}

// Each asks first. Delete can't be undone (the messages go): for a contact it says they
// stay a contact, for a request that they can write again. Block on a contact says the
// chat is kept for if they're unblocked; on a request, that their messages go (D-122).
@Composable
internal fun RequestActionDialog(action: RequestAction, name: String, isContact: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val block = action == RequestAction.BLOCK
    val title = when {
        block -> R.string.request_block_confirm_title
        isContact -> R.string.chat_delete_confirm_title
        else -> R.string.request_delete_confirm_title
    }
    val body = when {
        block && isContact -> R.string.chat_block_confirm_body
        block -> R.string.request_block_confirm_body
        isContact -> R.string.chat_delete_confirm_body
        else -> R.string.request_delete_confirm_body
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title, name)) },
        text = { Text(stringResource(body, name)) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) { Text(stringResource(if (block) R.string.request_block else R.string.request_delete)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.request_cancel)) } }
    )
}

// D-122: the long press menu on a person, in their chat's header and on their row in the
// chat list: Delete chat, and Block (red) unless they're already blocked.
@Composable
internal fun ChatOptionsMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    name: String,
    canBlock: Boolean,
    onDeleteChat: () -> Unit,
    onBlock: () -> Unit
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        DropdownMenuItem(
            text = { Text(stringResource(R.string.chat_menu_delete)) },
            leadingIcon = { Icon(BeaconIcons.Trash, contentDescription = null, modifier = Modifier.size(20.dp)) },
            onClick = {
                onDismiss()
                onDeleteChat()
            }
        )
        if (canBlock) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.chat_menu_block, name), color = MaterialTheme.colorScheme.error) },
                leadingIcon = {
                    Icon(BeaconIcons.Block, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
                },
                onClick = {
                    onDismiss()
                    onBlock()
                }
            )
        }
    }
}
