package com.beacon.ble

import java.io.ByteArrayOutputStream

// D-100: the chunk header's two flags. A frame that fits in one value is a single chunk
// carrying both.
internal const val CHUNK_FLAG_FIRST: Int = 0x01
internal const val CHUNK_FLAG_LAST: Int = 0x02

// D-100: an attribute value can never be longer than 512 bytes (the ATT limit), whatever
// MTU was negotiated, and a write or notification can't be longer than MTU - 3.
private const val MAX_ATTRIBUTE_VALUE_BYTES = 512
private const val ATT_HEADER_BYTES = 3
// The value size to assume before any MTU is known: the default MTU of 23, minus 3.
const val DEFAULT_MAX_VALUE_BYTES = 20

/**
 * D-100: splits one ChatFrame's bytes into pieces small enough for a single GATT write or
 * notification, and puts them back together on the other side. Before this every frame
 * had to fit in one value, which a relay envelope (about 820 bytes once encrypted) never
 * does, so mesh messages could never cross a link.
 *
 * Each piece is one header byte (FIRST and/or LAST) followed by part of the frame. The
 * FIRST flag lets a receiver throw away a frame left half finished when a piece was lost,
 * instead of gluing the next frame onto it.
 */
object FrameChunks {

    // The largest value one write or notification can carry over a link with this MTU.
    fun maxValueBytesForMtu(mtu: Int): Int =
        (mtu - ATT_HEADER_BYTES).coerceIn(DEFAULT_MAX_VALUE_BYTES, MAX_ATTRIBUTE_VALUE_BYTES)

    fun split(frame: ByteArray, maxValueBytes: Int): List<ByteArray> {
        require(maxValueBytes >= 2) { "maxValueBytes must leave room for the header and one byte" }
        val dataPerChunk = maxValueBytes - 1
        if (frame.isEmpty()) return listOf(byteArrayOf((CHUNK_FLAG_FIRST or CHUNK_FLAG_LAST).toByte()))
        val chunks = ArrayList<ByteArray>((frame.size + dataPerChunk - 1) / dataPerChunk)
        var start = 0
        while (start < frame.size) {
            val end = minOf(start + dataPerChunk, frame.size)
            var flags = 0
            if (start == 0) flags = flags or CHUNK_FLAG_FIRST
            if (end == frame.size) flags = flags or CHUNK_FLAG_LAST
            val chunk = ByteArray(1 + end - start)
            chunk[0] = flags.toByte()
            frame.copyInto(chunk, destinationOffset = 1, startIndex = start, endIndex = end)
            chunks.add(chunk)
            start = end
        }
        return chunks
    }

    fun isFirst(chunk: ByteArray): Boolean = chunk.isNotEmpty() && (chunk[0].toInt() and CHUNK_FLAG_FIRST) != 0
}

/**
 * D-100: one per link direction (a ChatConnection's incoming notifications, or one
 * connected device's writes on the GATT server). Not thread safe: each link's values
 * arrive on one callback at a time.
 */
class FrameReassembler(private val maxFrameBytes: Int = MAX_FRAME_BYTES) {
    private val buffer = ByteArrayOutputStream()
    private var inFrame = false

    // The whole frame once its LAST piece arrives, otherwise null. A piece that doesn't
    // fit (no FIRST seen, or the frame grows past maxFrameBytes) is dropped along with
    // whatever was gathered so far for that frame.
    fun accept(chunk: ByteArray): ByteArray? {
        if (chunk.isEmpty()) return null
        val flags = chunk[0].toInt()
        if ((flags and CHUNK_FLAG_FIRST) != 0) {
            buffer.reset()
            inFrame = true
        }
        if (!inFrame) return null
        if (buffer.size() + chunk.size - 1 > maxFrameBytes) {
            reset()
            return null
        }
        buffer.write(chunk, 1, chunk.size - 1)
        if ((flags and CHUNK_FLAG_LAST) == 0) return null
        val frame = buffer.toByteArray()
        reset()
        return frame
    }

    fun reset() {
        buffer.reset()
        inFrame = false
    }

    companion object {
        // Far above any frame Beacon sends today (a relay envelope is under 1 KiB plus a
        // message of a few hundred bytes), low enough that a broken or hostile peer can't
        // make this phone hold much memory.
        const val MAX_FRAME_BYTES = 64 * 1024
    }
}
