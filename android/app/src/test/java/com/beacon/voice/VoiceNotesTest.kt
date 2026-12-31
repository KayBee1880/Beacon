package com.beacon.voice

import com.beacon.data.AttachmentState
import com.beacon.data.Message
import com.beacon.data.MessageDirection
import com.beacon.data.MessageStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// D-115: a voice note is an attachment row told apart by its type, name and size.
class VoiceNotesTest {

    private fun attachment(mimeType: String?, fileName: String?, sizeBytes: Long?) = Message(
        id = "m",
        conversationId = "c",
        direction = MessageDirection.OUTGOING,
        content = "",
        status = MessageStatus.SENDING,
        createdAt = 0L,
        attachmentFileName = fileName,
        attachmentMimeType = mimeType,
        attachmentSizeBytes = sizeBytes,
        attachmentState = AttachmentState.LOCAL
    )

    @Test
    fun `a recorded note counts as a voice note`() {
        assertTrue(attachment("audio/ogg", "voice-note-20261231-120000.ogg", 40_000).isVoiceNote())
        assertTrue(attachment("audio/mp4", "voice-note-20261231-120000.m4a", VoiceNotes.MAX_BYTES.toLong()).isVoiceNote())
    }

    @Test
    fun `a picked audio file, a photo, an oversized or empty note and a text do not`() {
        assertFalse(attachment("audio/mpeg", "song.mp3", 40_000).isVoiceNote())
        assertFalse(attachment("image/jpeg", "voice-note-1.jpg", 40_000).isVoiceNote())
        assertFalse(attachment("audio/ogg", "voice-note-1.ogg", VoiceNotes.MAX_BYTES + 1L).isVoiceNote())
        assertFalse(attachment("audio/ogg", "voice-note-1.ogg", 0).isVoiceNote())
        assertFalse(attachment(null, null, null).isVoiceNote())
    }

    @Test
    fun `file names say what the note is and carry the right extension`() {
        assertEquals("voice-note-20261231-120000.ogg", VoiceNotes.fileName("20261231-120000", VoiceNotes.MIME_OGG))
        assertEquals("voice-note-20261231-120000.m4a", VoiceNotes.fileName("20261231-120000", VoiceNotes.MIME_MP4))
    }
}
