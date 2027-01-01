package com.beacon

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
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
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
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
import androidx.core.content.ContextCompat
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
    // D-111: the peer whose chat a tapped notification should open.
    private val incomingOpenPeerId = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as BeaconApplication
        if (savedInstanceState == null) {
            incomingContactLink.value = contactLinkFrom(intent)
            incomingOpenPeerId.value = openPeerIdFrom(intent)
        }
        setContent {
            val themeChoice by app.themeSettings.choice.collectAsState()
            val backgroundListening by app.backgroundListeningSettings.enabled.collectAsState()
            val saveToGallery by app.gallerySettings.enabled.collectAsState()
            val shareTyping by app.typingSettings.enabled.collectAsState()
            val contactLink by incomingContactLink.collectAsState()
            val openPeerId by incomingOpenPeerId.collectAsState()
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
                        discoveryKeeper = app.discoveryKeeper,
                        messageNotifier = app.messageNotifier,
                        gallerySaver = app.gallerySaver,
                        themeChoice = themeChoice,
                        onThemeChoice = app.themeSettings::set,
                        saveToGallery = saveToGallery,
                        onSaveToGallery = app.gallerySettings::set,
                        shareTyping = shareTyping,
                        onShareTyping = app.typingSettings::set,
                        backgroundListening = backgroundListening,
                        onBackgroundListening = { on ->
                            app.backgroundListeningSettings.set(on)
                            if (on) BeaconService.start(this) else BeaconService.stop(this)
                        },
                        incomingContactLink = contactLink,
                        onContactLinkHandled = { incomingContactLink.value = null },
                        openPeerId = openPeerId,
                        onOpenPeerHandled = { incomingOpenPeerId.value = null }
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
        openPeerIdFrom(intent)?.let { incomingOpenPeerId.value = it }
    }

    // D-111: from a tapped message notification (MessageNotifier). Only opens a chat that
    // already exists on this phone (BeaconApp looks the peer up), so another app sending
    // this intent can do no more than the person could by tapping the chat themselves.
    private fun openPeerIdFrom(intent: Intent?): String? =
        if (intent?.action == ACTION_OPEN_CHAT) intent.getStringExtra(EXTRA_PEER_ID) else null

    companion object {
        const val ACTION_OPEN_CHAT = "com.beacon.action.OPEN_CHAT"
        const val EXTRA_PEER_ID = "com.beacon.extra.PEER_ID"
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
    messageNotifier: MessageNotifier,
    gallerySaver: GallerySaver,
    discoveryKeeper: DiscoveryKeeper,
    themeChoice: ThemeChoice,
    onThemeChoice: (ThemeChoice) -> Unit,
    saveToGallery: Boolean,
    onSaveToGallery: (Boolean) -> Unit,
    shareTyping: Boolean,
    onShareTyping: (Boolean) -> Unit,
    backgroundListening: Boolean,
    onBackgroundListening: (Boolean) -> Unit,
    incomingContactLink: String?,
    onContactLinkHandled: () -> Unit,
    openPeerId: String?,
    onOpenPeerHandled: () -> Unit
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
    // D-111: the notification permission (Android 13 and later) goes in the same request:
    // Android shows one permission request at a time, and a second launched alongside the
    // first can be dropped. Not a gate either; without it there are just no notifications.
    var askedForWifiPermission by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val missing = buildList {
            if (!WifiDirectPermissions.allGranted(context)) addAll(WifiDirectPermissions.required())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (!askedForWifiPermission && missing.isNotEmpty()) {
            askedForWifiPermission = true
            wifiPermissionLauncher.launch(missing.toTypedArray())
        }
    }

    // D-112: this screen keeps discovery running for as long as it exists, as it always
    // has: it has to keep running while a chat is open too, both so this device stays
    // connectable (BlePeripheralRole) and so other peers keep resolving. BeaconService
    // holds it as well when "Receive with Beacon closed" is on, so closing the screen
    // (Back, swiping Beacon away) then no longer stops messages arriving.
    val screenHolder = remember { Any() }
    DisposableEffect(discoveryKeeper) {
        discoveryKeeper.hold(screenHolder)
        onDispose { discoveryKeeper.release(screenHolder) }
    }
    // The service is started each time Beacon comes on screen, which also brings it back
    // if Android ever stopped it (start does nothing with the switch off). Never stopped
    // from here. The observer replays ON_START when added to a screen that's already
    // showing, which covers the first run, right after permission is granted.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) BeaconService.start(context)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var selectedPeer by remember { mutableStateOf<Peer?>(null) }
    var topLevelTab by rememberSaveable { mutableStateOf(TopLevelTab.CHATS) }
    var showDiagnostics by remember { mutableStateOf(false) }
    var showShareContact by remember { mutableStateOf(false) }
    var showAddContact by remember { mutableStateOf(false) }
    // D-121: the Requests list (from Chats) and the Blocked list (from You).
    var showRequests by remember { mutableStateOf(false) }
    var showBlocked by remember { mutableStateOf(false) }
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

    // D-111: a tapped notification opens that chat, on top of whatever was showing.
    LaunchedEffect(openPeerId) {
        val peerId = openPeerId ?: return@LaunchedEffect
        onOpenPeerHandled()
        val opened = peerRepository.get(peerId) ?: return@LaunchedEffect
        showAddContact = false
        addContactLink = null
        showShareContact = false
        showDiagnostics = false
        showBlocked = false
        topLevelTab = TopLevelTab.CHATS
        selectedPeer = opened
    }

    // D-111: total unread, for the Chats tab's badge.
    val unreadByConversation by remember(messageRepository) { messageRepository.observeUnreadCounts() }
        .collectAsState(initial = emptyMap())
    val totalUnread = unreadByConversation.values.sum()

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
            messageNotifier = messageNotifier,
            gallerySaver = gallerySaver,
            shareTyping = shareTyping,
            onBack = { selectedPeer = null }
        )
        return
    }

    // D-121: after the chat, so a request opened from here returns here on Back.
    if (showRequests) {
        BackHandler { showRequests = false }
        MessageRequestsScreen(
            conversationRepository = conversationRepository,
            messageRepository = messageRepository,
            peerRepository = peerRepository,
            unreadByConversation = unreadByConversation,
            onPeerSelected = { selectedPeer = it },
            onBack = { showRequests = false },
            messageNotifier = messageNotifier
        )
        return
    }

    if (showBlocked) {
        BackHandler { showBlocked = false }
        BlockedScreen(peerRepository = peerRepository, onBack = { showBlocked = false })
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
                    unreadByConversation = unreadByConversation,
                    onPeerSelected = { selectedPeer = it },
                    onAddContact = { showAddContact = true },
                    onOpenRequests = { showRequests = true },
                    messageNotifier = messageNotifier
                )
                TopLevelTab.MESH -> MeshScreen(
                    identity = currentIdentity,
                    peerRepository = peerRepository,
                    peerDiscovery = peerDiscovery,
                    onPeerSelected = { selectedPeer = it }
                )
                TopLevelTab.YOU -> ProfileScreen(
                    identity = currentIdentity,
                    themeChoice = themeChoice,
                    onThemeChoice = onThemeChoice,
                    backgroundListening = backgroundListening,
                    onBackgroundListening = onBackgroundListening,
                    saveToGallery = saveToGallery,
                    onSaveToGallery = onSaveToGallery,
                    shareTyping = shareTyping,
                    onShareTyping = onShareTyping,
                    onShareContact = { showShareContact = true },
                    onBlocked = { showBlocked = true },
                    onDiagnostics = { showDiagnostics = true }
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        NavigationBar(containerColor = MaterialTheme.colorScheme.surface, tonalElevation = 0.dp) {
            TopLevelTab.entries.forEach { tab ->
                BeaconNavItem(
                    tab,
                    selected = topLevelTab == tab,
                    badgeCount = if (tab == TopLevelTab.CHATS) totalUnread else 0,
                    onClick = { topLevelTab = tab }
                )
            }
        }
    }
}

// D-088: Chats (home, with the old Nearby list folded in as its Around you row), Mesh and
// You (identity, how Beacon works, Diagnostics). D-089: icons and labels both, now that
// Beacon draws its own icons; replaces D-027/D-048's text-only tabs.
private enum class TopLevelTab { CHATS, MESH, YOU }

// BadgedBox is marked experimental in some Material 3 versions; the opt-in costs nothing where it isn't.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun RowScope.BeaconNavItem(tab: TopLevelTab, selected: Boolean, badgeCount: Int, onClick: () -> Unit) {
    val (icon: ImageVector, label: Int) = when (tab) {
        TopLevelTab.CHATS -> BeaconIcons.Chats to R.string.nav_chats
        TopLevelTab.MESH -> BeaconIcons.Mesh to R.string.nav_mesh
        TopLevelTab.YOU -> BeaconIcons.You to R.string.nav_you
    }
    val colors = MaterialTheme.colorScheme
    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        icon = {
            // D-111: unread messages across all chats, on the Chats tab.
            BadgedBox(badge = {
                if (badgeCount > 0) {
                    Badge(containerColor = colors.primary, contentColor = colors.onPrimary) {
                        Text(if (badgeCount > 99) "99+" else badgeCount.toString())
                    }
                }
            }) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
            }
        },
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
