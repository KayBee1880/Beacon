package com.beacon.ble

import com.beacon.voice.VoiceNotes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.random.Random

// D-116: voice notes travel over the Bluetooth chat link as a start frame and 16 KB parts,
// and the receiver puts them back together and checks them before acking.
class VoiceNoteFramesTest {

    private val id = UUID.randomUUID().toString()

    private fun startFor(bytes: ByteArray, messageId: String = id) = VoiceNoteStart(
        messageId = messageId,
        fileName = "voice-note-20261231-120000.ogg",
        mimeType = "audio/ogg",
        sizeBytes = bytes.size.toLong(),
        contentHash = sha256(bytes),
        partCount = VoiceNoteParts.partCount(bytes.size.toLong())
    )

    private fun partsFor(bytes: ByteArray, messageId: String = id) =
        VoiceNoteParts.split(bytes).mapIndexed { index, data -> VoiceNotePart(messageId, index, data) }

    @Test
    fun `a start frame survives encoding and decoding`() {
        val start = startFor(Random.nextBytes(40_000))

        val decoded = VoiceNoteFramePlaintext.decodeStart(VoiceNoteFramePlaintext.encodeStart(start))!!

        assertEquals(start.messageId, decoded.messageId)
        assertEquals(start.fileName, decoded.fileName)
        assertEquals(start.mimeType, decoded.mimeType)
        assertEquals(start.sizeBytes, decoded.sizeBytes)
        assertArrayEquals(start.contentHash, decoded.contentHash)
        assertEquals(start.partCount, decoded.partCount)
    }

    @Test
    fun `a part frame survives encoding and decoding`() {
        val part = VoiceNotePart(id, 3, Random.nextBytes(VOICE_NOTE_PART_BYTES))

        val decoded = VoiceNoteFramePlaintext.decodePart(VoiceNoteFramePlaintext.encodePart(part))!!

        assertEquals(part.messageId, decoded.messageId)
        assertEquals(3, decoded.index)
        assertArrayEquals(part.data, decoded.data)
    }

    @Test
    fun `a truncated or padded start frame and a part with no data are rejected`() {
        val encoded = VoiceNoteFramePlaintext.encodeStart(startFor(Random.nextBytes(100)))

        assertNull(VoiceNoteFramePlaintext.decodeStart(encoded.copyOf(encoded.size - 1)))
        assertNull(VoiceNoteFramePlaintext.decodeStart(encoded + byteArrayOf(0)))
        assertNull(VoiceNoteFramePlaintext.decodeStart(ByteArray(10)))
        assertNull(VoiceNoteFramePlaintext.decodePart(VoiceNoteFramePlaintext.encodePart(VoiceNotePart(id, 0, ByteArray(0)))))
        assertNull(VoiceNoteFramePlaintext.decodePart(VoiceNoteFramePlaintext.encodePart(VoiceNotePart(id, -1, byteArrayOf(1)))))
    }

    @Test
    fun `splitting gives parts of at most 16 KB that join back to the same bytes`() {
        for (size in listOf(0, 1, VOICE_NOTE_PART_BYTES, VOICE_NOTE_PART_BYTES + 1, VoiceNotes.MAX_BYTES)) {
            val bytes = Random.nextBytes(size)
            val parts = VoiceNoteParts.split(bytes)

            assertEquals("size $size", VoiceNoteParts.partCount(size.toLong()), parts.size)
            assertTrue("size $size", parts.all { it.size in 1..VOICE_NOTE_PART_BYTES })
            assertArrayEquals("size $size", bytes, parts.fold(ByteArray(0)) { joined, part -> joined + part })
        }
    }

    @Test
    fun `parts in order make the whole note`() {
        val bytes = Random.nextBytes(50_000)
        val assembler = VoiceNoteAssembler()

        assertSame(VoiceNoteAssembler.Outcome.Started, assembler.start(startFor(bytes)))
        val outcomes = partsFor(bytes).map { assembler.part(it) }

        assertTrue(outcomes.dropLast(1).all { it === VoiceNoteAssembler.Outcome.Stored })
        val complete = outcomes.last() as VoiceNoteAssembler.Outcome.Complete
        assertArrayEquals(bytes, complete.bytes)
        assertEquals(id, complete.start.messageId)
        assertNull(assembler.inProgressMessageId)
    }

    @Test
    fun `a missing, repeated or out of order part drops the note`() {
        val bytes = Random.nextBytes(50_000)
        val parts = partsFor(bytes)

        for (order in listOf(listOf(0, 2), listOf(0, 0), listOf(1))) {
            val assembler = VoiceNoteAssembler()
            assembler.start(startFor(bytes))
            val last = order.map { assembler.part(parts[it]) }.last()
            assertTrue("order $order", last is VoiceNoteAssembler.Outcome.Dropped)
            assertNull(assembler.inProgressMessageId)
        }
    }

    @Test
    fun `the wrong hash drops the note`() {
        val bytes = Random.nextBytes(20_000)
        val assembler = VoiceNoteAssembler()
        assembler.start(startFor(bytes).copy(contentHash = sha256(byteArrayOf(1))))

        val last = partsFor(bytes).map { assembler.part(it) }.last()

        assertTrue(last is VoiceNoteAssembler.Outcome.Dropped)
    }

    @Test
    fun `more or fewer bytes than announced drop the note`() {
        val bytes = Random.nextBytes(20_000)
        val tooMuch = VoiceNoteAssembler()
        tooMuch.start(startFor(bytes))
        assertTrue(tooMuch.part(VoiceNotePart(id, 0, ByteArray(20_001))) is VoiceNoteAssembler.Outcome.Dropped)

        val tooLittle = VoiceNoteAssembler()
        tooLittle.start(startFor(bytes))
        tooLittle.part(VoiceNotePart(id, 0, bytes.copyOfRange(0, VOICE_NOTE_PART_BYTES)))
        assertTrue(tooLittle.part(VoiceNotePart(id, 1, byteArrayOf(1))) is VoiceNoteAssembler.Outcome.Dropped)
    }

    @Test
    fun `an oversized start, a wrong part count or a file that isn't a voice note is refused`() {
        val bytes = Random.nextBytes(100)
        val assembler = VoiceNoteAssembler()

        assertTrue(assembler.start(startFor(bytes).copy(sizeBytes = VoiceNotes.MAX_BYTES + 1L, partCount = 13)) is VoiceNoteAssembler.Outcome.Dropped)
        assertTrue(assembler.start(startFor(bytes).copy(partCount = 2)) is VoiceNoteAssembler.Outcome.Dropped)
        assertTrue(assembler.start(startFor(bytes).copy(mimeType = "image/jpeg")) is VoiceNoteAssembler.Outcome.Dropped)
        assertTrue(assembler.start(startFor(bytes).copy(fileName = "song.ogg")) is VoiceNoteAssembler.Outcome.Dropped)
        assertNull(assembler.inProgressMessageId)
    }

    @Test
    fun `a second start for the same note starts over`() {
        val bytes = Random.nextBytes(40_000)
        val parts = partsFor(bytes)
        val assembler = VoiceNoteAssembler()
        assembler.start(startFor(bytes))
        assembler.part(parts[0])
        assembler.part(parts[1])

        assembler.start(startFor(bytes))
        val last = parts.map { assembler.part(it) }.last()

        assertArrayEquals(bytes, (last as VoiceNoteAssembler.Outcome.Complete).bytes)
    }

    @Test
    fun `a part from another note drops the one in progress, and parts with none in progress are ignored`() {
        val bytes = Random.nextBytes(40_000)
        val other = UUID.randomUUID().toString()
        val assembler = VoiceNoteAssembler()

        assertSame(VoiceNoteAssembler.Outcome.Ignored, assembler.part(partsFor(bytes)[0]))

        assembler.start(startFor(bytes))
        val dropped = assembler.part(partsFor(bytes, other)[0]) as VoiceNoteAssembler.Outcome.Dropped
        assertEquals(id, dropped.messageId)
    }
}
