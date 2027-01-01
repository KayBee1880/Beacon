package com.beacon.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

// D-089: Beacon's own small icon set, drawn from SVG path data, instead of adding
// material-icons-extended (D-027's original reason for text-only tabs was that one
// dependency for a handful of icons). Every icon is a 2 px rounded stroke on a 24 grid,
// so they read as one family; Icon() tints them with the current content color.
object BeaconIcons {
    val Back by lazy { stroke("Back", "M15 18l-6-6 6-6") }
    val Plus by lazy { stroke("Plus", "M12 5v14M5 12h14") }
    val Send by lazy { stroke("Send", "M5 12h14M13 6l6 6-6 6", width = 2.4f) }
    val Chats by lazy { stroke("Chats", "M4 5h16v11H9l-5 4z") }
    val Mesh by lazy {
        stroke(
            "Mesh",
            "M3 6a2 2 0 1 0 4 0a2 2 0 1 0-4 0z",
            "M17 6a2 2 0 1 0 4 0a2 2 0 1 0-4 0z",
            "M10 18a2 2 0 1 0 4 0a2 2 0 1 0-4 0z",
            "M7 6h10M6 8l5 8M18 8l-5 8"
        )
    }
    val You by lazy { stroke("You", "M8 8a4 4 0 1 0 8 0a4 4 0 1 0-8 0z", "M4 21a8 8 0 0 1 16 0") }
    val Lock by lazy {
        stroke(
            "Lock",
            "M7 11h10a2 2 0 0 1 2 2v6a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2v-6a2 2 0 0 1 2-2z",
            "M8 11V7a4 4 0 0 1 8 0v4"
        )
    }
    val Image by lazy {
        stroke(
            "Image",
            "M5 4h14a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z",
            "M7 10a2 2 0 1 0 4 0a2 2 0 1 0-4 0z",
            "M21 17l-5-5-9 8"
        )
    }
    val File by lazy { stroke("File", "M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8z", "M14 3v5h5") }
    val Tick by lazy { stroke("Tick", "M5 12.5l4.5 4.5L19 7", width = 2.4f) }
    val DoubleTick by lazy {
        stroke("DoubleTick", "M2 9l4 4 8-10M11 12l1 1 8-10", width = 2.6f, viewportWidth = 28f, viewportHeight = 16f)
    }
    val Clock by lazy { stroke("Clock", "M3 12a9 9 0 1 0 18 0a9 9 0 1 0-18 0z", "M12 7v5l3 2") }
    val Alert by lazy { stroke("Alert", "M3 12a9 9 0 1 0 18 0a9 9 0 1 0-18 0z", "M12 8v5M12 16v.01", width = 2.2f) }
    val Pulse by lazy { stroke("Pulse", "M3 12h4l3-8 4 16 3-8h4") }
    val Retry by lazy { stroke("Retry", "M20 12a8 8 0 1 1-2.3-5.6M20 4v5h-5") }
    val Chevron by lazy { stroke("Chevron", "M9 6l6 6-6 6") }
    // D-114: closes the Mesh map's person card.
    val Close by lazy { stroke("Close", "M6 6l12 12M18 6L6 18") }
    // D-114: the Mesh map's "back to you" button.
    val Locate by lazy { stroke("Locate", "M8 12a4 4 0 1 0 8 0a4 4 0 1 0-8 0z", "M12 2v4M12 18v4M2 12h4M18 12h4") }
    val Broadcast by lazy {
        stroke(
            "Broadcast",
            "M10 12a2 2 0 1 0 4 0a2 2 0 1 0-4 0z",
            "M16.2 7.8a6 6 0 0 1 0 8.4M7.8 16.2a6 6 0 0 1 0-8.4M19 5a10 10 0 0 1 0 14M5 19A10 10 0 0 1 5 5"
        )
    }
    val Relay by lazy {
        stroke("Relay", "M4 7h12l-3-3M20 17H8l3 3")
    }
    val QrCode by lazy {
        stroke(
            "QrCode",
            "M4 4h6v6H4z",
            "M14 4h6v6h-6z",
            "M4 14h6v6H4z",
            "M14 14h3v3h-3zM20 14v.01M17 20h3v-3M14 20v.01"
        )
    }
    val AddPerson by lazy {
        stroke("AddPerson", "M5 8a4 4 0 1 0 8 0a4 4 0 1 0-8 0z", "M2 21a7 7 0 0 1 12.5-4.3", "M19 14v6M16 17h6")
    }
    val Scan by lazy {
        stroke(
            "Scan",
            "M4 8V5a1 1 0 0 1 1-1h3M16 4h3a1 1 0 0 1 1 1v3M20 16v3a1 1 0 0 1-1 1h-3M8 20H5a1 1 0 0 1-1-1v-3",
            "M4 12h16"
        )
    }
    val Share by lazy { stroke("Share", "M12 15V3M7 8l5-5 5 5", "M5 13v6a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-6") }
    // D-115: voice notes. The mic replaces the send button while the message box is
    // empty; play and pause sit in a voice note's bubble; the bin cancels a locked
    // recording, and the up chevron points at the lock while one is held.
    val Mic by lazy { stroke("Mic", "M9 6a3 3 0 0 1 6 0v5a3 3 0 0 1-6 0z", "M5.5 11a6.5 6.5 0 0 0 13 0M12 17.5V21") }
    val Play by lazy { stroke("Play", "M8 5.5v13l10.5-6.5z") }
    val Pause by lazy { stroke("Pause", "M9 5.5v13M15 5.5v13", width = 2.6f) }
    val Trash by lazy { stroke("Trash", "M4 7h16M10 11v6M14 11v6", "M6 7l1 13h10l1-13M9 7V4h6v3") }
    val ChevronUp by lazy { stroke("ChevronUp", "M6 15l6-6 6 6") }
    // D-121: a circle with a slash, for Block and the Blocked people list.
    val Block by lazy { stroke("Block", "M3 12a9 9 0 1 0 18 0a9 9 0 1 0-18 0z", "M5.6 5.6l12.8 12.8") }
    val Copy by lazy { stroke("Copy", "M10 9h9a1 1 0 0 1 1 1v9a1 1 0 0 1-1 1h-9a1 1 0 0 1-1-1v-9a1 1 0 0 1 1-1z", "M5 15V5a1 1 0 0 1 1-1h10") }
}

private fun stroke(
    name: String,
    vararg paths: String,
    width: Float = 2f,
    viewportWidth: Float = 24f,
    viewportHeight: Float = 24f
): ImageVector {
    val builder = ImageVector.Builder(
        name = name,
        defaultWidth = viewportWidth.dp,
        defaultHeight = viewportHeight.dp,
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight
    )
    paths.forEach { path ->
        builder.addPath(
            pathData = addPathNodes(path),
            fill = null,
            stroke = SolidColor(Color.Black),
            strokeLineWidth = width,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round
        )
    }
    return builder.build()
}
