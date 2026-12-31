package com.charli.auraxrlauncher.immersive.spatial

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

class PuckLaserMathTest {

    private fun rotZ(deg: Float): Quat {
        val h = Math.toRadians(deg.toDouble()).toFloat() * 0.5f
        return Quat(0f, 0f, sin(h), cos(h))
    }

    @Test
    fun calibrate_setsCurrentHeadingStraightAhead() {
        val cal = PuckLaserCalibration(smoothAlpha = 1.0f)
        // Rotate puck 45 deg clockwise (around +Z -> negative yaw in ENU)
        val q0 = rotZ(-45f)
        val dir0 = cal.update(q0)
        assertEquals(0f, dir0.x, 1e-4f)
        assertEquals(0f, dir0.y, 1e-4f)
        assertEquals(-1f, dir0.z, 1e-4f)

        // Turn puck 90 deg further right -> should aim along +X
        val qRight = rotZ(-135f)
        val dirRight = cal.update(qRight)
        assertEquals(1f, dirRight.x, 1e-3f)
        assertEquals(0f, dirRight.y, 1e-3f)
        assertTrue(abs(dirRight.z) < 1e-3f)
    }

    @Test
    fun orientationFromMinusZ_handlesForwardRightAndAntiparallel() {
        val qFwd = PuckLaserMath.orientationFromMinusZ(Vec3(0f, 0f, -1f))
        val outFwd = qFwd.rotate(Vec3(0f, 0f, -1f))
        assertEquals(0f, outFwd.x, 1e-4f)
        assertEquals(-1f, outFwd.z, 1e-4f)

        val qRight = PuckLaserMath.orientationFromMinusZ(Vec3(1f, 0f, 0f))
        val outRight = qRight.rotate(Vec3(0f, 0f, -1f))
        assertEquals(1f, outRight.x, 1e-4f)
        assertEquals(0f, outRight.z, 1e-4f)

        val qBack = PuckLaserMath.orientationFromMinusZ(Vec3(0f, 0f, 1f))
        val outBack = qBack.rotate(Vec3(0f, 0f, -1f))
        assertEquals(0f, outBack.x, 1e-4f)
        assertEquals(1f, outBack.z, 1e-4f)
    }

    @Test
    fun findClosestOrbHit_returnsNearestIntersectedTarget() {
        val origin = Vec3(0f, 0f, 0f)
        val dir = Vec3(0f, 0f, -1f)
        val targets = listOf(
            LaserTarget("far", Vec3(0f, 0f, -1.5f), radius = 0.088f),
            LaserTarget("near", Vec3(0.02f, 0f, -0.72f), radius = 0.088f),
            LaserTarget("side", Vec3(0.6f, 0f, -0.72f), radius = 0.088f),
        )
        val hit = PuckLaserMath.findClosestOrbHit(origin, dir, targets)
        assertNotNull(hit)
        assertEquals("near", hit!!.targetId)
        assertTrue(hit.distanceM < 0.72f)

        val miss = PuckLaserMath.raySphereHit(origin, Vec3(1f, 0f, 0f), Vec3(0f, 0f, -0.72f), 0.088f)
        assertNull(miss)
    }
}
