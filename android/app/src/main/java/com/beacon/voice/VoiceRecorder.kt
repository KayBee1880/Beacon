package com.beacon.voice

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import com.beacon.diagnostics.BeaconLog
import java.io.File

/**
 * D-115: records one voice note at a time from the microphone, straight into the file it
 * will be sent from. Opus in an Ogg file on Android 10 and later (built for speech at low
 * rates), AAC in an MP4 file before that. MediaPlayer plays both on every supported
 * version, so a note from either kind of phone plays on the other.
 *
 * Used from the main thread only, by the chat screen.
 */
class VoiceRecorder(private val context: Context) {

    private var recorder: MediaRecorder? = null
    private var output: File? = null
    private var startedAt = 0L

    val mimeType: String
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) VoiceNotes.MIME_OGG else VoiceNotes.MIME_MP4

    val isRecording: Boolean get() = recorder != null

    fun elapsedMs(): Long = if (recorder == null) 0L else SystemClock.elapsedRealtime() - startedAt

    // False when the microphone couldn't be opened (taken by a call, or refused).
    // onLimitReached runs if the recorder stops itself at its size or time cap, a
    // backstop behind the chat screen's own 60 second timer.
    fun start(file: File, onLimitReached: () -> Unit): Boolean {
        cancel()
        file.parentFile?.mkdirs()
        val newRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(context)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }
        return try {
            newRecorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    setOutputFormat(MediaRecorder.OutputFormat.OGG)
                    setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
                    setAudioEncodingBitRate(OPUS_BIT_RATE)
                } else {
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioEncodingBitRate(AAC_BIT_RATE)
                }
                setAudioChannels(1)
                setAudioSamplingRate(SAMPLE_RATE)
                setMaxDuration((VoiceNotes.MAX_DURATION_MS + LIMIT_MARGIN_MS).toInt())
                setMaxFileSize(VoiceNotes.MAX_BYTES.toLong() - SIZE_MARGIN_BYTES)
                setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED ||
                        what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED
                    ) onLimitReached()
                }
                setOutputFile(file.absolutePath)
                prepare()
                start()
            }
            recorder = newRecorder
            output = file
            startedAt = SystemClock.elapsedRealtime()
            true
        } catch (e: Exception) {
            BeaconLog.w(TAG, "Couldn't start recording a voice note", e)
            newRecorder.release()
            file.delete()
            false
        }
    }

    // How long the note is, in ms, with the file finished and ready to send; null when
    // there's nothing usable (MediaRecorder.stop throws when almost nothing was recorded),
    // in which case the file is gone.
    fun finish(): Long? {
        val active = recorder ?: return null
        val file = output
        val durationMs = elapsedMs()
        recorder = null
        output = null
        val stopped = try {
            active.stop()
            true
        } catch (e: RuntimeException) {
            false
        } finally {
            active.release()
        }
        if (!stopped || file == null || !file.isFile || file.length() == 0L) {
            file?.delete()
            return null
        }
        return durationMs
    }

    fun cancel() {
        val active = recorder ?: return
        val file = output
        recorder = null
        output = null
        try {
            active.stop()
        } catch (e: RuntimeException) {
            // Nothing recorded yet; the file is deleted either way.
        } finally {
            active.release()
        }
        file?.delete()
    }

    private companion object {
        const val TAG = "VoiceRecorder"
        const val SAMPLE_RATE = 16_000
        const val OPUS_BIT_RATE = 16_000
        const val AAC_BIT_RATE = 24_000
        // The chat screen stops the note at 60 s itself; the recorder's own caps sit just
        // past that and just under the receiver's 320 KB, in case it doesn't.
        const val LIMIT_MARGIN_MS = 500L
        const val SIZE_MARGIN_BYTES = 8 * 1024
    }
}
