package com.beacon.contact

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * D-094: the contact card codec, signed and checked with real P-256 keys made on the JVM.
 * The app signs with IdentityKeyStore (AndroidKeyStore, device only), which uses the same
 * SHA256withECDSA over the same bytes, so only the key's storage differs from here.
 */
class ContactCardTest {

    private fun newKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private fun KeyPair.publicBase64(): String = Base64.getEncoder().encodeToString(public.encoded)

    private fun signerFor(keyPair: KeyPair): (ByteArray) -> ByteArray = { data ->
        Signature.getInstance("SHA256withECDSA").run {
            initSign(keyPair.private)
            update(data)
            sign()
        }
    }

    private val verify: (String, ByteArray, ByteArray) -> Boolean = { publicKey, data, signature ->
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKey)))
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(data)
            verify(signature)
        }
    }

    private val identity = newKeyPair()
    private val encryption = newKeyPair()
    private val card = ContactCard(identity.publicBase64(), "Ama Mensah", encryption.publicBase64())

    private fun link(forCard: ContactCard = card) = ContactCardCodec.encode(forCard, signerFor(identity))

    private fun decode(link: String, own: String? = null) = ContactCardCodec.decode(link, own, verify)

    private fun assertError(expected: ContactCardError, result: ContactCardResult) {
        assertEquals(ContactCardResult.Invalid(expected), result)
    }

    // Swaps one query value for another, keeping everything else (including s) as it was.
    private fun String.withParam(key: String, value: String): String =
        replace(Regex("([?&])$key=[^&]*"), "$1$key=$value")

    @Test
    fun cardSurvivesEncodingAndDecoding() {
        assertEquals(ContactCardResult.Valid(card), decode(link()))
    }

    @Test
    fun linkIsABeaconContactLinkWithNoCharactersNeedingEscape() {
        val link = link()
        assertTrue(link, link.startsWith("beacon://contact?v=1&k="))
        assertTrue(link, link.all { it.isLetterOrDigit() || it in ":/?&=-_+%." })
        // Comfortably inside what a QR code at error correction M holds (about 2,300 bytes).
        assertTrue("link was ${link.length} characters", link.length < 600)
    }

    @Test
    fun namesWithSpacesSymbolsAndEmojiRoundTrip() {
        val fancy = card.copy(displayName = "Kojo & Ama 🛰️ = café?")
        assertEquals(ContactCardResult.Valid(fancy), decode(link(fancy)))
    }

    @Test
    fun changedNameFailsTheSignature() {
        val tampered = link().withParam("n", URLEncoder.encode("Mallory", "UTF-8"))
        assertError(ContactCardError.BAD_SIGNATURE, decode(tampered))
    }

    @Test
    fun swappedEncryptionKeyFailsTheSignature() {
        val attackerKey = Base64.getUrlEncoder().withoutPadding().encodeToString(newKeyPair().public.encoded)
        assertError(ContactCardError.BAD_SIGNATURE, decode(link().withParam("e", attackerKey)))
    }

    @Test
    fun cardSignedBySomeoneElseFailsTheSignature() {
        val forged = ContactCardCodec.encode(card, signerFor(newKeyPair()))
        assertError(ContactCardError.BAD_SIGNATURE, decode(forged))
    }

    @Test
    fun ownCardIsRejected() {
        assertError(ContactCardError.OWN_CARD, decode(link(), own = card.identityPublicKey))
    }

    @Test
    fun ownCardCheckComesAfterTheSignature() {
        // A forged card naming your own key reads as forged, not as "that's you".
        val forged = ContactCardCodec.encode(card, signerFor(newKeyPair()))
        assertError(ContactCardError.BAD_SIGNATURE, decode(forged, own = card.identityPublicKey))
    }

    @Test
    fun otherVersionsAreRejected() {
        assertError(ContactCardError.UNSUPPORTED_VERSION, decode(link().withParam("v", "2")))
        assertError(ContactCardError.UNSUPPORTED_VERSION, decode(link().replace("v=1&", "")))
    }

    @Test
    fun missingFieldsAreMalformed() {
        for (key in listOf("k", "n", "e", "s")) {
            val without = link().replace(Regex("&$key=[^&]*"), "")
            assertError(ContactCardError.MALFORMED, decode(without))
        }
    }

    @Test
    fun repeatedFieldIsMalformed() {
        assertError(ContactCardError.MALFORMED, decode(link() + "&n=Mallory"))
    }

    @Test
    fun badBase64IsMalformed() {
        assertError(ContactCardError.MALFORMED, decode(link().withParam("k", "not*base64")))
        assertError(ContactCardError.MALFORMED, decode(link().withParam("s", "")))
    }

    @Test
    fun emptyOrOversizedNameIsMalformed() {
        val tooLong = "a".repeat(ContactCardCodec.MAX_DISPLAY_NAME_LENGTH + 1)
        assertError(ContactCardError.MALFORMED, decode(link(card.copy(displayName = tooLong))))
        assertError(ContactCardError.MALFORMED, decode(link().withParam("n", "%20%20")))

        val longest = card.copy(displayName = "a".repeat(ContactCardCodec.MAX_DISPLAY_NAME_LENGTH))
        assertEquals(ContactCardResult.Valid(longest), decode(link(longest)))
    }

    @Test
    fun linksThatArentBeaconContactsAreRejected() {
        assertError(ContactCardError.NOT_A_BEACON_LINK, decode("https://example.com/contact?v=1"))
        assertError(ContactCardError.NOT_A_BEACON_LINK, decode("beacon://chat?v=1"))
        assertError(ContactCardError.NOT_A_BEACON_LINK, decode("hello there"))
        assertError(ContactCardError.NOT_A_BEACON_LINK, decode(""))
        assertError(ContactCardError.NOT_A_BEACON_LINK, decode("beacon://contact?v=1&k=%zz with spaces"))
    }

    @Test
    fun surroundingWhitespaceFromAPasteIsIgnored() {
        assertEquals(ContactCardResult.Valid(card), decode("  ${link()}\n"))
    }

    @Test
    fun aThrowingVerifierCountsAsABadSignature() {
        val result = ContactCardCodec.decode(link(), null) { _, _, _ -> throw IllegalStateException("bad key") }
        assertError(ContactCardError.BAD_SIGNATURE, result)
    }

    // D-105: the whole shared message pasted, not just the link.
    @Test
    fun `a link inside a pasted message is found and read`() {
        val message = "Add me on Beacon: copy this message, then in Beacon go to Add contact and tap Paste.\n\n${link()}\n"
        assertEquals(ContactCardResult.Valid(card), decode(message))
    }

    @Test
    fun `text with no Beacon link in it is still not a Beacon link`() {
        assertError(ContactCardError.NOT_A_BEACON_LINK, decode("Add me on Beacon, my link is coming"))
    }

    // D-105: what the chat underlines and makes tappable in a message.
    @Test
    fun `findLinkRange marks just the link inside a message`() {
        val l = link()
        val message = "Here's Kofi: $l thanks"
        val range = ContactCardCodec.findLinkRange(message)
        assertEquals(l, range?.let { message.substring(it) })
        assertEquals(null, ContactCardCodec.findLinkRange("no link here"))
    }
}
