package com.beacon.voice

import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.beacon.diagnostics.BeaconLog
import java.util.concurrent.ConcurrentHashMap

/**
 * D-115: plays voice notes in one open chat, one at a time: starting a note stops the
 * one before it. The chat screen releases it when the chat closes, which stops playback.
 * Its state is Compose state, read by every voice note bubble in the chat.
 *
 * Used from the main thread only.
 */
class VoiceNotePlayer {

    private var player: MediaPlayer? = null

    // The note loaded right now, playing or paused; null when none is.
    var activeMessageId by mutableStateOf<String?>(null)
        private set
    var isPlaying by mutableStateOf(false)
        private set

    fun positionMs(): Int = player?.currentPosition ?: 0

    // Tapping a bubble: pause the note that's playing, carry on with a paused one, or
    // start this one from the beginning.
    fun toggle(messageId: String, path: String) {
        val current = player
        if (current != null && activeMessageId == messageId) {
            if (current.isPlaying) current.pause() else current.start()
            isPlaying = current.isPlaying
            return
        }
        stop()
        val next = MediaPlayer()
        try {
            next.setDataSource(path)
            next.setOnCompletionListener { stop() }
            next.prepare()
            next.start()
        } catch (e: Exception) {
            BeaconLog.w(TAG, "Couldn't play a voice note", e)
            next.release()
            return
        }
        player = next
        activeMessageId = messageId
        isPlaying = true
    }

    fun stop() {
        player?.let {
            try {
                it.stop()
            } catch (e: IllegalStateException) {
                // Already stopped.
            }
            it.release()
        }
        player = null
        activeMessageId = null
        isPlaying = false
    }

    fun release() = stop()

    companion object {
        private const val TAG = "VoiceNotePlayer"

        // A note's length never changes, so it's read from its file once per run of the
        // app. Not stored in the database (D-115).
        private val durations = ConcurrentHashMap<String, Long>()

        // Blocking file read; call it off the main thread. Null if the file can't be read.
        fun durationMs(path: String): Long? {
            durations[path]?.let { return it }
            val measured = durationFromMetadata(path) ?: durationFromPlayer(path)
            if (measured != null && measured > 0) durations[path] = measured
            return measured
        }

        private fun durationFromMetadata(path: String): Long? {
            val retriever = MediaMetadataRetriever()
            return try {
                retriever.setDataSource(path)
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
            } catch (e: Exception) {
                null
            } finally {
                try {
                    retriever.release()
                } catch (e: Exception) {
                    // Nothing more to free.
                }
            }
        }

        // Some Ogg files carry no duration that MediaMetadataRetriever can read.
        private fun durationFromPlayer(path: String): Long? {
            val probe = MediaPlayer()
            return try {
                probe.setDataSource(path)
                probe.prepare()
                probe.duration.toLong().takeIf { it > 0 }
            } catch (e: Exception) {
                null
            } finally {
                probe.release()
            }
        }
    }
}
