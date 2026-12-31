package com.beacon

import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.random.Random

// D-114: the Mesh map's background, contour lines like a hiking map's, made up from a
// fixed seed. A made-up street map could be mistaken for a real one; contours read as a
// design, and are honest that nothing on this screen is geography (D-050). Pure, so
// MeshContoursTest can check it.

// A rise (or dip, when height is negative) in the made-up ground, in dp from you.
data class Hill(val x: Float, val y: Float, val radius: Float, val height: Float)

// One contour height's lines as separate segments, x1, y1, x2, y2 in dp, four floats each.
// Every fourth is an index contour, drawn a little stronger, as on real maps.
class ContourLevel(val isIndex: Boolean, val segments: FloatArray)

// Around you the ground flattens out into a clearing, so no lines run under you or the
// phones in range.
internal const val CLEARING_INNER_DP = 170f
internal const val CLEARING_OUTER_DP = 460f

fun makeHills(seed: Long, extentDp: Float, count: Int = 18): List<Hill> {
    val random = Random(seed)
    fun between(from: Float, to: Float) = from + random.nextFloat() * (to - from)
    return (0 until count).map {
        Hill(
            x = between(-extentDp, extentDp),
            y = between(-extentDp, extentDp),
            radius = between(130f, 360f),
            height = between(0.5f, 1.4f) * if (random.nextBoolean()) 1f else -1f
        )
    }
}

fun terrainHeight(x: Float, y: Float, hills: List<Hill>): Float {
    var height = 0f
    for (hill in hills) {
        val dx = x - hill.x
        val dy = y - hill.y
        height += hill.height * exp(-(dx * dx + dy * dy) / (2f * hill.radius * hill.radius))
    }
    return height * clearing(hypot(x, y))
}

// 0 at you, 1 from CLEARING_OUTER_DP out, smooth in between.
private fun clearing(distance: Float): Float {
    val t = ((distance - CLEARING_INNER_DP) / (CLEARING_OUTER_DP - CLEARING_INNER_DP)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/**
 * Marching squares: samples [height] on a grid of [cellDp] squares over the map and, for
 * each contour height, joins the points where the ground crosses it. Heights are spaced
 * [stepHeight] apart and offset by half a step, so the flat clearing (height 0) never
 * gets a line.
 */
fun buildContours(extentDp: Float, cellDp: Float, stepHeight: Float, height: (Float, Float) -> Float): List<ContourLevel> {
    val nodes = (2 * extentDp / cellDp).toInt() + 1
    val values = FloatArray(nodes * nodes)
    var min = Float.MAX_VALUE
    var max = -Float.MAX_VALUE
    for (row in 0 until nodes) for (col in 0 until nodes) {
        val v = height(-extentDp + col * cellDp, -extentDp + row * cellDp)
        values[row * nodes + col] = v
        if (v < min) min = v
        if (v > max) max = v
    }
    if (min >= max) return emptyList()

    val levels = mutableListOf<ContourLevel>()
    var index = floor(min / stepHeight - 0.5f).toInt()
    while (true) {
        val level = (index + 0.5f) * stepHeight
        if (level > max) break
        if (level > min) {
            val segments = contourSegments(values, nodes, extentDp, cellDp, level)
            if (segments.isNotEmpty()) levels.add(ContourLevel(isIndex = Math.floorMod(index, 4) == 0, segments = segments))
        }
        index++
    }
    return levels
}

private fun contourSegments(values: FloatArray, nodes: Int, extentDp: Float, cellDp: Float, level: Float): FloatArray {
    val out = ArrayList<Float>()
    for (row in 0 until nodes - 1) for (col in 0 until nodes - 1) {
        // Corners: a top left, b top right, c bottom right, d bottom left.
        val a = values[row * nodes + col]
        val b = values[row * nodes + col + 1]
        val c = values[(row + 1) * nodes + col + 1]
        val d = values[(row + 1) * nodes + col]
        val case = (if (a > level) 8 else 0) or (if (b > level) 4 else 0) or (if (c > level) 2 else 0) or (if (d > level) 1 else 0)
        if (case == 0 || case == 15) continue

        val x0 = -extentDp + col * cellDp
        val y0 = -extentDp + row * cellDp
        fun t(v1: Float, v2: Float) = (level - v1) / (v2 - v1)
        // Where the level crosses each edge of this cell.
        val top = floatArrayOf(x0 + t(a, b) * cellDp, y0)
        val right = floatArrayOf(x0 + cellDp, y0 + t(b, c) * cellDp)
        val bottom = floatArrayOf(x0 + t(d, c) * cellDp, y0 + cellDp)
        val left = floatArrayOf(x0, y0 + t(a, d) * cellDp)
        fun add(p: FloatArray, q: FloatArray) {
            out.add(p[0]); out.add(p[1]); out.add(q[0]); out.add(q[1])
        }
        val centreAbove = (a + b + c + d) / 4f > level
        when (case) {
            1, 14 -> add(left, bottom)
            2, 13 -> add(bottom, right)
            3, 12 -> add(left, right)
            4, 11 -> add(top, right)
            6, 9 -> add(top, bottom)
            7, 8 -> add(top, left)
            // Saddles: two lines through one cell, paired by which way the centre falls.
            5 -> if (centreAbove) { add(top, left); add(bottom, right) } else { add(top, right); add(left, bottom) }
            10 -> if (centreAbove) { add(top, right); add(left, bottom) } else { add(top, left); add(bottom, right) }
        }
    }
    return out.toFloatArray()
}
