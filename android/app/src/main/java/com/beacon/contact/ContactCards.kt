package com.beacon.contact

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.beacon.crypto.IdentityKeyStore
import com.beacon.data.Identity
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.io.File

// D-094: ContactCardCodec wired to this phone's real keys. Signing uses the identity's
// Keystore-backed key (IdentityKeyStore.sign), the same key every handshake and envelope
// signature already comes from; verifying uses IdentityKeyStore.verify against the key
// the card itself claims, which is exactly the key a forger can't sign with.
object ContactCards {

    fun linkFor(identity: Identity): String {
        val card = ContactCard(
            identityPublicKey = identity.publicKey,
            // A name longer than a card may carry would make this card unreadable for
            // everyone; trimmed here, the signature covers what's actually sent.
            displayName = identity.displayName.trim().take(ContactCardCodec.MAX_DISPLAY_NAME_LENGTH).trim(),
            encryptionPublicKey = identity.encryptionPublicKey
        )
        return ContactCardCodec.encode(card) { data -> IdentityKeyStore.sign(identity.keystoreAlias, data) }
    }

    fun read(link: String, ownIdentity: Identity?): ContactCardResult =
        ContactCardCodec.decode(link, ownIdentity?.publicKey) { publicKey, data, signature ->
            IdentityKeyStore.verify(publicKey, data, signature)
        }

    // D-097: dark modules on white, whatever the app's theme, since scanners read that
    // best. Medium error correction survives a scuffed screen or a little glare without
    // making the code much denser. Slow enough to keep off the main thread.
    fun qrBitmap(text: String, sizePx: Int, marginModules: Int = 1): Bitmap {
        val hints = mapOf(
            EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
            EncodeHintType.MARGIN to marginModules,
            EncodeHintType.CHARACTER_SET to "UTF-8"
        )
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, sizePx, sizePx, hints)
        val width = matrix.width
        val height = matrix.height
        val pixels = IntArray(width * height) { index ->
            if (matrix[index % width, index / width]) QR_DARK else QR_LIGHT
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    // D-098: the picture Share link sends along with the link, so apps that carry files
    // rather than text (Quick Share, Bluetooth) still deliver the card, and a messaging
    // app shows it with the link as its caption. A wide white border (4 modules, the
    // standard quiet zone) so it still reads when photographed or cropped by the app that
    // carries it. One file, replaced each time, in the cache folder the FileProvider serves.
    fun qrShareFile(context: Context, link: String): File {
        val dir = File(context.cacheDir, SHARED_CONTACT_DIR)
        dir.deleteRecursively()
        dir.mkdirs()
        val file = File(dir, SHARED_CONTACT_FILE)
        val bitmap = qrBitmap(link, SHARE_SIZE_PX, marginModules = 4)
        try {
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    // D-098: the other half: a card that arrived as a picture (saved from a chat, received
    // over Quick Share) can't be scanned with the camera of the phone it's on. This reads
    // the QR code out of the picture instead. Null when the picture can't be opened or has
    // no QR code in it. Downscaled first, since a phone photo can be far bigger than a QR
    // code needs, and two binarizers are tried: the first handles uneven light (a photo of
    // a screen), the second a clean, evenly lit image. Slow, so call it off the main thread.
    fun readQrFromImage(context: Context, uri: Uri): String? {
        val bitmap = loadDownscaled(context, uri) ?: return null
        try {
            val width = bitmap.width
            val height = bitmap.height
            val pixels = IntArray(width * height)
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val source = RGBLuminanceSource(width, height, pixels)
            val hints = mapOf(
                DecodeHintType.TRY_HARDER to true,
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)
            )
            for (binary in listOf(BinaryBitmap(HybridBinarizer(source)), BinaryBitmap(GlobalHistogramBinarizer(source)))) {
                try {
                    return QRCodeReader().decode(binary, hints).text
                } catch (e: ReaderException) {
                    // Not found with this binarizer; try the next.
                }
            }
            return null
        } finally {
            bitmap.recycle()
        }
    }

    private fun loadDownscaled(context: Context, uri: Uri): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sampleSize = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) >= MAX_READ_PX) sampleSize *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    // Must match the cache-path entry in res/xml/attachment_paths.xml.
    private const val SHARED_CONTACT_DIR = "shared_contact"
    private const val SHARED_CONTACT_FILE = "beacon-contact.png"
    private const val SHARE_SIZE_PX = 1024
    private const val MAX_READ_PX = 1600

    private const val QR_DARK = 0xFF0E0E16.toInt()
    private const val QR_LIGHT = 0xFFFFFFFF.toInt()
}
