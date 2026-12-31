package com.beacon.voice

import com.beacon.data.Message

/**
 * D-115: what makes a message a voice note, and the limits on one. A voice note is an
 * ordinary attachment row (no new database columns), told apart from a picked audio file
 * by all three of: an audio type, Beacon's own file name, and a size under the cap. A
 * music file someone picks from storage keeps going over Wi-Fi Direct like any other file.
 */
object VoiceNotes {
    const val MAX_DURATION_MS = 60_000L
    // The timer turns amber here, as a warning that the note is about to stop.
    const val WARN_AFTER_MS = 50_000L
    // D-115: anything shorter is almost always a mistaken tap on the mic, so it's dropped.
    const val MIN_DURATION_MS = 1_000L
    // D-116: the most a receiver will take in one note. Measured on the phones, a 60 second
    // Opus note is about 205 KB, not the 120 KB 16 kbit/s suggests: Android's Ogg writer adds
    // roughly 11 kbit/s of its own. AAC at 24 kbit/s is about 180 KB. 320 KB leaves room.
    const val MAX_BYTES = 320 * 1024
    const val FILE_NAME_PREFIX = "voice-note"

    fun isVoiceNote(mimeType: String?, fileName: String?, sizeBytes: Long?): Boolean =
        mimeType != null && mimeType.startsWith("audio/") &&
            fileName != null && fileName.startsWith(FILE_NAME_PREFIX) &&
            sizeBytes != null && sizeBytes in 1..MAX_BYTES

    // "voice-note-20261231-142501.ogg": readable if the person ever opens it in another
    // app, and the extension lets that app's player recognise the format.
    fun fileName(timestamp: String, mimeType: String): String {
        val extension = if (mimeType == MIME_OGG) "ogg" else "m4a"
        return "$FILE_NAME_PREFIX-$timestamp.$extension"
    }

    const val MIME_OGG = "audio/ogg"
    const val MIME_MP4 = "audio/mp4"
}

fun Message.isVoiceNote(): Boolean =
    VoiceNotes.isVoiceNote(attachmentMimeType, attachmentFileName, attachmentSizeBytes)
