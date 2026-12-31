package com.beacon

import com.beacon.data.Message
import com.beacon.voice.isVoiceNote

/**
 * D-102/D-116: which of a conversation's unsent attachments an open, connected chat sends
 * next. unsent is oldest first (MessageDao.getUnsentOutgoingAttachments). Voice notes go
 * first: they travel over the Bluetooth link, so Wi-Fi Direct being busy doesn't hold
 * them up, and they take seconds rather than minutes. Anything else waits while Wi-Fi
 * Direct is busy (D-103). Each attachment gets triesPerConnection tries per connection.
 */
object AttachmentResendOrder {
    fun next(
        unsent: List<Message>,
        triesById: Map<String, Int>,
        triesPerConnection: Int,
        wifiDirectBusy: Boolean
    ): Message? {
        val eligible = unsent.filter { (triesById[it.id] ?: 0) < triesPerConnection }
        return eligible.firstOrNull { it.isVoiceNote() }
            ?: eligible.firstOrNull { !it.isVoiceNote() }.takeIf { !wifiDirectBusy }
    }
}
