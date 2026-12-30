package com.beacon.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beacon.R

// Initials on a soft color picked from the peer id (avatarPaletteIndex), so one person
// looks the same everywhere. Decorative: the name is always shown next to it as text.
@Composable
fun Avatar(peerId: String, displayName: String, size: Dp, modifier: Modifier = Modifier) {
    val avatars = LocalBeaconPalette.current.avatars
    val palette = avatars[avatarPaletteIndex(peerId, avatars.size)]
    Box(
        modifier = modifier.size(size).clip(CircleShape).background(palette.background),
        contentAlignment = Alignment.Center
    ) {
        Text(
            initialsFor(displayName),
            color = palette.content,
            fontWeight = FontWeight.ExtraBold,
            fontSize = (size.value * 0.32f).sp,
            maxLines = 1
        )
    }
}

enum class AvatarRing { NONE, IN_RANGE, RECENT }

// D-088: the ring means reach. IN_RANGE (a solid violet to cyan ring) is a live Bluetooth
// link right now; RECENT (dashed grey) was in range a short while ago. The ring is never
// the only signal: every screen that draws one also says it in words.
@Composable
fun RingedAvatar(peerId: String, displayName: String, size: Dp, ring: AvatarRing, modifier: Modifier = Modifier) {
    val ringWidth = if (size >= 56.dp) 3.dp else 2.5.dp
    val gap = 2.dp
    val faint = BeaconColors.Faint
    val ringModifier = when (ring) {
        AvatarRing.NONE -> Modifier
        AvatarRing.IN_RANGE -> Modifier.border(ringWidth, BeaconColors.InRange, CircleShape)
        AvatarRing.RECENT -> Modifier.drawBehind {
            val strokePx = ringWidth.toPx()
            drawCircle(
                color = faint,
                radius = (this.size.minDimension - strokePx) / 2f,
                style = Stroke(width = strokePx, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 7f)))
            )
        }
    }
    Box(modifier = modifier.size(size).then(ringModifier), contentAlignment = Alignment.Center) {
        val inner = if (ring == AvatarRing.NONE) size else size - (ringWidth + gap) * 2
        Avatar(peerId, displayName, inner)
    }
}

// Small presence dot drawn on an avatar's corner, ringed in the surface color behind it.
@Composable
fun PresenceDot(color: Color, outline: Color, modifier: Modifier = Modifier, size: Dp = 14.dp) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(outline)
            .padding(2.5.dp)
            .clip(CircleShape)
            .background(color)
    )
}

// The large title at the top of a tab (Chats, Mesh, You), with an optional subtitle.
@Composable
fun TabHeader(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    wordmark: Boolean = false,
    actions: @Composable () -> Unit = {}
) {
    Column(modifier = modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (wordmark) {
                Box(Modifier.size(12.dp).clip(CircleShape).background(BeaconColors.InRange))
                Spacer(Modifier.width(8.dp))
            }
            Text(title, style = MaterialTheme.typography.headlineMedium, modifier = Modifier.weight(1f).padding(vertical = 8.dp))
            actions()
        }
        if (subtitle != null) {
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

// The top bar of a screen opened on top of the tabs (Diagnostics): back arrow plus title.
@Composable
fun BackHeader(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Column {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BackButton(onBack)
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            actions()
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
fun BackButton(onBack: () -> Unit) {
    IconButton(onClick = onBack) {
        Icon(BeaconIcons.Back, contentDescription = stringResource(R.string.action_back))
    }
}

// A filter chip in a row of mutually exclusive choices (the folders above the chat list).
@Composable
fun FilterPill(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(if (selected) colors.onSurface else colors.surfaceContainer)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected }
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) colors.surface else colors.onSurface,
            maxLines = 1
        )
    }
}

// A small rounded label, e.g. "via mesh" next to a chat's preview.
@Composable
fun Tag(
    text: String,
    modifier: Modifier = Modifier,
    background: Color = BeaconColors.Chip,
    content: Color = MaterialTheme.colorScheme.onSurface
) {
    Text(
        text,
        modifier = modifier.clip(RoundedCornerShape(8.dp)).background(background).padding(horizontal = 7.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.ExtraBold),
        color = content,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

// A white rounded block on a tinted ground, used for grouped content on Mesh and You.
@Composable
fun BeaconCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(MaterialTheme.colorScheme.surface)
    ) { content() }
}

// One tappable row of a settings-style list: icon, text, chevron.
@Composable
fun NavigationRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Icon(BeaconIcons.Chevron, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(20.dp))
    }
}

// Text-only empty state, centered, with a soft icon above it.
@Composable
fun EmptyState(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier.size(64.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(28.dp))
        }
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}
