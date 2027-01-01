package com.beacon

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.beacon.data.isBlocked
import com.beacon.data.PeerRepository
import com.beacon.ui.Avatar
import com.beacon.ui.BackHeader
import com.beacon.ui.BeaconIcons
import com.beacon.ui.EmptyState
import com.beacon.ui.beaconIdOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

// D-121: everyone this phone has blocked, from the You tab. Unblocking makes them not
// accepted again, so their next message is a request; their old messages were deleted
// when they were blocked and don't come back.
@Composable
fun BlockedScreen(peerRepository: PeerRepository, onBack: () -> Unit) {
    val blocked by remember(peerRepository) {
        peerRepository.observeAll().map { peers ->
            peers.filter { it.contactStatus.isBlocked }.sortedBy { it.displayName.lowercase() }
        }
    }.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()

    Column(modifier = Modifier.fillMaxSize()) {
        BackHeader(title = stringResource(R.string.blocked_title), onBack = onBack)
        LazyColumn(modifier = Modifier.fillMaxSize()) {
            item(key = "explainer") {
                Text(
                    stringResource(R.string.blocked_explainer),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp)
                )
            }
            if (blocked.isEmpty()) {
                item(key = "empty") {
                    EmptyState(
                        icon = BeaconIcons.Block,
                        title = stringResource(R.string.blocked_empty_title),
                        body = stringResource(R.string.blocked_empty_body)
                    )
                }
            } else {
                items(blocked, key = { it.id }) { peer ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Avatar(peer.id, peer.displayName, size = 44.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                peer.displayName,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                beaconIdOf(peer.id),
                                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = { scope.launch { peerRepository.unblock(peer.id) } },
                            shape = RoundedCornerShape(20.dp)
                        ) { Text(stringResource(R.string.blocked_unblock)) }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant, modifier = Modifier.padding(start = 72.dp))
                }
            }
        }
    }
}
