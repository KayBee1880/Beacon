package com.beacon

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

// D-114: where each person sits on the Mesh map, in dp from you at the centre. Not where
// anyone is (Beacon never knows that, D-050): distance means how you're connected. In
// range sits closest, nearer the stronger the signal; recently nearby further out; known
// only through the mesh furthest. Pure, so MeshLayoutTest can check it.

enum class MeshRing { IN_RANGE, RECENT, VIA_MESH }

data class MeshNode(val id: String, val ring: MeshRing, val signal: SignalStrength?)

data class MeshPoint(val x: Float, val y: Float)

// Each person's direction comes from their id alone, so they stay put as others come and
// go; only crowding nudges them. Kept apart by at least this much along their ring, about
// one bubble and its name.
internal const val MESH_BUBBLE_SPACING_DP = 86f

internal fun meshRadius(node: MeshNode): Float {
    // A little spread by id on the outer rings, so they don't read as perfect circles.
    val spread = Math.floorMod(node.id.hashCode() / 7, 37).toFloat()
    return when (node.ring) {
        MeshRing.IN_RANGE -> when (node.signal) {
            SignalStrength.STRONG -> 100f
            SignalStrength.MEDIUM, null -> 150f
            SignalStrength.WEAK -> 200f
        }
        MeshRing.RECENT -> 290f + spread
        MeshRing.VIA_MESH -> 400f + spread * 1.5f
    }
}

// The ring's typical radius, which sets how far apart its people must be.
private fun ringRadius(ring: MeshRing): Float = when (ring) {
    MeshRing.IN_RANGE -> 150f
    MeshRing.RECENT -> 300f
    MeshRing.VIA_MESH -> 420f
}

internal fun hashAngle(id: String): Double = Math.floorMod(id.hashCode(), 3600) / 3600.0 * 2 * PI

fun layoutMesh(nodes: List<MeshNode>): Map<String, MeshPoint> {
    val positions = mutableMapOf<String, MeshPoint>()
    for (ring in MeshRing.entries) {
        val inRing = nodes.filter { it.ring == ring }.sortedWith(compareBy({ hashAngle(it.id) }, { it.id }))
        if (inRing.isEmpty()) continue
        val count = inRing.size
        val fullTurn = 2 * PI
        val minSeparation = minOf(MESH_BUBBLE_SPACING_DP / ringRadius(ring).toDouble(), fullTurn / count)

        val angles = inRing.map { hashAngle(it.id) }.toMutableList()
        for (i in 1 until count) {
            if (angles[i] < angles[i - 1] + minSeparation) angles[i] = angles[i - 1] + minSeparation
        }
        // Pushed all the way round into the first one: too crowded for their own
        // directions, so spread evenly from where the first sits.
        if (count > 1 && angles.last() - angles.first() > fullTurn - minSeparation) {
            for (i in 0 until count) angles[i] = angles[0] + i * fullTurn / count
        }

        inRing.forEachIndexed { i, node ->
            val radius = meshRadius(node)
            positions[node.id] = MeshPoint((radius * cos(angles[i])).toFloat(), (radius * sin(angles[i])).toFloat())
        }
    }
    return positions
}
