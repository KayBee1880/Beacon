package com.beacon

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.beacon.contact.ContactCards
import com.beacon.data.Identity
import com.beacon.ui.BackHeader
import com.beacon.ui.BeaconCard
import com.beacon.ui.BeaconIcons
import com.beacon.ui.beaconIdOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val QR_SIZE_PX = 720

// D-094/D-097: this phone's contact card, as a QR code to scan in person and as a link to
// send any other way. Either one lets someone message you through the mesh from anywhere.
// Both carry public keys only, so showing or sending them gives nobody a way to read
// anything; the card's signature stops anyone changing it on the way.
@Composable
fun ShareContactScreen(identity: Identity, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val link = remember(identity) { ContactCards.linkFor(identity) }
    val qr by produceState<ImageBitmap?>(initialValue = null, link) {
        value = withContext(Dispatchers.Default) { ContactCards.qrBitmap(link, QR_SIZE_PX).asImageBitmap() }
    }
    val shareText = stringResource(R.string.share_text, link)
    val pictureText = stringResource(R.string.share_picture_text)
    val linkChooserTitle = stringResource(R.string.share_link_button)
    val pictureChooserTitle = stringResource(R.string.share_picture_button)

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant)) {
        BackHeader(title = stringResource(R.string.share_title), onBack = onBack)
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            BeaconCard {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // White behind the code in both themes: scanners read dark on light.
                    Box(
                        modifier = Modifier
                            .size(248.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color.White)
                            .padding(12.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        val bitmap = qr
                        if (bitmap != null) {
                            Image(
                                bitmap,
                                contentDescription = stringResource(R.string.share_qr_description),
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    Text(identity.displayName, style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.profile_id_label),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        beaconIdOf(identity.publicKey),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(
                stringResource(R.string.share_explainer),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 12.dp)
            )
            Spacer(Modifier.height(20.dp))
            WideButton(BeaconIcons.Share, stringResource(R.string.share_link_button), primary = true) {
                shareLinkAsText(context, shareText, linkChooserTitle)
            }
            Spacer(Modifier.height(10.dp))
            WideButton(BeaconIcons.QrCode, stringResource(R.string.share_picture_button), primary = false) {
                scope.launch { shareQrPicture(context, link, pictureText, pictureChooserTitle) }
            }
            Spacer(Modifier.height(10.dp))
            WideButton(BeaconIcons.Copy, stringResource(R.string.share_copy_button), primary = false) {
                copyToClipboard(context, link)
            }
        }
    }
}

// D-105: the link as plain text only. D-098 sent the picture with the link as its caption,
// but many apps (Quick Share, Bluetooth, often Messages) deliver only the picture, so the
// other phone got nothing to copy. Plain text arrives in every messaging app and can be
// copied; Add contact finds the link inside the whole message when it's pasted.
private fun shareLinkAsText(context: Context, shareText: String, chooserTitle: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText)
    context.startActivity(Intent.createChooser(send, chooserTitle))
}

// D-105: the QR code as a picture, for apps that carry files rather than text. Add contact
// reads it on the other phone (Choose a QR picture, D-098). The caption says what to do
// with it, where the app keeps captions; the picture works without it.
private suspend fun shareQrPicture(context: Context, link: String, pictureText: String, chooserTitle: String) {
    val picture = try {
        withContext(Dispatchers.IO) { ContactCards.qrShareFile(context, link) }
    } catch (e: Exception) {
        Toast.makeText(context, R.string.share_picture_failed, Toast.LENGTH_SHORT).show()
        return
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", picture)
    val send = Intent(Intent.ACTION_SEND)
        .setType("image/png")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_TEXT, pictureText)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    // The chooser and its preview need the grant too; it travels with the ClipData.
    send.clipData = ClipData.newRawUri(chooserTitle, uri)
    context.startActivity(Intent.createChooser(send, chooserTitle))
}

private fun copyToClipboard(context: Context, link: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.share_title), link))
    // Android 13 and later show their own copy confirmation; a toast would repeat it.
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        Toast.makeText(context, R.string.share_copied, Toast.LENGTH_SHORT).show()
    }
}

// A full-width rounded button with an icon, filled for the main action, outlined otherwise.
@Composable
internal fun WideButton(icon: ImageVector, label: String, primary: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val content: @Composable () -> Unit = {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
    val modifier = Modifier.fillMaxWidth().height(52.dp)
    val shape = RoundedCornerShape(26.dp)
    if (primary) {
        Button(onClick = onClick, enabled = enabled, shape = shape, modifier = modifier) { content() }
    } else {
        OutlinedButton(onClick = onClick, enabled = enabled, shape = shape, modifier = modifier) { content() }
    }
}
