package com.beacon

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.beacon.ble.PeerDiscovery
import com.beacon.data.Peer
import com.beacon.data.PeerRepository
import com.beacon.ui.Avatar
import com.beacon.ui.AvatarRing
import com.beacon.ui.BeaconColors
import com.beacon.ui.BeaconIcons
import com.beacon.ui.BeaconPalette
import com.beacon.ui.LocalBeaconPalette
import com.beacon.ui.EmptyState
import com.beacon.ui.RingedAvatar
import com.beacon.ui.TabHeader
import com.beacon.ui.formatListTime
import kotlinx.coroutines.flow.combine
import kotlin.math.cos
import kotlin.math.sin

private val DIAGRAM_HEIGHT = 260.dp
private val DIAGRAM_RADIUS = 88.dp
private val NODE_AVATAR = 40.dp
private val NODE_WIDTH = 76.dp
private val CENTER_NODE = 48.dp

private data class MeshPeerUiState(val peer: Peer, val reachability: PeerReachability, val signal: SignalStrength?)

// docs/10 §5 (D-050): a logical topology, not a geographic one, see that decision's own
// "why" for the privacy reasoning that ruled out anything location-based entirely.
// D-088: restyled for design direction D; what it shows, and how peers are grouped, is
// unchanged.
@Composable
fun MeshScreen(
    peerRepository: PeerRepository,
    peerDiscovery: PeerDiscovery,
    onPeerSelected: (Peer) -> Unit
) {
    val peers by remember(peerRepository, peerDiscovery) {
        combine(peerRepository.observeAll(), peerDiscovery.rssiByPeerId) { allPeers, rssiByPeerId ->
            val now = System.currentTimeMillis()
            allPeers.map { peer ->
                val reachability = classifyReachability(peer, now)
                val signal = rssiByPeerId[peer.id]?.let { bucketRssi(it) }
                MeshPeerUiState(peer, reachability, signal)
            }
        }
    }.collectAsState(initial = emptyList())

    val direct = peers.filter { it.reachability == PeerReachability.DIRECT }
    val recentlyDirect = peers.filter { it.reachability == PeerReachability.RECENTLY_DIRECT }
    val meshOnly = peers.filter { it.reachability == PeerReachability.MESH_ONLY }

    LazyColumn(modifier = Modifier.fillMaxSize()) {
        item(key = "header") {
            TabHeader(title = stringResource(R.string.mesh_title), subtitle = stringResource(R.string.mesh_subtitle))
        }
        if (peers.isEmpty()) {
            item(key = "empty") {
                EmptyState(
                    icon = BeaconIcons.Mesh,
                    title = stringResource(R.string.mesh_empty_title),
                    body = stringResource(R.string.mesh_empty_body)
                )
            }
            return@LazyColumn
        }

        if (direct.isNotEmpty()) {
            item(key = "diagram") { MeshDiagram(direct = direct, onPeerSelected = onPeerSelected) }
            item(key = "section-direct") { SectionLabel(stringResource(R.string.mesh_section_in_range)) }
            items(direct, key = { it.peer.id }) { state -> MeshPeerRow(state, onPeerSelected) }
        }
        if (recentlyDirect.isNotEmpty()) {
            item(key = "section-recent") { SectionLabel(stringResource(R.string.mesh_section_recently_direct)) }
            items(recentlyDirect, key = { it.peer.id }) { state -> MeshPeerRow(state, onPeerSelected) }
        }
        if (meshOnly.isNotEmpty()) {
            item(key = "section-mesh") { SectionLabel(stringResource(R.string.mesh_section_mesh_only)) }
            items(meshOnly, key = { it.peer.id }) { state -> MeshPeerRow(state, onPeerSelected) }
        }
        item(key = "bottom-space") { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 4.dp)
    )
}

// D-050: only DIRECT peers (a real, live RSSI) get a spatial position; RECENTLY_DIRECT and
// MESH_ONLY peers have no signal to place spatially and are listed as plain rows instead,
// see MeshScreen's own caller. Line color and thickness both carry the signal bucket, so
// it never depends on color alone; the legend underneath spells it out.
@Composable
private fun MeshDiagram(direct: List<MeshPeerUiState>, onPeerSelected: (Peer) -> Unit) {
    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        val palette = LocalBeaconPalette.current
        BoxWithConstraints(modifier = Modifier.fillMaxWidth().height(DIAGRAM_HEIGHT)) {
            val centerX = maxWidth / 2
            val centerY = DIAGRAM_HEIGHT / 2 - 8.dp

            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(centerX.toPx(), centerY.toPx())
                val radiusPx = DIAGRAM_RADIUS.toPx()
                direct.forEachIndexed { index, state ->
                    val angle = angleForIndex(index, direct.size)
                    val nodeCenter = Offset(
                        center.x + radiusPx * cos(angle).toFloat(),
                        center.y + radiusPx * sin(angle).toFloat()
                    )
                    drawLine(
                        color = lineColorFor(state.signal, palette),
                        start = center,
                        end = nodeCenter,
                        strokeWidth = lineWidthFor(state.signal).toPx(),
                        cap = StrokeCap.Round
                    )
                }
            }

            direct.forEachIndexed { index, state ->
                val angle = angleForIndex(index, direct.size)
                val nodeX = centerX + DIAGRAM_RADIUS * cos(angle).toFloat()
                val nodeY = centerY + DIAGRAM_RADIUS * sin(angle).toFloat()
                val description = state.peer.displayName + ", " +
                    (state.signal?.let { signalStrengthText(it) } ?: stringResource(R.string.mesh_row_in_range))
                Column(
                    modifier = Modifier
                        .offset(x = nodeX - NODE_WIDTH / 2, y = nodeY - NODE_AVATAR / 2)
                        .width(NODE_WIDTH)
                        .clickable { onPeerSelected(state.peer) }
                        .clearAndSetSemantics {
                            contentDescription = description
                            role = Role.Button
                        },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Avatar(state.peer.id, state.peer.displayName, NODE_AVATAR)
                    Text(
                        state.peer.displayName,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )
                }
            }

            Box(
                modifier = Modifier
                    .offset(x = centerX - CENTER_NODE / 2, y = centerY - CENTER_NODE / 2)
                    .size(CENTER_NODE)
                    .clip(CircleShape)
                    .background(BeaconColors.InRange),
                contentAlignment = Alignment.Center
            ) {
                Text(stringResource(R.string.mesh_you_label), style = MaterialTheme.typography.labelMedium, color = Color.White)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)
        ) {
            LegendItem(SignalStrength.STRONG, stringResource(R.string.mesh_legend_strong))
            LegendItem(SignalStrength.MEDIUM, stringResource(R.string.mesh_legend_medium))
            LegendItem(SignalStrength.WEAK, stringResource(R.string.mesh_legend_weak))
        }
    }
}

@Composable
private fun LegendItem(signal: SignalStrength, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .width(18.dp)
                .height(lineWidthFor(signal))
                .clip(RoundedCornerShape(2.dp))
                .background(lineColorFor(signal, LocalBeaconPalette.current))
        )
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun angleForIndex(index: Int, count: Int): Double =
    // Starts at the top (-90 degrees) rather than 0/east, purely so a single peer lands
    // directly above "you" instead of to the right, a more natural default orientation.
    -Math.PI / 2 + (2 * Math.PI * index / count)

// Takes the palette rather than reading it, because the Canvas draw block that calls it
// isn't composable.
private fun lineColorFor(signal: SignalStrength?, palette: BeaconPalette): Color = when (signal) {
    SignalStrength.STRONG -> palette.online
    SignalStrength.MEDIUM -> palette.amber
    SignalStrength.WEAK -> palette.danger
    null -> palette.faint
}

private fun lineWidthFor(signal: SignalStrength?): Dp = when (signal) {
    SignalStrength.STRONG -> 4.dp
    SignalStrength.MEDIUM -> 3.dp
    SignalStrength.WEAK -> 2.dp
    null -> 2.dp
}

@Composable
private fun MeshPeerRow(state: MeshPeerUiState, onPeerSelected: (Peer) -> Unit) {
    val context = LocalContext.current
    val ring = when (state.reachability) {
        PeerReachability.DIRECT -> AvatarRing.IN_RANGE
        PeerReachability.RECENTLY_DIRECT -> AvatarRing.RECENT
        PeerReachability.MESH_ONLY -> AvatarRing.NONE
    }
    val subtitle = when (state.reachability) {
        PeerReachability.DIRECT -> state.signal?.let { signalStrengthText(it) } ?: stringResource(R.string.mesh_row_in_range)
        PeerReachability.RECENTLY_DIRECT ->
            stringResource(R.string.mesh_row_last_seen, formatListTime(context, state.peer.lastSeenAt))
        PeerReachability.MESH_ONLY -> stringResource(R.string.mesh_row_via_mesh)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onPeerSelected(state.peer) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RingedAvatar(state.peer.id, state.peer.displayName, size = 48.dp, ring = ring)
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(state.peer.displayName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
