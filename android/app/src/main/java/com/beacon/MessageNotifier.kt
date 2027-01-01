package com.beacon

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.beacon.voice.isVoiceNote
import com.beacon.data.ContactStatus
import com.beacon.data.ConversationRepository
import com.beacon.data.Message
import com.beacon.data.MessageRepository
import com.beacon.data.PeerRepository
import com.beacon.diagnostics.BeaconLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * D-111: a notification for each conversation with new messages, unless that chat is on
 * screen. One notification per conversation (tagged with its id), updated as more arrive,
 * removed when the chat is opened. Lives for the app process, not a screen, and
 * BeaconService (D-112) keeps Bluetooth listening with the screen closed unless that's
 * switched off on the You tab, so messages arriving with Beacon closed are announced too.
 */
class MessageNotifier(
    context: Context,
    private val messageRepository: MessageRepository,
    private val conversationRepository: ConversationRepository,
    private val peerRepository: PeerRepository,
    private val scope: CoroutineScope
) {
    private val appContext = context.applicationContext

    // The conversation whose chat is on screen right now (open, and Beacon in the
    // foreground), or null. Set by ChatScreen. Volatile: written on the main thread,
    // read on the collector's.
    @Volatile
    var visibleConversationId: String? = null

    fun start() {
        createChannel()
        scope.launch {
            messageRepository.incoming.collect { message ->
                if (message.conversationId != visibleConversationId) notify(message)
            }
        }
    }

    // The chat was opened: what this notification announced has now been seen.
    fun cancel(conversationId: String) {
        NotificationManagerCompat.from(appContext).cancel(conversationId, NOTIFICATION_ID)
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            appContext.getString(R.string.notification_channel_messages),
            NotificationManager.IMPORTANCE_HIGH
        ).apply { description = appContext.getString(R.string.notification_channel_messages_description) }
        appContext.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    private suspend fun notify(message: Message) {
        // Android 13 and later: without the permission, notify() does nothing anyway;
        // checking first keeps a refused permission from logging a SecurityException.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val conversation = conversationRepository.get(message.conversationId) ?: return
        val peer = peerRepository.get(conversation.peerId) ?: return
        val unread = messageRepository.getUnreadCount(conversation.id).coerceAtLeast(1)
        // D-121: a message request names who it's from and nothing else: a stranger's
        // words don't go on the screen until the person chooses to open them.
        val isRequest = peer.contactStatus != ContactStatus.ACCEPTED
        val title = if (isRequest) appContext.getString(R.string.notification_request_title) else peer.displayName

        val body = when {
            isRequest -> appContext.getString(R.string.notification_request_text, peer.displayName)
            message.attachmentState == null -> message.content
            message.attachmentMimeType?.startsWith("image/") == true -> appContext.getString(R.string.notification_photo)
            message.isVoiceNote() -> appContext.getString(R.string.notification_voice_note)
            else -> message.attachmentFileName ?: appContext.getString(R.string.notification_file)
        }

        // Tapping opens this chat (MainActivity.openPeerIdFrom). The request code keeps
        // each conversation's PendingIntent separate, so their extras don't overwrite.
        val openChat = Intent(appContext, MainActivity::class.java).apply {
            action = MainActivity.ACTION_OPEN_CHAT
            putExtra(MainActivity.EXTRA_PEER_ID, peer.id)
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = PendingIntent.getActivity(
            appContext,
            conversation.id.hashCode(),
            openChat,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // On the lock screen: who and what stay hidden, only that something came.
        val publicVersion = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_beacon)
            .setContentTitle(appContext.getString(R.string.app_name))
            .setContentText(appContext.resources.getQuantityString(R.plurals.notification_public_text, unread, unread))
            .build()

        val notification = NotificationCompat.Builder(appContext, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_beacon)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setSubText(if (unread > 1) appContext.resources.getQuantityString(R.plurals.notification_unread, unread, unread) else null)
            .setNumber(unread)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setWhen(message.createdAt)
            .setShowWhen(true)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()

        try {
            NotificationManagerCompat.from(appContext).notify(conversation.id, NOTIFICATION_ID, notification)
        } catch (e: SecurityException) {
            BeaconLog.w(TAG, "Notification permission was withdrawn", e)
        }
    }

    private companion object {
        const val TAG = "MessageNotifier"
        const val CHANNEL_ID = "messages"
        // One id for all; the conversation id is the tag that tells them apart.
        const val NOTIFICATION_ID = 1
    }
}
