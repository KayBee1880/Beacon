package com.beacon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sqrt

// D-114: the Mesh map's contour lines. They trace the made-up ground correctly, never
// run through the clearing around you, and come out the same every time.
class MeshContoursTest {

    private fun points(level: ContourLevel): List<Pair<Float, Float>> =
        (level.segments.indices step 2).map { level.segments[it] to level.segments[it + 1] }

    @Test
    fun `a single round hill gives round contours at the right distance`() {
        // Height exp(-r²/2σ²) with σ = 100: the 0.5 contour is at r = σ·sqrt(2·ln 2) ≈ 117.7.
        val contours = buildContours(extentDp = 300f, cellDp = 5f, stepHeight = 1f) { x, y ->
            exp(-(x * x + y * y) / (2f * 100f * 100f))
        }
        assertEquals(1, contours.size)
        val expected = 100f * sqrt(2f * kotlin.math.ln(2f))
        points(contours.single()).forEach { (x, y) ->
            assertTrue("point at ${hypot(x, y)} not near $expected", abs(hypot(x, y) - expected) < 2f)
        }
    }

    @Test
    fun `no contour runs through the clearing around you`() {
        val hills = makeHills(seed = 20261231L, extentDp = 1000f)
        val contours = buildContours(1000f, 16f, 0.12f) { x, y -> terrainHeight(x, y, hills) }
        assertTrue(contours.isNotEmpty())
        contours.forEach { level ->
            points(level).forEach { (x, y) -> assertTrue(hypot(x, y) > CLEARING_INNER_DP - 16f) }
        }
    }

    @Test
    fun `the same seed always draws the same map`() {
        val first = makeHills(7L, 1000f)
        val second = makeHills(7L, 1000f)
        assertEquals(first, second)
        val a = buildContours(1000f, 40f, 0.2f) { x, y -> terrainHeight(x, y, first) }
        val b = buildContours(1000f, 40f, 0.2f) { x, y -> terrainHeight(x, y, second) }
        assertEquals(a.map { it.segments.toList() }, b.map { it.segments.toList() })
    }

    @Test
    fun `flat ground has no contours`() {
        assertTrue(buildContours(200f, 20f, 0.1f) { _, _ -> 0.3f }.isEmpty())
    }
}
