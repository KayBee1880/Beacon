package com.beacon

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// D-113: only photos and videos go to the gallery; other files stay in the chat.
class GallerySaverTest {

    @Test
    fun `photos and videos count as gallery media`() {
        assertTrue(GallerySaver.isGalleryMedia("image/jpeg"))
        assertTrue(GallerySaver.isGalleryMedia("image/png"))
        assertTrue(GallerySaver.isGalleryMedia("video/mp4"))
    }

    @Test
    fun `other files and a missing type do not`() {
        assertFalse(GallerySaver.isGalleryMedia("application/pdf"))
        assertFalse(GallerySaver.isGalleryMedia("audio/ogg"))
        assertFalse(GallerySaver.isGalleryMedia("text/plain"))
        assertFalse(GallerySaver.isGalleryMedia(null))
    }
}
