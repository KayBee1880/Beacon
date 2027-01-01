package com.beacon

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.beacon.data.Identity
import com.beacon.ui.AvatarRing
import com.beacon.ui.BeaconCard
import com.beacon.ui.BeaconIcons
import com.beacon.ui.NavigationRow
import com.beacon.ui.RingedAvatar
import com.beacon.ui.TabHeader
import com.beacon.ui.ThemeChoice
import com.beacon.ui.beaconIdOf

// D-088: the You tab. Who this phone is (display name and Beacon ID, D-094), a short plain-language
// explanation of how Beacon carries messages, the theme choice (D-093), and the way into
// Diagnostics, which used to be a button on the Nearby screen.
@Composable
fun ProfileScreen(
    identity: Identity,
    themeChoice: ThemeChoice,
    onThemeChoice: (ThemeChoice) -> Unit,
    backgroundListening: Boolean,
    onBackgroundListening: (Boolean) -> Unit,
    saveToGallery: Boolean,
    onSaveToGallery: (Boolean) -> Unit,
    shareTyping: Boolean,
    onShareTyping: (Boolean) -> Unit,
    onShareContact: () -> Unit,
    // D-121: the Blocked people list.
    onBlocked: () -> Unit,
    onDiagnostics: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .verticalScroll(rememberScrollState())
    ) {
        TabHeader(title = stringResource(R.string.profile_title))

        BeaconCard(modifier = Modifier.padding(horizontal = 16.dp)) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp, horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                RingedAvatar(identity.publicKey, identity.displayName, size = 96.dp, ring = AvatarRing.IN_RANGE)
                Spacer(Modifier.height(14.dp))
                Text(identity.displayName, style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.profile_id_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    beaconIdOf(identity.publicKey),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace)
                )
            }
        }

        Text(
            stringResource(R.string.profile_how_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 8.dp)
        )
        BeaconCard(modifier = Modifier.padding(horizontal = 16.dp)) {
            HowItWorksRow(BeaconIcons.Broadcast, R.string.profile_how_direct_title, R.string.profile_how_direct_body)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 70.dp))
            HowItWorksRow(BeaconIcons.Lock, R.string.profile_how_encrypted_title, R.string.profile_how_encrypted_body)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 70.dp))
            HowItWorksRow(BeaconIcons.Mesh, R.string.profile_how_mesh_title, R.string.profile_how_mesh_body)
        }

        Text(
            stringResource(R.string.profile_settings_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 8.dp)
        )
        BeaconCard(modifier = Modifier.padding(horizontal = 16.dp)) {
            SwitchRow(
                icon = BeaconIcons.Broadcast,
                title = stringResource(R.string.profile_background_switch_title),
                body = stringResource(if (backgroundListening) R.string.profile_background_on_body else R.string.profile_background_off_body),
                checked = backgroundListening,
                onCheckedChange = onBackgroundListening
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 70.dp))
            // D-113: Android 10 and later; before that saving would need the storage permission.
            SwitchRow(
                icon = BeaconIcons.Image,
                title = stringResource(R.string.profile_gallery_switch_title),
                body = stringResource(
                    when {
                        !GallerySaver.isSupported -> R.string.profile_gallery_unsupported_body
                        saveToGallery -> R.string.profile_gallery_on_body
                        else -> R.string.profile_gallery_off_body
                    }
                ),
                checked = saveToGallery && GallerySaver.isSupported,
                onCheckedChange = onSaveToGallery,
                enabled = GallerySaver.isSupported
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 70.dp))
            // D-118: covers recording a voice message as well as typing.
            SwitchRow(
                icon = BeaconIcons.Chats,
                title = stringResource(R.string.profile_typing_switch_title),
                body = stringResource(if (shareTyping) R.string.profile_typing_on_body else R.string.profile_typing_off_body),
                checked = shareTyping,
                onCheckedChange = onShareTyping
            )
        }

        Text(
            stringResource(R.string.profile_appearance_title),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 8.dp)
        )
        BeaconCard(modifier = Modifier.padding(horizontal = 16.dp)) {
            ThemePicker(themeChoice, onThemeChoice)
        }

        Spacer(Modifier.height(16.dp))
        BeaconCard(modifier = Modifier.padding(horizontal = 16.dp)) {
            // D-094: your contact card, as a QR code and a link.
            NavigationRow(
                icon = BeaconIcons.QrCode,
                title = stringResource(R.string.profile_share_title),
                subtitle = stringResource(R.string.profile_share_body),
                onClick = onShareContact
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 70.dp))
            NavigationRow(
                icon = BeaconIcons.Block,
                title = stringResource(R.string.blocked_title),
                subtitle = stringResource(R.string.profile_blocked_body),
                onClick = onBlocked
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 70.dp))
            NavigationRow(
                icon = BeaconIcons.Pulse,
                title = stringResource(R.string.diagnostics_title),
                subtitle = stringResource(R.string.profile_diagnostics_body),
                onClick = onDiagnostics
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

// D-093: three choices side by side, the current one filled violet. A radio group for
// accessibility: each option says whether it's selected.
@Composable
private fun ThemePicker(choice: ThemeChoice, onChoice: (ThemeChoice) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(8.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        ThemeChoice.entries.forEach { option ->
            val selected = option == choice
            val label = stringResource(
                when (option) {
                    ThemeChoice.SYSTEM -> R.string.profile_theme_system
                    ThemeChoice.LIGHT -> R.string.profile_theme_light
                    ThemeChoice.DARK -> R.string.profile_theme_dark
                }
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                    .selectable(selected = selected, role = Role.RadioButton, onClick = { onChoice(option) }),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

// D-112, D-113: a setting that's on or off. The whole row toggles, announced as a
// switch; the text under it says what the current choice means.
@Composable
private fun SwitchRow(
    icon: ImageVector,
    title: String,
    body: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(2.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(12.dp))
        // Null: the row handles the tap, so the switch and the row don't both toggle.
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

@Composable
private fun HowItWorksRow(icon: ImageVector, titleRes: Int, bodyRes: Int) {
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(stringResource(titleRes), style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(2.dp))
            Text(
                stringResource(bodyRes),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
