package com.beacon.ui

import android.content.Context
import android.text.format.DateFormat
import com.beacon.R
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Base64
import java.util.Date
import java.util.Locale

// D-088: what an avatar shows, since Beacon has no profile photos. Two letters: the first
// letter of each of the first two words ("LG G8" -> "LG"), or the first two letters of a
// one-word name ("Ama" -> "AM"). Letters and digits only, so an emoji or symbol in a name
// never ends up half-drawn as a broken character.
fun initialsFor(displayName: String): String {
    val words = displayName.trim().split(Regex("\\s+")).filter { word -> word.any { it.isLetterOrDigit() } }
    if (words.isEmpty()) return "?"
    val initials = if (words.size >= 2) {
        words.take(2).map { word -> word.first { it.isLetterOrDigit() } }.joinToString("")
    } else {
        words[0].filter { it.isLetterOrDigit() }.take(2)
    }
    return initials.uppercase(Locale.getDefault())
}

// Stable per person: the same peer id always gets the same avatar colors, on every screen
// and every launch, without storing anything.
fun avatarPaletteIndex(peerId: String, paletteSize: Int): Int = Math.floorMod(peerId.hashCode(), paletteSize)

// Chat list time: the time for today, "Yesterday", the weekday within the last week, then
// a short date. Follows the phone's own 12/24 hour setting.
fun formatListTime(context: Context, epochMillis: Long, now: Long = System.currentTimeMillis()): String {
    val zone = ZoneId.systemDefault()
    val date = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when {
        date == today -> formatTime(context, epochMillis)
        date == today.minusDays(1) -> context.getString(R.string.time_yesterday)
        date.isAfter(today.minusDays(7)) -> date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault())
        else -> DateFormat.getDateFormat(context).format(Date(epochMillis))
    }
}

fun formatTime(context: Context, epochMillis: Long): String = DateFormat.getTimeFormat(context).format(Date(epochMillis))

fun localDateOf(epochMillis: Long): LocalDate = Instant.ofEpochMilli(epochMillis).atZone(ZoneId.systemDefault()).toLocalDate()

// The chip between two days in a chat: "Today", "Yesterday", or the full date.
fun formatDayLabel(context: Context, date: LocalDate, today: LocalDate = LocalDate.now()): String = when (date) {
    today -> context.getString(R.string.time_today)
    today.minusDays(1) -> context.getString(R.string.time_yesterday)
    else -> date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
}

// D-094: a person's Beacon ID, what people compare to be sure they've got the right
// contact. A fingerprint of their identity public key (SHA-256, first 80 bits, in
// Crockford Base32, which skips I, L, O and U so it reads aloud cleanly), shown as four
// groups of four. Never the raw key text: every key of this type starts with the same
// standard header, so its first characters were identical for everyone (the ID shown
// before this). Never from the encryption key either: the ID names who you are.
fun beaconIdOf(identityPublicKeyBase64: String): String {
    val keyBytes = try {
        Base64.getDecoder().decode(identityPublicKeyBase64)
    } catch (e: IllegalArgumentException) {
        identityPublicKeyBase64.toByteArray()
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(keyBytes)
    val id = StringBuilder()
    var buffer = 0
    var bitsInBuffer = 0
    var byteIndex = 0
    while (id.length < BEACON_ID_LENGTH) {
        if (bitsInBuffer < 5) {
            buffer = ((buffer shl 8) or (digest[byteIndex++].toInt() and 0xFF)) and 0xFFFF
            bitsInBuffer += 8
        }
        bitsInBuffer -= 5
        id.append(CROCKFORD_BASE32[(buffer shr bitsInBuffer) and 0x1F])
    }
    return id.chunked(4).joinToString(" ")
}

private const val BEACON_ID_LENGTH = 16
private const val CROCKFORD_BASE32 = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
