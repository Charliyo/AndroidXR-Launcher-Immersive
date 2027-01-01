package com.charli.auraxrlauncher.immersive

import com.charli.auraxrlauncher.immersive.spatial.ConstellationLayout
import com.charli.auraxrlauncher.immersive.spatial.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConstellationLayoutTest {

    @Test
    fun surroundSlotsFillAll360DegreesWithProperRadii() {
        val slots = ConstellationLayout.surroundSlots(ConstellationLayout.ITEMS_PER_PAGE)
        assertEquals(32, slots.size)

        val front = slots.count { it.pose.position.z < -0.25f }
        val back = slots.count { it.pose.position.z > 0.25f }
        val left = slots.count { it.pose.position.x < -0.25f }
        val right = slots.count { it.pose.position.x > 0.25f }

        assertTrue("Expected orbs in front, got $front", front >= 6)
        assertTrue("Expected orbs behind, got $back", back >= 6)
        assertTrue("Expected orbs on left, got $left", left >= 6)
        assertTrue("Expected orbs on right, got $right", right >= 6)

        for (slot in slots) {
            val expectedRadius = when (slot.ringIndex) {
                0 -> ConstellationLayout.EQUATOR_RADIUS_M
                else -> ConstellationLayout.UPPER_RADIUS_M
            }
            assertEquals(expectedRadius, slot.pose.position.length(), 0.002f)
        }
    }

    @Test
    fun allOrbPairsMaintainMinimumClearance() {
        val allSlots = ConstellationLayout.surroundSlots(ConstellationLayout.ITEMS_PER_PAGE) +
            ConstellationLayout.utilityOrbSlots()
        var minDist = Float.MAX_VALUE
        for (i in allSlots.indices) {
            for (j in i + 1 until allSlots.size) {
                val d = allSlots[i].pose.position.distanceTo(allSlots[j].pose.position)
                if (d < minDist) minDist = d
            }
        }
        assertTrue("Expected >= 0.20m chord clearance, got $minDist", minDist >= 0.20f)
    }

    @Test
    fun sphericalPoseFacesInwardAcrossAllAzimuthsAndElevations() {
        val azimuths = floatArrayOf(0f, 30f, 90f, 135f, 180f, -135f, -90f, -30f)
        val elevations = floatArrayOf(-40f, -22f, 0f, 24f)
        for (az in azimuths) {
            for (el in elevations) {
                val pose = ConstellationLayout.sphericalPose(0.75f, az, el)
                val forward = pose.rotation.rotate(Vec3(0f, 0f, 1f)).normalized()
                val toOrigin = (pose.position * -1f).normalized()
                val dot = forward.dot(toOrigin)
                assertTrue(
                    "Pose (az=$az, el=$el) forward=$forward should point toOrigin=$toOrigin (dot=$dot)",
                    dot > 0.999f,
                )
            }
        }
    }

    @Test
    fun utilityOrbsSitBelowFrontAtArmReach() {
        val utility = ConstellationLayout.utilityOrbSlots()
        assertEquals(6, utility.size)
        for (slot in utility) {
            assertTrue(slot.isUtilityOrb)
            assertEquals(ConstellationLayout.UTILITY_RADIUS_M, slot.pose.position.length(), 0.002f)
            assertTrue("Utility orbs must sit below eye level", slot.pose.position.y < -0.35f)
            assertTrue("Utility orbs must sit in front", slot.pose.position.z < -0.20f)
        }
    }

    @Test
    fun paginationHandlesFullAndPartialLayers() {
        val items = (1..70).toList()
        assertEquals(3, ConstellationLayout.pageCount(items.size))
        assertEquals(32, ConstellationLayout.pageSlice(items, 0).size)
        assertEquals(32, ConstellationLayout.pageSlice(items, 1).size)
        assertEquals(6, ConstellationLayout.pageSlice(items, 2).size)
        assertEquals(1, ConstellationLayout.pageCount(0))
        assertTrue(ConstellationLayout.pageSlice(emptyList<Int>(), 0).isEmpty())
    }
}
