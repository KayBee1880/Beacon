package com.beacon

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.beacon.data.Message
import com.beacon.data.MessageRepository
import com.beacon.diagnostics.BeaconLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * D-113: copies photos and videos into a "Beacon" album in the phone's gallery, the way
 * WhatsApp does. Beacon's own copy stays in its private storage, where the chat shows it;
 * the gallery copy is outside Beacon's encryption, so other apps with gallery access
 * and photo backups can see it, which is why it's a switch.
 *
 * Received ones are saved automatically while the switch is on; any photo or video in a
 * chat can also be saved by hand with a long press. Android 10 and later only: there
 * an app adds to the shared gallery without any permission. Before that it would need
 * the storage permission, for every file on the phone, and isn't offered.
 */
class GallerySaver(
    context: Context,
    private val messageRepository: MessageRepository,
    private val settings: GallerySettings,
    private val scope: CoroutineScope
) {
    private val appContext = context.applicationContext

    fun start() {
        scope.launch {
            messageRepository.attachmentsReceived.collect { message ->
                if (settings.enabled.value && isGalleryMedia(message.attachmentMimeType)) save(message)
            }
        }
    }

    // True once the copy is in the gallery.
    suspend fun save(message: Message): Boolean = withContext(Dispatchers.IO) {
        if (!isSupported) return@withContext false
        val mimeType = message.attachmentMimeType ?: return@withContext false
        if (!isGalleryMedia(mimeType)) return@withContext false
        val file = message.attachmentLocalPath?.let(::File)?.takeIf { it.exists() } ?: return@withContext false
        val isVideo = mimeType.startsWith("video/")

        val collection = if (isVideo) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val values = ContentValues().apply {
            // The sender's name for it, made safe, with an extension gallery apps expect
            // (stored attachments have none, D-084). The gallery adds " (1)" to a repeat.
            put(MediaStore.MediaColumns.DISPLAY_NAME, AttachmentFileNames.forViewer(message.attachmentFileName, mimeType))
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(
                MediaStore.MediaColumns.RELATIVE_PATH,
                (if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/" + ALBUM
            )
            // Sorted in the gallery by when it came, not when it was saved.
            put(MediaStore.MediaColumns.DATE_TAKEN, message.createdAt)
            // Hidden from gallery apps until the copy is complete.
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = appContext.contentResolver
        val uri = try {
            resolver.insert(collection, values)
        } catch (e: Exception) {
            // For example a type the gallery doesn't take, such as an SVG.
            BeaconLog.w(TAG, "The gallery didn't accept a ${mimeType} file", e)
            null
        } ?: return@withContext false

        try {
            val output = resolver.openOutputStream(uri) ?: throw IllegalStateException("No output stream")
            output.use { out -> file.inputStream().use { it.copyTo(out) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            BeaconLog.d(TAG, "Saved a ${if (isVideo) "video" else "photo"} to the $ALBUM album")
            true
        } catch (e: Exception) {
            // Phone storage full, most likely. Leaves no half written entry behind.
            BeaconLog.w(TAG, "Couldn't save to the gallery", e)
            try {
                resolver.delete(uri, null, null)
            } catch (ignored: Exception) {
            }
            false
        }
    }

    companion object {
        private const val TAG = "GallerySaver"
        const val ALBUM = "Beacon"

        val isSupported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

        fun isGalleryMedia(mimeType: String?): Boolean =
            mimeType != null && (mimeType.startsWith("image/") || mimeType.startsWith("video/"))
    }
}
