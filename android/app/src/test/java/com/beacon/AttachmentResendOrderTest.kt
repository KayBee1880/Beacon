package com.beacon

import com.beacon.data.AttachmentState
import com.beacon.data.Message
import com.beacon.data.MessageDirection
import com.beacon.data.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

// D-102/D-116: an open chat sends waiting voice notes first, and photos only while Wi-Fi
// Direct is free, each a few times per connection.
class AttachmentResendOrderTest {

    private fun photo(id: String) = attachment(id, "image/jpeg", "photo.jpg")
    private fun voiceNote(id: String) = attachment(id, "audio/ogg", "voice-note-20261231-120000.ogg")

    private fun attachment(id: String, mimeType: String, fileName: String) = Message(
        id = id,
        conversationId = "c",
        direction = MessageDirection.OUTGOING,
        content = "",
        status = MessageStatus.FAILED,
        createdAt = 0L,
        attachmentFileName = fileName,
        attachmentMimeType = mimeType,
        attachmentSizeBytes = 30_000,
        attachmentState = AttachmentState.LOCAL
    )

    @Test
    fun `a voice note goes before an older photo`() {
        val next = AttachmentResendOrder.next(listOf(photo("p1"), voiceNote("v1")), emptyMap(), 3, wifiDirectBusy = false)
        assertEquals("v1", next?.id)
    }

    @Test
    fun `oldest first among photos once no voice note is waiting`() {
        val next = AttachmentResendOrder.next(listOf(photo("p1"), photo("p2")), emptyMap(), 3, wifiDirectBusy = false)
        assertEquals("p1", next?.id)
    }

    @Test
    fun `a busy Wi-Fi Direct holds photos back but not voice notes`() {
        assertNull(AttachmentResendOrder.next(listOf(photo("p1")), emptyMap(), 3, wifiDirectBusy = true))
        assertEquals("v1", AttachmentResendOrder.next(listOf(photo("p1"), voiceNote("v1")), emptyMap(), 3, wifiDirectBusy = true)?.id)
    }

    @Test
    fun `an attachment out of tries for this connection is skipped`() {
        val next = AttachmentResendOrder.next(listOf(voiceNote("v1"), photo("p1")), mapOf("v1" to 3), 3, wifiDirectBusy = false)
        assertEquals("p1", next?.id)
        assertNull(AttachmentResendOrder.next(listOf(voiceNote("v1")), mapOf("v1" to 3), 3, wifiDirectBusy = false))
    }
}
