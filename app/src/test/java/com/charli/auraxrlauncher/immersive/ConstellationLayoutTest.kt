package com.charli.auraxrlauncher.immersive

import com.charli.auraxrlauncher.immersive.spatial.ConstellationLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ConstellationLayoutTest {

    @Test
    fun mainGridPlacesBubblesOnSphericalArc() {
        val slots = ConstellationLayout.mainGridSlots(18)
        assertEquals(18, slots.size)
        for (slot in slots) {
            val dist = slot.pose.position.length()
            assertEquals(ConstellationLayout.MAIN_RADIUS_M, dist, 0.002f)
            assertTrue("Bubble must sit in front of user (-Z)", slot.pose.position.z < 0f)
        }
        // Horizontal symmetry between first and last item in top row.
        val left = slots[0].pose.position
        val right = slots[5].pose.position
        assertEquals(-left.x, right.x, 0.002f)
        assertEquals(left.y, right.y, 0.002f)
        assertEquals(left.z, right.z, 0.002f)
    }

    @Test
    fun activeHaloSitsAboveMainGridAndCloser() {
        val main = ConstellationLayout.mainGridSlots(18)
        val halo = ConstellationLayout.activeHaloSlots(6)
        assertEquals(6, halo.size)
        val maxMainY = main.maxOf { it.pose.position.y }
        val minHaloY = halo.minOf { it.pose.position.y }
        assertTrue("Halo should float above main constellation", minHaloY > maxMainY)
        for (slot in halo) {
            assertEquals(ConstellationLayout.HALO_RADIUS_M, slot.pose.position.length(), 0.002f)
            assertTrue(slot.isActiveHalo)
        }
    }

    @Test
    fun paginationHandlesFullAndPartialPages() {
        val items = (1..40).toList()
        assertEquals(3, ConstellationLayout.pageCount(items.size))
        assertEquals(18, ConstellationLayout.pageSlice(items, 0).size)
        assertEquals(18, ConstellationLayout.pageSlice(items, 1).size)
        assertEquals(4, ConstellationLayout.pageSlice(items, 2).size)
        assertEquals(1, ConstellationLayout.pageCount(0))
        assertTrue(ConstellationLayout.pageSlice(emptyList<Int>(), 0).isEmpty())
    }

    @Test
    fun controlPillSitsBelowEyeLevel() {
        val pill = ConstellationLayout.controlPillPose()
        assertTrue(pill.position.y < -0.3f)
        assertTrue(pill.position.z < -0.5f)
        assertTrue(abs(pill.position.x) < 0.001f)
    }
}
