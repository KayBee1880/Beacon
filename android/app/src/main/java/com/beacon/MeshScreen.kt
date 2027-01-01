package com.beacon

import androidx.compose.animation.AnimatedVisibility
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.material3.Button
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.zIndex
import com.beacon.ui.beaconIdOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.beacon.ble.PeerDiscovery
import com.beacon.data.Identity
import com.beacon.data.isBlocked
import com.beacon.data.Peer
import com.beacon.data.PeerRepository
import com.beacon.ui.Avatar
import com.beacon.ui.AvatarRing
import com.beacon.ui.BeaconColors
import com.beacon.ui.BeaconIcons
import com.beacon.ui.LocalBeaconPalette
import com.beacon.ui.PresenceDot
import com.beacon.ui.RingedAvatar
import com.beacon.ui.TabHeader
import com.beacon.ui.formatListTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private val PEEK_HEIGHT = 156.dp
// Room the floating header takes at the top, so "you" sits in the middle of what's left.
private val HEADER_SPACE = 112.dp
private val YOU_AVATAR = 68.dp
private val PEER_AVATAR = 52.dp
private val BUBBLE_WIDTH = 104.dp
// Roughly Bluetooth's reach on the map: everyone in range sits inside it.
private val RANGE_RADIUS = 236.dp
// How far the drawn map reaches from you, and how far you can drag from the middle.
private const val WORLD_EXTENT_DP = 1100f
private const val MIN_ZOOM = 0.45f
private const val MAX_ZOOM = 2.6f
// The same contours every time; nothing about them means anything.
private const val MAP_SEED = 20261231L

private data class MeshPeerUiState(val peer: Peer, val reachability: PeerReachability, val signal: SignalStrength?)

private fun PeerReachability.ring(): MeshRing = when (this) {
    PeerReachability.DIRECT -> MeshRing.IN_RANGE
    PeerReachability.RECENTLY_DIRECT -> MeshRing.RECENT
    PeerReachability.MESH_ONLY -> MeshRing.VIA_MESH
}

// docs/10 §5 (D-050): a logical picture, never a geographic one; nothing here knows or
// shows where anyone is. D-114: drawn as a map you can drag and zoom, with everyone you
// know as a bubble and a pull-up tray listing them, instead of D-088's diagram of only
// the phones in range. Distance from you means how you're connected (MeshLayout).
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeshScreen(
    identity: Identity,
    peerRepository: PeerRepository,
    peerDiscovery: PeerDiscovery,
    onPeerSelected: (Peer) -> Unit
) {
    val peers by remember(peerRepository, peerDiscovery) {
        // The tick re-sorts people as time passes: someone not heard from for a while
        // moves from in range to recently nearby even if nothing else changes.
        val ticks = flow {
            while (true) {
                emit(Unit)
                delay(REACHABILITY_REFRESH_MS)
            }
        }
        combine(peerRepository.observeAll(), peerDiscovery.rssiByPeerId, ticks) { allPeers, rssiByPeerId, _ ->
            val now = System.currentTimeMillis()
            // D-121: someone blocked isn't shown on the map.
            allPeers.filter { !it.contactStatus.isBlocked }.map { peer ->
                val reachability = classifyReachability(peer, now)
                // D-050: a signal only means something while they're in range.
                val signal = rssiByPeerId[peer.id]?.takeIf { reachability == PeerReachability.DIRECT }?.let { bucketRssi(it) }
                MeshPeerUiState(peer, reachability, signal)
            }
        }
    }.collectAsState(initial = emptyList())

    val direct = peers.filter { it.reachability == PeerReachability.DIRECT }
    val recent = peers.filter { it.reachability == PeerReachability.RECENTLY_DIRECT }
    val meshOnly = peers.filter { it.reachability == PeerReachability.MESH_ONLY }

    BottomSheetScaffold(
        scaffoldState = rememberBottomSheetScaffoldState(),
        sheetPeekHeight = PEEK_HEIGHT,
        sheetContainerColor = MaterialTheme.colorScheme.surface,
        sheetShadowElevation = 12.dp,
        sheetDragHandle = { BottomSheetDefaults.DragHandle(color = MaterialTheme.colorScheme.outline) },
        containerColor = MaterialTheme.colorScheme.surfaceVariant,
        sheetContent = { PeopleTray(direct, recent, meshOnly, onPeerSelected) }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            MeshMap(identity, peers, onPeerSelected)
            MapHeader(direct.size, recent.size, meshOnly.size)
        }
    }
}

private const val REACHABILITY_REFRESH_MS = 30_000L

// Where "you" sit on screen before any dragging: the middle of the space between the
// floating header and the tray's peek.
private fun Density.mapOrigin(width: Float, height: Float): Offset =
    Offset(width / 2f, (height - PEEK_HEIGHT.toPx() + HEADER_SPACE.toPx()) / 2f)

// How the map is being looked at: zoom, and how far it's been dragged from you. Read
// only in draw and placement lambdas, never in composition, so a drag redraws and moves
// things without recomposing the screen every frame. `motion` is whatever glide or
// camera move is running, stopped the moment a finger comes down.
private class MapCamera {
    val zoom = mutableFloatStateOf(1f)
    val pan = mutableStateOf(Offset.Zero)
    var motion: Job? = null
}

@Composable
private fun MeshMap(identity: Identity, peers: List<MeshPeerUiState>, onPeerSelected: (Peer) -> Unit) {
    val density = LocalDensity.current
    val colors = mapColors()
    val dpPx = with(density) { 1.dp.toPx() }
    val camera = remember { MapCamera() }
    val scope = rememberCoroutineScope()
    val flingDecay = remember(density) { splineBasedDecay<Offset>(density) }
    val moved by remember { derivedStateOf { abs(camera.zoom.floatValue - 1f) > 0.02f || camera.pan.value.getDistance() > 6f } }

    // The contour lines, worked out once off the main thread (a few tens of milliseconds)
    // and kept as paths: the map draws them, it never recalculates them.
    val contours by produceState<List<Pair<Boolean, Path>>?>(initialValue = null, dpPx) {
        value = withContext(Dispatchers.Default) {
            val hills = makeHills(MAP_SEED, WORLD_EXTENT_DP)
            buildContours(WORLD_EXTENT_DP, CONTOUR_CELL_DP, CONTOUR_STEP) { x, y -> terrainHeight(x, y, hills) }.map { level ->
                val path = Path()
                val s = level.segments
                for (i in s.indices step 4) {
                    path.moveTo(s[i] * dpPx, s[i + 1] * dpPx)
                    path.lineTo(s[i + 2] * dpPx, s[i + 3] * dpPx)
                }
                level.isIndex to path
            }
        }
    }

    val transition = rememberInfiniteTransition(label = "mesh")
    val pulse = transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(3200, easing = LinearEasing)),
        label = "pulse"
    )

    val targets = remember(peers) {
        layoutMesh(peers.map { MeshNode(it.peer.id, it.reachability.ring(), it.signal) })
    }
    // Eased into place when someone's signal or reach changes, instead of jumping.
    val positions: Map<String, State<Offset>> = peers.associate { state ->
        key(state.peer.id) {
            val point = targets[state.peer.id] ?: MeshPoint(0f, 0f)
            state.peer.id to animateOffsetAsState(Offset(point.x, point.y), tween(700), label = "position")
        }
    }

    // D-114: tapping a bubble shows its card rather than jumping straight into the chat.
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selected = peers.firstOrNull { it.peer.id == selectedId }
    // Kept while the card slides away, so it doesn't go blank on the way out.
    var lastSelected by remember { mutableStateOf<MeshPeerUiState?>(null) }
    if (selected != null) lastSelected = selected
    LaunchedEffect(selectedId, selected) { if (selectedId != null && selected == null) selectedId = null }
    BackHandler(enabled = selected != null) { selectedId = null }

    fun clampPan(pan: Offset, zoom: Float): Offset {
        val limit = WORLD_EXTENT_DP * dpPx * zoom
        return Offset(pan.x.coerceIn(-limit, limit), pan.y.coerceIn(-limit, limit))
    }

    // A smooth camera move: back to you, onto someone, or a double tap's zoom.
    fun moveCamera(targetZoom: Float, targetPan: Offset) {
        camera.motion?.cancel()
        val startZoom = camera.zoom.floatValue
        val startPan = camera.pan.value
        val endZoom = targetZoom.coerceIn(MIN_ZOOM, MAX_ZOOM)
        val endPan = clampPan(targetPan, endZoom)
        camera.motion = scope.launch {
            animate(0f, 1f, animationSpec = tween(520, easing = FastOutSlowInEasing)) { fraction, _ ->
                camera.zoom.floatValue = startZoom + (endZoom - startZoom) * fraction
                camera.pan.value = lerp(startPan, endPan, fraction)
            }
        }
    }

    // Centres someone a little above the middle, so the card below doesn't cover them.
    fun focusOn(id: String) {
        val point = positions[id]?.value ?: return
        val zoom = maxOf(camera.zoom.floatValue, FOCUS_ZOOM)
        moveCamera(zoom, -(point * (dpPx * zoom)) - Offset(0f, FOCUS_LIFT_DP * dpPx))
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .pointerInput(Unit) {
                // Drag and pinch by hand rather than with detectTransformGestures, which
                // has no fling: lifting a finger mid drag lets the map glide to a stop.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    camera.motion?.cancel()
                    val tracker = VelocityTracker()
                    var travelled = Offset.Zero
                    var dragged = Offset.Zero
                    var moving = false
                    tracker.addPosition(down.uptimeMillis, dragged)
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.any { it.isConsumed }) break
                        val zoomChange = event.calculateZoom()
                        val panChange = event.calculatePan()
                        if (!moving) {
                            travelled += panChange
                            // Past the touch slop, or a pinch: from here it's the map's
                            // gesture, and a bubble under the finger isn't tapped.
                            moving = travelled.getDistance() > viewConfiguration.touchSlop || zoomChange != 1f
                        }
                        if (moving) {
                            val centroid = event.calculateCentroid(useCurrent = false)
                            if (centroid.isSpecified) {
                                val origin = mapOrigin(size.width.toFloat(), size.height.toFloat())
                                val oldZoom = camera.zoom.floatValue
                                val newZoom = (oldZoom * zoomChange).coerceIn(MIN_ZOOM, MAX_ZOOM)
                                // Zooms around the fingers: the map point under them stays put.
                                val underFingers = (centroid - origin - camera.pan.value) / oldZoom
                                camera.zoom.floatValue = newZoom
                                camera.pan.value = clampPan(centroid - origin - underFingers * newZoom + panChange, newZoom)
                            }
                            dragged += panChange
                            tracker.addPosition(event.changes.first().uptimeMillis, dragged)
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })

                    if (moving) {
                        val velocity = tracker.calculateVelocity()
                        if (hypot(velocity.x, velocity.y) > FLING_MIN_VELOCITY_DP * dpPx) {
                            camera.motion = scope.launch {
                                val zoom = camera.zoom.floatValue
                                val limit = WORLD_EXTENT_DP * dpPx * zoom
                                val glide = Animatable(camera.pan.value, Offset.VectorConverter)
                                glide.updateBounds(Offset(-limit, -limit), Offset(limit, limit))
                                glide.animateDecay(Offset(velocity.x, velocity.y), flingDecay) { camera.pan.value = value }
                            }
                        }
                    }
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    // A tap on the map itself closes the card.
                    onTap = { selectedId = null },
                    // Double tap zooms in around that spot; zoomed in already, back out.
                    onDoubleTap = { tap ->
                        val origin = mapOrigin(size.width.toFloat(), size.height.toFloat())
                        val oldZoom = camera.zoom.floatValue
                        val newZoom = if (oldZoom < DOUBLE_TAP_ZOOM_OUT_ABOVE) (oldZoom * 2f).coerceAtMost(MAX_ZOOM) else 1f
                        val underTap = (tap - origin - camera.pan.value) / oldZoom
                        moveCamera(newZoom, tap - origin - underTap * newZoom)
                    }
                )
            }
    ) {
        val widthPx = constraints.maxWidth.toFloat()
        val heightPx = constraints.maxHeight.toFloat()
        val origin = with(density) { mapOrigin(widthPx, heightPx) }

        // The ground and its contours. Reads only the camera, so it redraws while the map
        // moves and not otherwise: the pulse below has its own layer.
        Canvas(Modifier.fillMaxSize()) {
            drawRect(colors.ground)
            val lines = contours ?: return@Canvas
            val z = camera.zoom.floatValue
            val you = origin + camera.pan.value
            // Hairlines stay hairlines at any zoom: the width is divided by the zoom.
            val thin = Stroke(1.dp.toPx() / z)
            val thick = Stroke(1.6.dp.toPx() / z)
            withTransform({
                translate(you.x, you.y)
                scale(z, z, pivot = Offset.Zero)
            }) {
                lines.forEach { (isIndex, path) ->
                    drawPath(path, if (isIndex) colors.indexContour else colors.contour, style = if (isIndex) thick else thin)
                }
            }
        }

        // Bluetooth's reach around you, the beacon pulse, and the links: the only part
        // that changes every frame, cheap to draw on its own.
        Canvas(Modifier.fillMaxSize()) {
            val z = camera.zoom.floatValue
            val you = origin + camera.pan.value
            val range = RANGE_RADIUS.toPx() * z
            drawCircle(colors.rangeFill, range, you)
            drawCircle(
                colors.rangeEdge,
                range,
                you,
                style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 10f)))
            )
            val youRadius = YOU_AVATAR.toPx() / 2f
            for (wave in 0 until 2) {
                val progress = (pulse.value + wave * 0.5f) % 1f
                drawCircle(
                    colors.pulse.copy(alpha = (1f - progress) * 0.32f),
                    radius = youRadius + progress * (range - youRadius),
                    center = you,
                    style = Stroke(2.dp.toPx())
                )
            }
            // A thin line to each phone in range: a live Bluetooth link.
            peers.forEach { state ->
                if (state.reachability != PeerReachability.DIRECT) return@forEach
                val position = positions[state.peer.id]?.value ?: return@forEach
                val end = you + position * (dpPx * z)
                val alpha = when (state.signal) {
                    SignalStrength.STRONG -> 0.6f
                    SignalStrength.MEDIUM, null -> 0.42f
                    SignalStrength.WEAK -> 0.26f
                }
                drawLine(colors.pulse.copy(alpha = alpha), you, end, strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
        }

        peers.forEach { state ->
            val position = positions[state.peer.id]
            if (position != null) key(state.peer.id) {
                PeerBubble(
                    state = state,
                    selected = state.peer.id == selectedId,
                    modifier = Modifier
                        .zIndex(if (state.peer.id == selectedId) 1f else 0f)
                        .offset {
                            val point = origin + camera.pan.value + position.value * (dpPx * camera.zoom.floatValue)
                            IntOffset(
                                (point.x - BUBBLE_WIDTH.toPx() / 2f).roundToInt(),
                                (point.y - PEER_AVATAR.toPx() / 2f).roundToInt()
                            )
                        },
                    onClick = {
                        selectedId = state.peer.id
                        focusOn(state.peer.id)
                    }
                )
            }
        }

        YouMarker(
            identity = identity,
            modifier = Modifier.offset {
                val point = origin + camera.pan.value
                IntOffset(
                    (point.x - BUBBLE_WIDTH.toPx() / 2f).roundToInt(),
                    (point.y - YOU_AVATAR.toPx() / 2f).roundToInt()
                )
            }
        )

        // Back to the middle, at normal zoom, once you've wandered off. Hidden while a
        // card is open, which has its own way back.
        AnimatedVisibility(
            visible = moved && selected == null,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier.align(Alignment.BottomEnd).padding(end = 16.dp, bottom = PEEK_HEIGHT + 14.dp)
        ) {
            val label = stringResource(R.string.mesh_recenter)
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = 6.dp,
                modifier = Modifier
                    .size(46.dp)
                    .clickable(onClickLabel = label, role = Role.Button) { moveCamera(1f, Offset.Zero) }
                    .clearAndSetSemantics {
                        contentDescription = label
                        role = Role.Button
                    }
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(BeaconIcons.Locate, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                }
            }
        }

        AnimatedVisibility(
            visible = selected != null,
            enter = slideInVertically { it / 2 } + fadeIn(),
            exit = slideOutVertically { it / 2 } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = PEEK_HEIGHT + 12.dp)
        ) {
            lastSelected?.let { state ->
                PeerCard(
                    state = state,
                    onMessage = { onPeerSelected(state.peer) },
                    onClose = { selectedId = null }
                )
            }
        }
    }
}

private const val CONTOUR_CELL_DP = 16f
// The height between two contour lines: smaller means more lines.
private const val CONTOUR_STEP = 0.12f
// Fast enough to mean "throw", not just a finger lifting at the end of a careful drag.
private const val FLING_MIN_VELOCITY_DP = 300f
private const val DOUBLE_TAP_ZOOM_OUT_ABOVE = 1.9f
private const val FOCUS_ZOOM = 1.15f
private const val FOCUS_LIFT_DP = 70f

// The map's own colors, quieter than the app's, so the bubbles stand out. Theme aware.
private data class MapColors(
    val ground: Color,
    val contour: Color,
    val indexContour: Color,
    val rangeFill: Color,
    val rangeEdge: Color,
    val pulse: Color
)

@Composable
private fun mapColors(): MapColors {
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val violet = MaterialTheme.colorScheme.primary
    return if (dark) {
        MapColors(
            ground = Color(0xFF171822),
            contour = Color(0xFF8C8FB8).copy(alpha = 0.13f),
            indexContour = Color(0xFF8C8FB8).copy(alpha = 0.24f),
            rangeFill = violet.copy(alpha = 0.08f),
            rangeEdge = violet.copy(alpha = 0.45f),
            pulse = violet
        )
    } else {
        MapColors(
            ground = Color(0xFFF2F2F7),
            contour = Color(0xFF6E6A9E).copy(alpha = 0.13f),
            indexContour = Color(0xFF6E6A9E).copy(alpha = 0.24f),
            rangeFill = violet.copy(alpha = 0.06f),
            rangeEdge = violet.copy(alpha = 0.35f),
            pulse = violet
        )
    }
}

// D-114: who you tapped on the map. Name, how you're connected, their Beacon ID (so it's
// clear who this is, the same ID their You tab shows), and the way into the chat.
@Composable
private fun PeerCard(state: MeshPeerUiState, onMessage: () -> Unit, onClose: () -> Unit) {
    val context = LocalContext.current
    val ring = when (state.reachability) {
        PeerReachability.DIRECT -> AvatarRing.IN_RANGE
        PeerReachability.RECENTLY_DIRECT -> AvatarRing.RECENT
        PeerReachability.MESH_ONLY -> AvatarRing.NONE
    }
    val status = when (state.reachability) {
        PeerReachability.DIRECT -> state.signal?.let { stringResource(R.string.mesh_card_in_range_signal, signalStrengthText(it)) }
            ?: stringResource(R.string.mesh_row_in_range)
        PeerReachability.RECENTLY_DIRECT ->
            stringResource(R.string.mesh_row_last_seen, formatListTime(context, state.peer.lastSeenAt))
        PeerReachability.MESH_ONLY -> stringResource(R.string.mesh_row_via_mesh)
    }
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 10.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                RingedAvatar(state.peer.id, state.peer.displayName, size = 52.dp, ring = ring)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(state.peer.displayName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        state.signal?.let {
                            SignalBars(it, height = 11.dp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Text(
                        stringResource(R.string.mesh_card_id, beaconIdOf(state.peer.id)),
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val closeLabel = stringResource(R.string.mesh_card_close)
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .clickable(onClickLabel = closeLabel, role = Role.Button, onClick = onClose)
                        .clearAndSetSemantics {
                            contentDescription = closeLabel
                            role = Role.Button
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(BeaconIcons.Close, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                }
            }
            Spacer(Modifier.height(12.dp))
            Button(
                onClick = onMessage,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth().padding(end = 8.dp).height(46.dp)
            ) {
                Text(stringResource(R.string.mesh_card_message), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun YouMarker(identity: Identity, modifier: Modifier) {
    Column(modifier = modifier.width(BUBBLE_WIDTH), horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp) {
            Box(
                Modifier.size(YOU_AVATAR).border(3.dp, BeaconColors.InRange, CircleShape).padding(5.dp),
                contentAlignment = Alignment.Center
            ) {
                Avatar(identity.publicKey, identity.displayName, YOU_AVATAR - 10.dp)
            }
        }
        Spacer(Modifier.height(6.dp))
        NamePill(stringResource(R.string.mesh_you_label), emphasized = true)
    }
}

@Composable
private fun PeerBubble(state: MeshPeerUiState, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val palette = LocalBeaconPalette.current
    // The tapped one grows a little and gets a violet ring, matching its card.
    val scale by animateFloatAsState(if (selected) 1.14f else 1f, label = "selected")
    // A slow bob, each bubble on its own rhythm, so the map feels alive but calm.
    val period = 2600 + Math.floorMod(state.peer.id.hashCode(), 900)
    val bob = rememberInfiniteTransition(label = "bob").animateFloat(
        initialValue = -2.5f,
        targetValue = 2.5f,
        animationSpec = infiniteRepeatable(tween(period), RepeatMode.Reverse),
        label = "bob"
    )
    val status = when (state.reachability) {
        PeerReachability.DIRECT -> state.signal?.let { signalStrengthText(it) } ?: stringResource(R.string.mesh_row_in_range)
        PeerReachability.RECENTLY_DIRECT -> stringResource(R.string.mesh_section_recently_direct)
        PeerReachability.MESH_ONLY -> stringResource(R.string.mesh_row_via_mesh)
    }
    val description = state.peer.displayName + ", " + status
    Column(
        modifier = modifier
            .width(BUBBLE_WIDTH)
            .graphicsLayer {
                translationY = bob.value * density
                scaleX = scale
                scaleY = scale
            }
            .alpha(if (state.reachability == PeerReachability.DIRECT || selected) 1f else 0.82f)
            .clickable(onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
            },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surface,
                shadowElevation = if (selected) 10.dp else 6.dp,
                border = if (selected) BorderStroke(3.dp, MaterialTheme.colorScheme.primary) else null
            ) {
                Box(Modifier.size(PEER_AVATAR).padding(3.dp), contentAlignment = Alignment.Center) {
                    Avatar(state.peer.id, state.peer.displayName, PEER_AVATAR - 6.dp)
                }
            }
            when (state.reachability) {
                PeerReachability.DIRECT -> PresenceDot(
                    palette.online,
                    MaterialTheme.colorScheme.surface,
                    Modifier.align(Alignment.BottomEnd),
                    size = 16.dp
                )
                PeerReachability.MESH_ONLY -> Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .size(20.dp)
                        .background(MaterialTheme.colorScheme.surface, CircleShape)
                        .padding(2.dp)
                        .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(BeaconIcons.Mesh, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(11.dp))
                }
                PeerReachability.RECENTLY_DIRECT -> Unit
            }
        }
        Spacer(Modifier.height(5.dp))
        NamePill(state.peer.displayName, emphasized = false, signal = state.signal)
    }
}

@Composable
private fun NamePill(name: String, emphasized: Boolean, signal: SignalStrength? = null) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
        shadowElevation = 3.dp
    ) {
        Row(modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                name,
                style = MaterialTheme.typography.labelMedium,
                color = if (emphasized) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (signal != null) {
                Spacer(Modifier.width(5.dp))
                SignalBars(signal, height = 10.dp)
            }
        }
    }
}

// Like a phone's signal icon: three bars, as many filled as the signal is strong.
@Composable
private fun SignalBars(signal: SignalStrength, height: Dp) {
    val filled = when (signal) {
        SignalStrength.STRONG -> 3
        SignalStrength.MEDIUM -> 2
        SignalStrength.WEAK -> 1
    }
    val on = LocalBeaconPalette.current.online
    val off = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        for (bar in 1..3) {
            Box(
                Modifier
                    .width(3.dp)
                    .height(height * (0.4f + 0.3f * (bar - 1)))
                    .background(if (bar <= filled) on else off, RoundedCornerShape(1.dp))
            )
        }
    }
}

// The title over the map, on a fade so contour lines don't run into it, with the counts below.
// Not interactive, so drags that start under it still move the map.
@Composable
private fun MapHeader(inRange: Int, recent: Int, viaMesh: Int) {
    val ground = mapColors().ground
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Brush.verticalGradient(listOf(ground, ground.copy(alpha = 0.92f), ground.copy(alpha = 0f))))
            .padding(bottom = 18.dp)
    ) {
        TabHeader(title = stringResource(R.string.mesh_title))
        Row(modifier = Modifier.padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            CountChip(stringResource(R.string.mesh_count_in_range, inRange), dot = LocalBeaconPalette.current.online)
            CountChip(stringResource(R.string.mesh_count_recent, recent), dot = LocalBeaconPalette.current.faint)
            CountChip(stringResource(R.string.mesh_count_via_mesh, viaMesh), dot = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun CountChip(text: String, dot: Color) {
    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surface, shadowElevation = 2.dp) {
        Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(7.dp).background(dot, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

// The pull-up list: everyone on the map, grouped, for reading and tapping without
// hunting for bubbles.
@Composable
private fun PeopleTray(
    direct: List<MeshPeerUiState>,
    recent: List<MeshPeerUiState>,
    meshOnly: List<MeshPeerUiState>,
    onPeerSelected: (Peer) -> Unit
) {
    val total = direct.size + recent.size + meshOnly.size
    Column(Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(if (total == 0) R.string.mesh_empty_title else R.string.mesh_tray_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            if (total > 0) {
                Text(total.toString(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(2.dp))
        Text(
            stringResource(if (total == 0) R.string.mesh_empty_body else R.string.mesh_tray_caption),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
        Spacer(Modifier.height(8.dp))
        LazyColumn(modifier = Modifier.fillMaxWidth()) {
            if (direct.isNotEmpty()) {
                item(key = "section-direct") { SectionLabel(stringResource(R.string.mesh_section_in_range)) }
                items(direct, key = { it.peer.id }) { state -> MeshPeerRow(state, onPeerSelected) }
            }
            if (recent.isNotEmpty()) {
                item(key = "section-recent") { SectionLabel(stringResource(R.string.mesh_section_recently_direct)) }
                items(recent, key = { it.peer.id }) { state -> MeshPeerRow(state, onPeerSelected) }
            }
            if (meshOnly.isNotEmpty()) {
                item(key = "section-mesh") { SectionLabel(stringResource(R.string.mesh_section_mesh_only)) }
                items(meshOnly, key = { it.peer.id }) { state -> MeshPeerRow(state, onPeerSelected) }
            }
            item(key = "bottom-space") { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 4.dp)
    )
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
        state.signal?.let {
            Spacer(Modifier.width(8.dp))
            SignalBars(it, height = 14.dp)
        }
        Spacer(Modifier.width(8.dp))
        Icon(BeaconIcons.Chevron, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp))
    }
}
