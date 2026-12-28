package com.beacon

import android.webkit.MimeTypeMap

/**
 * D-084: the file name a viewer app sees when an attachment is opened. Attachments are
 * stored by message id with no extension (docs/08 §9); some viewers (the LG G8's) refuse a
 * file without one. The name comes from the sender, so it's treated as untrusted: reduced
 * to a single plain file name, never a path.
 */
object AttachmentFileNames {

    private const val FALLBACK_NAME = "attachment"
    private const val MAX_LENGTH = 100
    private val RESERVED = Regex("[\\\\/:*?\"<>|\\p{Cntrl}]")

    fun forViewer(
        originalName: String?,
        mimeType: String,
        extensionForMimeType: (String) -> String? = { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
    ): String {
        // Last path segment only, so "../../x" or "a/b.png" can't point outside the folder.
        val lastSegment = originalName.orEmpty().substringAfterLast('/').substringAfterLast('\\')
        var name = lastSegment.replace(RESERVED, "_").trim().trim('.')
        if (name.isEmpty()) name = FALLBACK_NAME

        if (!hasExtension(name)) {
            val extension = extensionForMimeType(mimeType)
            if (!extension.isNullOrBlank()) name = "$name.$extension"
        }
        return shorten(name)
    }

    private fun hasExtension(name: String): Boolean {
        val dot = name.lastIndexOf('.')
        return dot > 0 && dot < name.length - 1
    }

    // Keeps the extension when cutting a long name down, since that's the part viewers need.
    private fun shorten(name: String): String {
        if (name.length <= MAX_LENGTH) return name
        val dot = name.lastIndexOf('.')
        val extension = if (dot > 0 && name.length - dot <= 10) name.substring(dot) else ""
        return name.take(MAX_LENGTH - extension.length) + extension
    }
}
