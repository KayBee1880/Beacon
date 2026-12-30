package com.beacon.contact

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Base64

// D-094: what a Beacon contact card carries, by QR code or link. Public keys only: the
// identity (signing) public key, which is also this person's Peer.id and the source of
// their Beacon ID, and the encryption public key, which is what lets anyone lock a
// message to them for the mesh (docs/07 §2). Private keys never leave the phone. Keys
// are held here in the same standard Base64 the rest of the app stores them in.
data class ContactCard(
    val identityPublicKey: String,
    val displayName: String,
    val encryptionPublicKey: String
)

sealed interface ContactCardResult {
    data class Valid(val card: ContactCard) : ContactCardResult
    data class Invalid(val reason: ContactCardError) : ContactCardResult
}

enum class ContactCardError {
    NOT_A_BEACON_LINK,
    UNSUPPORTED_VERSION,
    MALFORMED,
    BAD_SIGNATURE,
    OWN_CARD
}

// D-094: the link is the card. beacon://contact?v=1&k=…&n=…&e=…&s=…, where k and e are
// the two public keys and s the card signature, all URL-safe Base64, and n the
// URL-encoded display name. The signature is made with the identity key over
// signedBytes(): it binds the name and the encryption key to that identity in one check,
// so someone passing the link along can't swap in their own key or a different name
// without it failing. Pure Kotlin with signing passed in, so it's unit tested on the JVM.
object ContactCardCodec {
    const val SCHEME = "beacon"
    const val HOST = "contact"
    const val VERSION = 1

    // Longer than any name the setup screen produces today; a card claiming more is junk.
    const val MAX_DISPLAY_NAME_LENGTH = 64

    private const val SIGNATURE_DOMAIN = "beacon-contact-v1"

    fun signedBytes(card: ContactCard): ByteArray =
        listOf(SIGNATURE_DOMAIN, card.identityPublicKey, card.displayName, card.encryptionPublicKey)
            .joinToString("\n")
            .toByteArray(StandardCharsets.UTF_8)

    fun encode(card: ContactCard, sign: (ByteArray) -> ByteArray): String {
        val signature = sign(signedBytes(card))
        return buildString {
            append("$SCHEME://$HOST?v=$VERSION")
            append("&k=").append(toUrlSafe(card.identityPublicKey))
            append("&n=").append(URLEncoder.encode(card.displayName, "UTF-8"))
            append("&e=").append(toUrlSafe(card.encryptionPublicKey))
            append("&s=").append(Base64.getUrlEncoder().withoutPadding().encodeToString(signature))
        }
    }

    // verify(identityPublicKey, data, signature) is IdentityKeyStore.verify in the app.
    // D-105: people copy the whole message the link came in ("Add me on Beacon: … link"),
    // since a beacon:// link isn't tappable in most messaging apps and selecting just the
    // link is fiddly. The link runs from beacon://contact to the next space or line break;
    // with no such link in the text, the text itself is tried, and fails as before.
    fun extractLink(text: String): String {
        val range = findLinkRange(text) ?: return text.trim()
        return text.substring(range)
    }

    // D-105: where a contact link sits in a piece of text, or null if there isn't one. The
    // chat uses it to make a link in a message tappable.
    fun findLinkRange(text: String): IntRange? {
        val start = text.indexOf("$SCHEME://$HOST", ignoreCase = true)
        if (start < 0) return null
        var end = start
        while (end < text.length && !text[end].isWhitespace()) end++
        return start until end
    }

    fun decode(
        link: String,
        ownIdentityPublicKey: String?,
        verify: (String, ByteArray, ByteArray) -> Boolean
    ): ContactCardResult {
        val uri = try {
            URI(extractLink(link))
        } catch (e: Exception) {
            return ContactCardResult.Invalid(ContactCardError.NOT_A_BEACON_LINK)
        }
        if (!SCHEME.equals(uri.scheme, ignoreCase = true) || !HOST.equals(uri.host, ignoreCase = true)) {
            return ContactCardResult.Invalid(ContactCardError.NOT_A_BEACON_LINK)
        }
        val params = parseQuery(uri.rawQuery ?: return ContactCardResult.Invalid(ContactCardError.MALFORMED))
            ?: return ContactCardResult.Invalid(ContactCardError.MALFORMED)
        if (params["v"] != VERSION.toString()) return ContactCardResult.Invalid(ContactCardError.UNSUPPORTED_VERSION)

        val card = try {
            ContactCard(
                identityPublicKey = fromUrlSafe(params["k"] ?: return invalid()),
                displayName = URLDecoder.decode(params["n"] ?: return invalid(), "UTF-8").trim(),
                encryptionPublicKey = fromUrlSafe(params["e"] ?: return invalid())
            )
        } catch (e: IllegalArgumentException) {
            return invalid()
        }
        val signature = try {
            Base64.getUrlDecoder().decode(params["s"] ?: return invalid())
        } catch (e: IllegalArgumentException) {
            return invalid()
        }
        if (signature.isEmpty()) return invalid()
        if (card.displayName.isEmpty() || card.displayName.length > MAX_DISPLAY_NAME_LENGTH) return invalid()

        val verified = try {
            verify(card.identityPublicKey, signedBytes(card), signature)
        } catch (e: Exception) {
            false
        }
        if (!verified) return ContactCardResult.Invalid(ContactCardError.BAD_SIGNATURE)
        if (card.identityPublicKey == ownIdentityPublicKey) return ContactCardResult.Invalid(ContactCardError.OWN_CARD)
        return ContactCardResult.Valid(card)
    }

    private fun invalid() = ContactCardResult.Invalid(ContactCardError.MALFORMED)

    // Each key once; a repeated key is treated as malformed rather than guessing which wins.
    private fun parseQuery(rawQuery: String): Map<String, String>? {
        val params = mutableMapOf<String, String>()
        for (pair in rawQuery.split("&")) {
            if (pair.isEmpty()) continue
            val separator = pair.indexOf('=')
            if (separator <= 0) return null
            val key = pair.substring(0, separator)
            if (params.containsKey(key)) return null
            params[key] = pair.substring(separator + 1)
        }
        return params
    }

    // Stored keys are standard Base64; links use the URL-safe alphabet without padding,
    // so a key never needs percent-encoding and the QR code stays small.
    private fun toUrlSafe(standardBase64: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(Base64.getDecoder().decode(standardBase64))

    private fun fromUrlSafe(urlSafe: String): String {
        val bytes = Base64.getUrlDecoder().decode(urlSafe)
        require(bytes.isNotEmpty())
        return Base64.getEncoder().encodeToString(bytes)
    }
}
