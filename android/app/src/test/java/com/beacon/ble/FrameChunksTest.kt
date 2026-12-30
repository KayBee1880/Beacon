package com.beacon.ble

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * D-100: frames now cross a BLE link in pieces. These check that every size of frame comes
 * back byte for byte, that no piece is bigger than the link allows, and that a lost piece
 * costs only its own frame, never the next one.
 */
class FrameChunksTest {

    private fun frameOf(size: Int, seed: Int = size): ByteArray = Random(seed).nextBytes(size)

    private fun reassembleAll(chunks: List<ByteArray>, reassembler: FrameReassembler = FrameReassembler()): List<ByteArray> =
        chunks.mapNotNull { reassembler.accept(it) }

    @Test
    fun `a relay envelope sized frame survives a round trip at the MTU the phones negotiate`() {
        val maxValueBytes = FrameChunks.maxValueBytesForMtu(517)
        val frame = frameOf(822)

        val chunks = FrameChunks.split(frame, maxValueBytes)

        assertEquals(2, chunks.size)
        assertTrue(chunks.all { it.size <= maxValueBytes })
        val frames = reassembleAll(chunks)
        assertEquals(1, frames.size)
        assertArrayEquals(frame, frames.single())
    }

    @Test
    fun `frames of every size around the piece boundary come back unchanged`() {
        val maxValueBytes = 20
        val reassembler = FrameReassembler()
        for (size in 0..100) {
            val frame = frameOf(size)
            val chunks = FrameChunks.split(frame, maxValueBytes)
            assertTrue("size $size", chunks.all { it.size <= maxValueBytes })
            val frames = reassembleAll(chunks, reassembler)
            assertEquals("size $size", 1, frames.size)
            assertArrayEquals("size $size", frame, frames.single())
        }
    }

    @Test
    fun `a frame that fits in one value is a single piece marked first and last`() {
        val frame = frameOf(100)

        val chunks = FrameChunks.split(frame, 512)

        assertEquals(1, chunks.size)
        assertEquals(CHUNK_FLAG_FIRST or CHUNK_FLAG_LAST, chunks.single()[0].toInt())
        assertEquals(101, chunks.single().size)
    }

    @Test
    fun `back to back frames on one link stay separate`() {
        val first = frameOf(300, seed = 1)
        val second = frameOf(45, seed = 2)
        val chunks = FrameChunks.split(first, 64) + FrameChunks.split(second, 64)

        val frames = reassembleAll(chunks)

        assertEquals(2, frames.size)
        assertArrayEquals(first, frames[0])
        assertArrayEquals(second, frames[1])
    }

    @Test
    fun `a frame missing its last piece is dropped and the next frame still arrives whole`() {
        val broken = FrameChunks.split(frameOf(300, seed = 1), 64).dropLast(1)
        val next = frameOf(200, seed = 2)

        val frames = reassembleAll(broken + FrameChunks.split(next, 64))

        assertEquals(1, frames.size)
        assertArrayEquals(next, frames.single())
    }

    @Test
    fun `pieces that arrive without their first piece are ignored`() {
        val orphans = FrameChunks.split(frameOf(300), 64).drop(1)

        assertTrue(reassembleAll(orphans).isEmpty())
    }

    @Test
    fun `a frame larger than the reassembler allows is dropped, and the link keeps working`() {
        val reassembler = FrameReassembler(maxFrameBytes = 100)
        val tooBig = FrameChunks.split(frameOf(150), 32)
        val fine = frameOf(80)

        val frames = reassembleAll(tooBig + FrameChunks.split(fine, 32), reassembler)

        assertEquals(1, frames.size)
        assertArrayEquals(fine, frames.single())
    }

    @Test
    fun `an empty value is ignored`() {
        assertNull(FrameReassembler().accept(ByteArray(0)))
    }

    @Test
    fun `value size follows the MTU but never passes the attribute limit or drops below the default`() {
        assertEquals(20, FrameChunks.maxValueBytesForMtu(23))
        assertEquals(244, FrameChunks.maxValueBytesForMtu(247))
        assertEquals(512, FrameChunks.maxValueBytesForMtu(517))
        assertEquals(20, FrameChunks.maxValueBytesForMtu(0))
    }

    @Test
    fun `isFirst reads the header`() {
        val chunks = FrameChunks.split(frameOf(100), 32)

        assertTrue(FrameChunks.isFirst(chunks.first()))
        assertTrue(chunks.drop(1).none { FrameChunks.isFirst(it) })
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a value size with no room for data is refused`() {
        FrameChunks.split(frameOf(10), 1)
    }
}
