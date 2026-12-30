package com.beacon

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.beacon.ble.ActiveChatConnections
import com.beacon.ble.BlePermissions
import com.beacon.ble.PeerDiscovery
import com.beacon.contact.ContactCardCodec
import com.beacon.data.ConversationRepository
import com.beacon.data.IdentityRepository
import com.beacon.data.MessageRepository
import com.beacon.data.Peer
import com.beacon.data.PeerRepository
import com.beacon.data.RelayEnvelopeRepository
import com.beacon.ui.BeaconColors
import com.beacon.ui.BeaconIcons
import com.beacon.ui.BeaconTheme
import com.beacon.ui.ThemeChoice
import com.beacon.wifidirect.WifiDirectPermissions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    // D-094: a beacon://contact link that opened (or reopened) the app, waiting for
    // BeaconApp to show it on the Add contact screen.
    private val incomingContactLink = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as BeaconApplication
        if (savedInstanceState == null) incomingContactLink.value = contactLinkFrom(intent)
        setContent {
            val themeChoice by app.themeSettings.choice.collectAsState()
            val contactLink by incomingContactLink.collectAsState()
            BeaconTheme(choice = themeChoice) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    BeaconApp(
                        identityRepository = app.identityRepository,
                        peerRepository = app.peerRepository,
                        conversationRepository = app.conversationRepository,
                        messageRepository = app.messageRepository,
                        relayEnvelopeRepository = app.relayEnvelopeRepository,
                        activeChatConnections = app.activeChatConnections,
                        peerDiscovery = app.peerDiscovery,
                        themeChoice = themeChoice,
                        onThemeChoice = app.themeSettings::set,
                        incomingContactLink = contactLink,
                        onContactLinkHandled = { incomingContactLink.value = null }
                    )
                }
            }
        }
    }

    // singleTop (manifest): a link tapped while Beacon is already open arrives here.
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        contactLinkFrom(intent)?.let { incomingContactLink.value = it }
    }

    private fun contactLinkFrom(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val data = intent.data ?: return null
        return if (data.scheme == ContactCardCodec.SCHEME && data.host == ContactCardCodec.HOST) data.toString() else null
    }
}

@Composable
private fun BeaconApp(
    identityRepository: IdentityRepository,
    peerRepository: PeerRepository,
    conversationRepository: ConversationRepository,
    messageRepository: MessageRepository,
    relayEnvelopeRepository: RelayEnvelopeRepository,
    activeChatConnections: ActiveChatConnections,
    peerDiscovery: PeerDiscovery,
    themeChoice: ThemeChoice,
    onThemeChoice: (ThemeChoice) -> Unit,
    incomingContactLink: String?,
    onContactLinkHandled: () -> Unit
) {
    val identity by identityRepository.observe().collectAsState(initial = null)
    val currentIdentity = identity
    if (currentIdentity == null) {
        IdentitySetupScreen(identityRepository = identityRepository)
        return
    }

    val context = LocalContext.current
    var hasPermissions by remember { mutableStateOf(BlePermissions.allGranted(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results -> hasPermissions = results.values.all { it } }

    if (!hasPermissions) {
        PermissionNeededContent(onRequestPermissions = { permissionLauncher.launch(BlePermissions.required()) })
        return
    }

    // D-087: the Wi-Fi Direct permission, asked for once Bluetooth is granted. Not only
    // the sender needs it: the receiver hosts the transfer's group (D-078), and without
    // it (NEARBY_WIFI_DEVICES on API 33+) createGroup fails and every incoming file is
    // declined. Asked once per app session, and not a gate: chat works without it, and
    // the attach button still asks on demand. Empty on API 26-30, where BLE's location
    // grant already covers it, so nothing is shown there.
    val wifiPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { }
    var askedForWifiPermission by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!askedForWifiPermission && !WifiDirectPermissions.allGranted(context)) {
            askedForWifiPermission = true
            wifiPermissionLauncher.launch(WifiDirectPermissions.required())
        }
    }

    // Discovery's lifecycle is tied to having an identity at all, not to which screen is
    // currently visible: it has to keep running in the background while a chat is open
    // too, both so this device stays connectable (BlePeripheralRole) and so other peers
    // keep resolving. Tying this to the Nearby screen's own composition instead (as
    // Milestone 2 originally did, before there was a second screen to navigate to) would
    // tear discovery down the moment either side of a chat navigates away from it,
    // closing the very GATT server the chat connection depends on.
    DisposableEffect(currentIdentity) {
        peerDiscovery.start(currentIdentity)
        onDispose { peerDiscovery.stop() }
    }

    var selectedPeer by remember { mutableStateOf<Peer?>(null) }
    var topLevelTab by rememberSaveable { mutableStateOf(TopLevelTab.CHATS) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var showShareContact by remember { mutableStateOf(false) }
    var showAddContact by remember { mutableStateOf(false) }
    var addContactLink by remember { mutableStateOf<String?>(null) }

    // D-094: only once there's an identity and Bluetooth is granted (the gates above), so
    // a link that opened the app waits for setup rather than being lost.
    LaunchedEffect(incomingContactLink) {
        if (incomingContactLink != null) {
            addContactLink = incomingContactLink
            showAddContact = true
            onContactLinkHandled()
        }
    }

    // D-105: before the chat, so a contact link tapped inside a chat opens on top of it;
    // Back returns to that chat, and adding the contact opens theirs.
    if (showAddContact) {
        val closeAddContact = {
            showAddContact = false
            addContactLink = null
        }
        BackHandler(onBack = closeAddContact)
        AddContactScreen(
            identity = currentIdentity,
            peerRepository = peerRepository,
            conversationRepository = conversationRepository,
            initialLink = addContactLink,
            onBack = closeAddContact,
            onContactAdded = { added ->
                closeAddContact()
                topLevelTab = TopLevelTab.CHATS
                selectedPeer = added
            }
        )
        return
    }

    val peer = selectedPeer
    if (peer != null) {
        // D-088: the phone's own back gesture closes the chat (it used to leave the app).
        BackHandler { selectedPeer = null }
        ChatScreen(
            identity = currentIdentity,
            peer = peer,
            peerDiscovery = peerDiscovery,
            conversationRepository = conversationRepository,
            messageRepository = messageRepository,
            peerRepository = peerRepository,
            relayEnvelopeRepository = relayEnvelopeRepository,
            activeChatConnections = activeChatConnections,
            onBack = { selectedPeer = null }
        )
        return
    }

    if (showShareContact) {
        BackHandler { showShareContact = false }
        ShareContactScreen(identity = currentIdentity, onBack = { showShareContact = false })
        return
    }

    if (showDiagnostics) {
        BackHandler { showDiagnostics = false }
        DiagnosticsScreen(
            identity = currentIdentity,
            peerRepository = peerRepository,
            conversationRepository = conversationRepository,
            messageRepository = messageRepository,
            relayEnvelopeRepository = relayEnvelopeRepository,
            onBack = { showDiagnostics = false }
        )
        return
    }

    // Back from Mesh or You returns to Chats first, the home tab, before leaving the app.
    BackHandler(enabled = topLevelTab != TopLevelTab.CHATS) { topLevelTab = TopLevelTab.CHATS }

    Column(modifier = Modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
            when (topLevelTab) {
                TopLevelTab.CHATS -> ConversationsScreen(
                    conversationRepository = conversationRepository,
                    messageRepository = messageRepository,
                    peerRepository = peerRepository,
                    peerDiscovery = peerDiscovery,
                    onPeerSelected = { selectedPeer = it },
                    onAddContact = { showAddContact = true }
                )
                TopLevelTab.MESH -> MeshScreen(
                    peerRepository = peerRepository,
                    peerDiscovery = peerDiscovery,
                    onPeerSelected = { selectedPeer = it }
                )
                TopLevelTab.YOU -> ProfileScreen(
                    identity = currentIdentity,
                    themeChoice = themeChoice,
                    onThemeChoice = onThemeChoice,
                    onShareContact = { showShareContact = true },
                    onDiagnostics = { showDiagnostics = true }
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
            TopLevelTab.entries.forEach { tab ->
                BeaconNavItem(tab, selected = topLevelTab == tab, onClick = { topLevelTab = tab })
            }
        }
    }
}

// D-088: Chats (home, with the old Nearby list folded in as its Around you row), Mesh and
// You (identity, how Beacon works, Diagnostics). D-089: icons and labels both, now that
// Beacon draws its own icons; replaces D-027/D-048's text-only tabs.
private enum class TopLevelTab { CHATS, MESH, YOU }

@Composable
private fun RowScope.BeaconNavItem(tab: TopLevelTab, selected: Boolean, onClick: () -> Unit) {
    val (icon: ImageVector, label: Int) = when (tab) {
        TopLevelTab.CHATS -> BeaconIcons.Chats to R.string.nav_chats
        TopLevelTab.MESH -> BeaconIcons.Mesh to R.string.nav_mesh
        TopLevelTab.YOU -> BeaconIcons.You to R.string.nav_you
    }
    val colors = MaterialTheme.colorScheme
    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        icon = { Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp)) },
        label = { Text(stringResource(label), style = MaterialTheme.typography.labelMedium) },
        colors = NavigationBarItemDefaults.colors(
            selectedIconColor = colors.onPrimaryContainer,
            selectedTextColor = colors.onSurface,
            indicatorColor = colors.primaryContainer,
            unselectedIconColor = colors.onSurfaceVariant,
            unselectedTextColor = colors.onSurfaceVariant
        )
    )
}

// The round gradient mark on the welcome and permission screens: the app icon's beacon.
@Composable
private fun BeaconMark() {
    Box(
        Modifier.size(72.dp).clip(CircleShape).background(BeaconColors.InRange),
        contentAlignment = Alignment.Center
    ) {
        Icon(BeaconIcons.Broadcast, contentDescription = null, tint = Color.White, modifier = Modifier.size(36.dp))
    }
}

@Composable
private fun IdentitySetupScreen(identityRepository: IdentityRepository) {
    var displayName by remember { mutableStateOf("") }
    var isCreating by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        BeaconMark()
        Spacer(Modifier.height(28.dp))
        Text(stringResource(R.string.setup_title), style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.setup_description),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(28.dp))
        OutlinedTextField(
            value = displayName,
            // D-094: a contact card carries the name, and readers reject one over this length.
            onValueChange = { displayName = it.take(ContactCardCodec.MAX_DISPLAY_NAME_LENGTH) },
            label = { Text(stringResource(R.string.setup_display_name_label)) },
            singleLine = true,
            enabled = !isCreating,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(16.dp))
        Button(
            onClick = {
                isCreating = true
                scope.launch {
                    identityRepository.createIdentity(displayName.trim())
                }
            },
            enabled = displayName.isNotBlank() && !isCreating,
            shape = RoundedCornerShape(26.dp),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) {
            Text(
                stringResource(
                    if (isCreating) R.string.setup_create_button_creating
                    else R.string.setup_create_button
                ),
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

@Composable
private fun PermissionNeededContent(onRequestPermissions: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.Center
    ) {
        BeaconMark()
        Spacer(Modifier.height(28.dp))
        Text(stringResource(R.string.permission_title), style = MaterialTheme.typography.headlineLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.permission_description),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(28.dp))
        Button(
            onClick = onRequestPermissions,
            shape = RoundedCornerShape(26.dp),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) {
            Text(stringResource(R.string.permission_grant_button), style = MaterialTheme.typography.labelLarge)
        }
    }
}
