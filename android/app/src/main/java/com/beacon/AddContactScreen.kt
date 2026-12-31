package com.beacon

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.beacon.contact.ContactCard
import com.beacon.contact.ContactCardError
import com.beacon.contact.ContactCardResult
import com.beacon.contact.ContactCards
import com.beacon.data.ConversationRepository
import com.beacon.data.Identity
import com.beacon.data.Peer
import com.beacon.data.PeerRepository
import com.beacon.ui.AvatarRing
import com.beacon.ui.BackHeader
import com.beacon.ui.BeaconCard
import com.beacon.ui.BeaconColors
import com.beacon.ui.BeaconIcons
import com.beacon.ui.RingedAvatar
import com.beacon.ui.beaconIdOf
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// D-094/D-097: add someone from their contact card, by scanning their QR code with the
// built-in scanner or pasting their link. Nothing is saved until the card has checked
// out (ContactCardCodec: a Beacon link, a version this build reads, and a signature by
// the identity it names) and you've confirmed the name and Beacon ID. initialLink is a
// beacon://contact link that opened the app.
@Composable
fun AddContactScreen(
    identity: Identity,
    peerRepository: PeerRepository,
    conversationRepository: ConversationRepository,
    initialLink: String?,
    onBack: () -> Unit,
    onContactAdded: (Peer) -> Unit
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var linkText by remember { mutableStateOf("") }
    var result by remember { mutableStateOf<ContactCardResult?>(null) }
    var existingPeer by remember { mutableStateOf<Peer?>(null) }
    var saving by remember { mutableStateOf(false) }
    var noQrInPicture by remember { mutableStateOf(false) }

    fun check(link: String) {
        noQrInPicture = false
        val read = ContactCards.read(link, identity)
        result = read
        existingPeer = null
        if (read is ContactCardResult.Valid) {
            scope.launch { existingPeer = peerRepository.get(read.card.identityPublicKey) }
        }
    }

    LaunchedEffect(initialLink) {
        if (initialLink != null) {
            linkText = initialLink
            check(initialLink)
        }
    }

    val scanPrompt = stringResource(R.string.add_scan_prompt)
    val scanner = rememberLauncherForActivityResult(ScanContract()) { scan ->
        val contents = scan.contents ?: return@rememberLauncherForActivityResult
        linkText = contents
        check(contents)
    }

    // D-098: a card that arrived as a picture (Share QR picture sends one) can't be scanned by
    // the camera of the phone it's on, so read the QR code out of the picture instead.
    // GetContent rather than the photo picker, so Downloads (where Quick Share and
    // Bluetooth put received files) can be browsed too.
    val picturePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val contents = withContext(Dispatchers.Default) { ContactCards.readQrFromImage(context, uri) }
            if (contents == null) {
                result = null
                noQrInPicture = true
            } else {
                linkText = contents
                check(contents)
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceVariant)) {
        BackHeader(title = stringResource(R.string.add_title), onBack = onBack)
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            val valid = result as? ContactCardResult.Valid
            if (valid != null) {
                ConfirmCard(
                    card = valid.card,
                    alreadyKnown = existingPeer != null,
                    saving = saving,
                    onConfirm = {
                        saving = true
                        scope.launch {
                            val card = valid.card
                            // finally: a failed save mustn't leave the buttons disabled.
                            val peer = try {
                                peerRepository.recordFromContactCard(card.identityPublicKey, card.displayName, card.encryptionPublicKey)
                                conversationRepository.getOrCreate(card.identityPublicKey)
                                peerRepository.get(card.identityPublicKey)
                            } finally {
                                saving = false
                            }
                            if (peer != null) onContactAdded(peer)
                        }
                    },
                    onCancel = {
                        result = null
                        linkText = ""
                    }
                )
            } else {
                WideButton(BeaconIcons.Scan, stringResource(R.string.add_scan_button), primary = true) {
                    scanner.launch(
                        ScanOptions()
                            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            .setPrompt(scanPrompt)
                            .setBeepEnabled(false)
                            .setOrientationLocked(false)
                    )
                }
                Spacer(Modifier.height(10.dp))
                WideButton(BeaconIcons.Image, stringResource(R.string.add_pick_image_button), primary = false) {
                    picturePicker.launch("image/*")
                }

                Spacer(Modifier.height(28.dp))
                Text(
                    stringResource(R.string.add_or_paste),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(start = 4.dp, bottom = 8.dp)
                )
                OutlinedTextField(
                    value = linkText,
                    onValueChange = {
                        linkText = it
                        result = null
                        noQrInPicture = false
                    },
                    label = { Text(stringResource(R.string.add_link_label)) },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth(),
                    trailingIcon = {
                        TextButton(onClick = {
                            val pasted = clipboard.getText()?.text?.trim().orEmpty()
                            if (pasted.isNotEmpty()) {
                                linkText = pasted
                                check(pasted)
                            }
                        }) { Text(stringResource(R.string.add_paste_button)) }
                    }
                )
                val error = (result as? ContactCardResult.Invalid)?.reason
                if (error != null || noQrInPicture) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        if (error != null) errorText(error) else stringResource(R.string.add_error_no_qr),
                        style = MaterialTheme.typography.bodySmall,
                        color = BeaconColors.Danger,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
                    )
                }
                Spacer(Modifier.height(12.dp))
                WideButton(
                    BeaconIcons.Chevron,
                    stringResource(R.string.add_check_button),
                    primary = false,
                    enabled = linkText.isNotBlank()
                ) { check(linkText) }
            }
        }
    }
}

@Composable
private fun ConfirmCard(
    card: ContactCard,
    alreadyKnown: Boolean,
    saving: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit
) {
    BeaconCard {
        Column(
            modifier = Modifier.fillMaxWidth().padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            RingedAvatar(card.identityPublicKey, card.displayName, size = 88.dp, ring = AvatarRing.NONE)
            Spacer(Modifier.height(14.dp))
            Text(
                stringResource(if (alreadyKnown) R.string.add_confirm_title_known else R.string.add_confirm_title, card.displayName),
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.add_confirm_id_label),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                beaconIdOf(card.identityPublicKey),
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
            )
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.add_confirm_body),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(20.dp))
            WideButton(
                BeaconIcons.AddPerson,
                stringResource(if (alreadyKnown) R.string.add_open_chat_button else R.string.add_confirm_button),
                primary = true,
                enabled = !saving,
                onClick = onConfirm
            )
            Spacer(Modifier.height(6.dp))
            Row {
                TextButton(onClick = onCancel, enabled = !saving) { Text(stringResource(R.string.add_cancel_button)) }
            }
        }
    }
}

@Composable
private fun errorText(error: ContactCardError): String = stringResource(
    when (error) {
        ContactCardError.NOT_A_BEACON_LINK -> R.string.add_error_not_beacon
        ContactCardError.UNSUPPORTED_VERSION -> R.string.add_error_version
        ContactCardError.MALFORMED -> R.string.add_error_malformed
        ContactCardError.BAD_SIGNATURE -> R.string.add_error_signature
        ContactCardError.OWN_CARD -> R.string.add_error_own
    }
)
