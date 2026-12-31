package com.beacon.ble

import com.beacon.voice.VoiceNotes
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest

// D-116: the most file bytes one voice note part carries. A part frame, encrypted, is a
// little over 16 KB, far below FrameReassembler's 64 KB frame limit, and a text typed
// while a note goes out waits behind one part at most, not the whole note.
const val VOICE_NOTE_PART_BYTES = 16 * 1024

private const val VOICE_NOTE_ID_LENGTH_BYTES = 36
private const val VOICE_NOTE_HASH_LENGTH_BYTES = 32
// Beacon's own names and audio types are far shorter; anything longer is a broken frame.
private const val VOICE_NOTE_MAX_TEXT_BYTES = 255

/** D-116: the first frame of a voice note: what follows, and how to check it once it's in. */
@Suppress("ArrayInDataClass")
data class VoiceNoteStart(
    val messageId: String,
    val fileName: String,
    val mimeType: String,
    val sizeBytes: Long,
    val contentHash: ByteArray,
    val partCount: Int
)

/** D-116: one piece of a voice note's file, numbered from 0. */
@Suppress("ArrayInDataClass")
data class VoiceNotePart(
    val messageId: String,
    val index: Int,
    val data: ByteArray
)

/**
 * The plaintext inside a decrypted voice note start or part frame (0x09 and 0x0A).
 * Encrypted with the session key like every other frame; this is only the layout.
 */
object VoiceNoteFramePlaintext {

    fun encodeStart(start: VoiceNoteStart): ByteArray {
        val fileNameBytes = start.fileName.toByteArray(Charsets.UTF_8)
        val mimeTypeBytes = start.mimeType.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(
            VOICE_NOTE_ID_LENGTH_BYTES +
                4 + fileNameBytes.size +
                4 + mimeTypeBytes.size +
                8 +
                VOICE_NOTE_HASH_LENGTH_BYTES +
                4
        )
            .put(start.messageId.toByteArray(Charsets.US_ASCII))
            .putInt(fileNameBytes.size).put(fileNameBytes)
            .putInt(mimeTypeBytes.size).put(mimeTypeBytes)
            .putLong(start.sizeBytes)
            .put(start.contentHash)
            .putInt(start.partCount)
            .array()
    }

    // Null for anything malformed: too short, a field that runs past the end, or bytes
    // left over after the last field.
    fun decodeStart(plaintext: ByteArray): VoiceNoteStart? {
        val buffer = ByteBuffer.wrap(plaintext)
        if (buffer.remaining() < VOICE_NOTE_ID_LENGTH_BYTES) return null
        val messageId = ByteArray(VOICE_NOTE_ID_LENGTH_BYTES).also { buffer.get(it) }

        fun readText(): ByteArray? {
            if (buffer.remaining() < 4) return null
            val length = buffer.int
            if (length < 0 || length > VOICE_NOTE_MAX_TEXT_BYTES || buffer.remaining() < length) return null
            return ByteArray(length).also { buffer.get(it) }
        }

        val fileName = readText() ?: return null
        val mimeType = readText() ?: return null
        if (buffer.remaining() != 8 + VOICE_NOTE_HASH_LENGTH_BYTES + 4) return null
        val sizeBytes = buffer.long
        val contentHash = ByteArray(VOICE_NOTE_HASH_LENGTH_BYTES).also { buffer.get(it) }
        val partCount = buffer.int

        return VoiceNoteStart(
            messageId = String(messageId, Charsets.US_ASCII),
            fileName = String(fileName, Charsets.UTF_8),
            mimeType = String(mimeType, Charsets.UTF_8),
            sizeBytes = sizeBytes,
            contentHash = contentHash,
            partCount = partCount
        )
    }

    fun encodePart(part: VoiceNotePart): ByteArray =
        ByteBuffer.allocate(VOICE_NOTE_ID_LENGTH_BYTES + 4 + part.data.size)
            .put(part.messageId.toByteArray(Charsets.US_ASCII))
            .putInt(part.index)
            .put(part.data)
            .array()

    // The data runs to the end of the frame, so a part can't tell by itself that it was
    // cut short; the receiver's size and hash checks catch that (VoiceNoteAssembler).
    fun decodePart(plaintext: ByteArray): VoiceNotePart? {
        if (plaintext.size <= VOICE_NOTE_ID_LENGTH_BYTES + 4) return null
        val buffer = ByteBuffer.wrap(plaintext)
        val messageId = ByteArray(VOICE_NOTE_ID_LENGTH_BYTES).also { buffer.get(it) }
        val index = buffer.int
        if (index < 0) return null
        val data = ByteArray(buffer.remaining()).also { buffer.get(it) }
        return VoiceNotePart(String(messageId, Charsets.US_ASCII), index, data)
    }
}

object VoiceNoteParts {
    fun partCount(sizeBytes: Long, partBytes: Int = VOICE_NOTE_PART_BYTES): Int =
        ((sizeBytes + partBytes - 1) / partBytes).toInt()

    // Every part is partBytes long except the last, which holds what's left.
    fun split(bytes: ByteArray, partBytes: Int = VOICE_NOTE_PART_BYTES): List<ByteArray> =
        (0 until partCount(bytes.size.toLong(), partBytes)).map { index ->
            val from = index * partBytes
            bytes.copyOfRange(from, minOf(from + partBytes, bytes.size))
        }
}

fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

/**
 * D-116: puts one phone's incoming voice note back together, one note at a time, in
 * memory (320 KB at most, D-115). Pure, so every way a note can go wrong is unit tested;
 * ChatGattServer keeps one per connected phone and does the database and file work.
 */
class VoiceNoteAssembler {

    sealed class Outcome {
        object Started : Outcome()
        object Stored : Outcome()
        // A part with no note in progress, such as the rest of a note this phone already
        // had and so didn't start again. Nothing to undo.
        object Ignored : Outcome()
        @Suppress("ArrayInDataClass")
        data class Complete(val start: VoiceNoteStart, val bytes: ByteArray) : Outcome()
        // The note named here is given up on; its partial bytes are gone.
        data class Dropped(val messageId: String, val reason: String) : Outcome()
    }

    private var current: VoiceNoteStart? = null
    private var received = ByteArrayOutputStream()
    private var nextIndex = 0

    val inProgressMessageId: String? get() = current?.messageId

    // A second start, for the same note or another, begins again from nothing: the sender
    // only starts a note over after the earlier try broke off.
    fun start(start: VoiceNoteStart): Outcome {
        reset()
        val reason = when {
            !VoiceNotes.isVoiceNote(start.mimeType, start.fileName, start.sizeBytes) -> "not a voice note, or over the size limit"
            start.partCount != VoiceNoteParts.partCount(start.sizeBytes) -> "part count doesn't match the size"
            start.contentHash.size != VOICE_NOTE_HASH_LENGTH_BYTES -> "bad hash"
            else -> null
        }
        if (reason != null) return Outcome.Dropped(start.messageId, reason)
        current = start
        received = ByteArrayOutputStream(start.sizeBytes.toInt())
        return Outcome.Started
    }

    fun part(part: VoiceNotePart): Outcome {
        val start = current ?: return Outcome.Ignored
        val reason = when {
            part.messageId != start.messageId -> "a part of another note arrived"
            part.index != nextIndex -> "part ${part.index} arrived when $nextIndex was expected"
            part.data.isEmpty() -> "an empty part"
            received.size() + part.data.size > start.sizeBytes -> "more bytes than announced"
            else -> null
        }
        if (reason != null) return drop(start, reason)
        received.write(part.data)
        nextIndex++
        if (nextIndex < start.partCount) return Outcome.Stored

        val bytes = received.toByteArray()
        return when {
            bytes.size.toLong() != start.sizeBytes -> drop(start, "fewer bytes than announced")
            !sha256(bytes).contentEquals(start.contentHash) -> drop(start, "hash doesn't match")
            else -> {
                reset()
                Outcome.Complete(start, bytes)
            }
        }
    }

    fun reset() {
        current = null
        received = ByteArrayOutputStream()
        nextIndex = 0
    }

    private fun drop(start: VoiceNoteStart, reason: String): Outcome {
        reset()
        return Outcome.Dropped(start.messageId, reason)
    }
}
