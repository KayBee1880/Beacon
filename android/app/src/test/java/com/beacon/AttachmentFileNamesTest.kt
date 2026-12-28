package com.beacon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** D-084: the name a viewer sees for an opened attachment. */
class AttachmentFileNamesTest {

    private val knownTypes = mapOf("image/png" to "png", "image/jpeg" to "jpg")
    private fun name(original: String?, mimeType: String = "image/png") =
        AttachmentFileNames.forViewer(original, mimeType) { knownTypes[it] }

    @Test
    fun `a name that already has an extension is kept`() {
        assertEquals("beach.jpg", name("beach.jpg", "image/jpeg"))
    }

    @Test
    fun `a name without an extension gets one from the mime type`() {
        assertEquals("IMG_2041.png", name("IMG_2041"))
    }

    @Test
    fun `an unknown mime type leaves the name as it is`() {
        assertEquals("notes", name("notes", "application/x-unknown"))
    }

    @Test
    fun `a missing or blank name falls back to attachment`() {
        assertEquals("attachment.png", name(null))
        assertEquals("attachment.png", name("   "))
        assertEquals("attachment.png", name(".."))
    }

    @Test
    fun `path segments from the sender are dropped`() {
        assertEquals("evil.png", name("../../databases/evil.png"))
        assertEquals("evil.png", name("..\\..\\evil.png"))
    }

    @Test
    fun `reserved and control characters are replaced`() {
        val result = name("a:b*c?\"d<e>f|g\u0000.png")
        assertFalse(result.any { it in ":*?\"<>|\u0000" })
        assertTrue(result.endsWith(".png"))
    }

    @Test
    fun `a long name is shortened but keeps its extension`() {
        val result = name("x".repeat(300) + ".jpeg", "image/jpeg")
        assertEquals(100, result.length)
        assertTrue(result.endsWith(".jpeg"))
    }

    @Test
    fun `a name that is only an extension like dotfile counts as having none`() {
        assertEquals("hidden.png", name(".hidden"))
    }
}
