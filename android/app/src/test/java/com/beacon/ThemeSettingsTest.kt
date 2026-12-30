package com.beacon

import com.beacon.ui.ThemeChoice
import org.junit.Assert.assertEquals
import org.junit.Test

class ThemeSettingsTest {

    @Test
    fun storedNamesReadBack() {
        ThemeChoice.entries.forEach { assertEquals(it, parseThemeChoice(it.name)) }
    }

    @Test
    fun missingOrUnknownValueMeansSystem() {
        assertEquals(ThemeChoice.SYSTEM, parseThemeChoice(null))
        assertEquals(ThemeChoice.SYSTEM, parseThemeChoice(""))
        assertEquals(ThemeChoice.SYSTEM, parseThemeChoice("SEPIA"))
        assertEquals(ThemeChoice.SYSTEM, parseThemeChoice("dark"))
    }
}
