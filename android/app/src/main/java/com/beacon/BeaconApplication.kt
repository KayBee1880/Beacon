package com.beacon

import android.app.Application
import com.beacon.ble.ActiveChatConnections
import com.beacon.ble.BlePeerDiscovery
import com.beacon.ble.PeerDiscovery
import com.beacon.data.BeaconDatabase
import com.beacon.data.ConversationRepository
import com.beacon.data.IdentityRepository
import com.beacon.data.MessageRepository
import com.beacon.data.PeerRepository
import com.beacon.data.RelayEnvelopeRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BeaconApplication : Application() {

    lateinit var database: BeaconDatabase
        private set

    lateinit var identityRepository: IdentityRepository
        private set

    lateinit var peerRepository: PeerRepository
        private set

    lateinit var conversationRepository: ConversationRepository
        private set

    lateinit var messageRepository: MessageRepository
        private set

    lateinit var relayEnvelopeRepository: RelayEnvelopeRepository
        private set

    // D-024: one shared registry so ChatScreen, MessageRetryCoordinator, and (Milestone 6)
    // RelayGossipCoordinator never more than one of them hold an open connection to the
    // same peer at once.
    lateinit var activeChatConnections: ActiveChatConnections
        private set

    lateinit var peerDiscovery: PeerDiscovery
        private set

    // D-093: the You tab's theme choice.
    lateinit var themeSettings: ThemeSettings
        private set

    // D-112: who keeps Bluetooth discovery running (the screen, BeaconService), and the
    // You tab switch that decides whether the service runs with Beacon closed.
    lateinit var discoveryKeeper: DiscoveryKeeper
        private set

    lateinit var backgroundListeningSettings: BackgroundListeningSettings
        private set

    // D-113: copies received photos and videos into the gallery's Beacon album.
    lateinit var gallerySettings: GallerySettings
        private set

    lateinit var gallerySaver: GallerySaver
        private set

    // D-118: whether this phone says when you're typing or recording.
    lateinit var typingSettings: TypingSettings
        private set

    // D-111: notifications for new messages, for as long as the process runs.
    lateinit var messageNotifier: MessageNotifier
        private set

    private val applicationScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        themeSettings = ThemeSettings(this)
        backgroundListeningSettings = BackgroundListeningSettings(this)
        gallerySettings = GallerySettings(this)
        typingSettings = TypingSettings(this)
        database = BeaconDatabase.build(this)
        identityRepository = IdentityRepository(database.identityDao())
        peerRepository = PeerRepository(database.peerDao())
        conversationRepository = ConversationRepository(database.conversationDao())
        relayEnvelopeRepository = RelayEnvelopeRepository(database.relayEnvelopeDao())
        messageRepository = MessageRepository(
            database.messageDao(),
            database.conversationDao(),
            peerRepository,
            relayEnvelopeRepository,
            identityRepository
        )
        // D-086: started before discovery exists; it finishes in milliseconds, while any
        // new transfer needs a BLE connection and handshake first, which take seconds.
        applicationScope.launch { messageRepository.failInterruptedAttachments() }
        activeChatConnections = ActiveChatConnections()
        peerDiscovery = BlePeerDiscovery(
            this,
            identityRepository,
            peerRepository,
            conversationRepository,
            messageRepository,
            relayEnvelopeRepository,
            activeChatConnections,
            applicationScope
        )
        // Main thread: discovery's start and stop expect it.
        discoveryKeeper = DiscoveryKeeper(
            identityRepository.observe(),
            peerDiscovery,
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        )
        messageNotifier = MessageNotifier(this, messageRepository, conversationRepository, peerRepository, applicationScope)
        messageNotifier.start()
        gallerySaver = GallerySaver(this, messageRepository, gallerySettings, applicationScope)
        gallerySaver.start()
    }
}
