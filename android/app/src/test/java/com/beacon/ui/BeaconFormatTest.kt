package com.beacon.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BeaconFormatTest {

    @Test
    fun twoWordNameUsesFirstLetterOfEach() {
        assertEquals("LG", initialsFor("LG G8"))
        assertEquals("AM", initialsFor("ama mensah"))
    }

    @Test
    fun oneWordNameUsesItsFirstTwoLetters() {
        assertEquals("AM", initialsFor("Ama"))
        assertEquals("K", initialsFor("K"))
    }

    @Test
    fun extraSpacesAreIgnored() {
        assertEquals("KO", initialsFor("  Kojo   Owusu  "))
    }

    @Test
    fun wordsWithoutLettersAreSkipped() {
        assertEquals("BO", initialsFor("😀 Bob"))
        assertEquals("BS", initialsFor("Bob - Smith"))
    }

    @Test
    fun nameWithNothingDrawableFallsBackToQuestionMark() {
        assertEquals("?", initialsFor(""))
        assertEquals("?", initialsFor("   "))
        assertEquals("?", initialsFor("😀"))
    }

    @Test
    fun paletteIndexIsStableAndInRange() {
        val ids = listOf("a", "peer-key-1", "peer-key-2", "", "x".repeat(200))
        ids.forEach { id ->
            val index = avatarPaletteIndex(id, 6)
            assertTrue(index in 0 until 6)
            assertEquals(index, avatarPaletteIndex(id, 6))
        }
    }

    @Test
    fun paletteIndexHandlesNegativeHashCodes() {
        // "polygenelubricants".hashCode() is Int.MIN_VALUE, where abs() would stay negative.
        assertEquals(Int.MIN_VALUE, "polygenelubricants".hashCode())
        assertTrue(avatarPaletteIndex("polygenelubricants", 6) in 0 until 6)
    }

    // D-094: the Beacon ID is a fingerprint of the whole identity key.
    @Test
    fun beaconIdMatchesAKnownFingerprint() {
        // SHA-256 of "beacon-test-key", first 80 bits in Crockford Base32, worked out separately.
        assertEquals("4EJ1 V2ED JKEK WDRH", beaconIdOf("YmVhY29uLXRlc3Qta2V5"))
    }

    @Test
    fun beaconIdIsFourGroupsOfCrockfordCharacters() {
        val id = beaconIdOf(java.util.Base64.getEncoder().encodeToString(ByteArray(91) { it.toByte() }))
        assertTrue(id, Regex("[0-9A-HJKMNP-TV-Z]{4}( [0-9A-HJKMNP-TV-Z]{4}){3}").matches(id))
    }

    @Test
    fun keysSharingAHeaderStillGetDifferentIds() {
        // Every P-256 key starts with the same 26-byte header; that's what made the old
        // ID (the first 16 characters of the key) the same for everyone.
        val header = ByteArray(26) { 0x30 }
        val first = java.util.Base64.getEncoder().encodeToString(header + ByteArray(65) { 1 })
        val second = java.util.Base64.getEncoder().encodeToString(header + ByteArray(65) { 2 })
        assertTrue(first.take(16) == second.take(16))
        assertTrue(beaconIdOf(first) != beaconIdOf(second))
        assertEquals(beaconIdOf(first), beaconIdOf(first))
    }
}
