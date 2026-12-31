package com.beacon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

// D-114: the Mesh map's layout. Distance means how you're connected, people keep their
// place as others come and go, and nobody sits on top of anybody else.
class MeshLayoutTest {

    private fun distance(p: MeshPoint) = hypot(p.x, p.y)
    private fun apart(a: MeshPoint, b: MeshPoint) = hypot(a.x - b.x, a.y - b.y)

    @Test
    fun `in range sits closer than recently nearby, which sits closer than via mesh`() {
        val layout = layoutMesh(
            listOf(
                MeshNode("ama", MeshRing.IN_RANGE, SignalStrength.WEAK),
                MeshNode("esi", MeshRing.RECENT, null),
                MeshNode("kofi", MeshRing.VIA_MESH, null)
            )
        )
        assertTrue(distance(layout.getValue("ama")) < distance(layout.getValue("esi")))
        assertTrue(distance(layout.getValue("esi")) < distance(layout.getValue("kofi")))
    }

    @Test
    fun `a stronger signal sits closer`() {
        val layout = layoutMesh(
            listOf(
                MeshNode("strong", MeshRing.IN_RANGE, SignalStrength.STRONG),
                MeshNode("medium", MeshRing.IN_RANGE, SignalStrength.MEDIUM),
                MeshNode("weak", MeshRing.IN_RANGE, SignalStrength.WEAK)
            )
        )
        assertTrue(distance(layout.getValue("strong")) < distance(layout.getValue("medium")))
        assertTrue(distance(layout.getValue("medium")) < distance(layout.getValue("weak")))
    }

    @Test
    fun `the same people always get the same places`() {
        val nodes = listOf(MeshNode("ama", MeshRing.IN_RANGE, SignalStrength.STRONG), MeshNode("kofi", MeshRing.VIA_MESH, null))
        assertEquals(layoutMesh(nodes), layoutMesh(nodes.reversed()))
    }

    @Test
    fun `someone arriving on another ring moves nobody`() {
        val before = layoutMesh(listOf(MeshNode("ama", MeshRing.IN_RANGE, SignalStrength.STRONG)))
        val after = layoutMesh(
            listOf(MeshNode("ama", MeshRing.IN_RANGE, SignalStrength.STRONG), MeshNode("kofi", MeshRing.VIA_MESH, null))
        )
        assertEquals(before.getValue("ama"), after.getValue("ama"))
    }

    @Test
    fun `people on one ring never overlap, even a crowd`() {
        val crowd = (1..20).map { MeshNode("peer-$it", MeshRing.VIA_MESH, null) }
        val layout = layoutMesh(crowd)
        assertEquals(20, layout.size)
        val points = layout.values.toList()
        for (i in points.indices) for (j in i + 1 until points.size) {
            assertTrue("peers $i and $j overlap", apart(points[i], points[j]) > 60f)
        }
    }
}
