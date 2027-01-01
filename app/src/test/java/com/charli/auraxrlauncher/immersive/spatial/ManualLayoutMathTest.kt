package com.charli.auraxrlauncher.immersive.spatial

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ManualLayoutMathTest {

    @Test
    fun positionToSpherical_roundTripsWithConstellationSphericalPose() {
        val azimuths = floatArrayOf(0f, 45f, -45f, 120f, -120f, 180f)
        val elevations = floatArrayOf(-30f, 0f, 30f)
        val radius = 1.15f

        for (az in azimuths) {
            for (el in elevations) {
                val pose = ConstellationLayout.sphericalPose(radius, az, el)
                val (gotAz, gotEl, gotR) = ManualLayoutMath.positionToSpherical(pose.position)
                val azDiff = abs(ManualLayoutMath.wrapSigned180(gotAz - az))
                assertTrue("az=$az got=$gotAz diff=$azDiff", azDiff < 0.05f)
                assertEquals(el, gotEl, 0.05f)
                assertEquals(radius, gotR, 0.005f)
            }
        }
    }

    @Test
    fun nudgeFunctionsClampWithinBounds() {
        val base = ManualOrbTransform(azimuthDeg = 175f, elevationDeg = 60f, radiusM = 0.40f, scale = 2.2f, orderIndex = 3)

        val closer = ManualLayoutMath.nudgeRadius(base, -0.50f)
        assertEquals(ManualLayoutMath.MIN_RADIUS_M, closer.radiusM, 1e-4f)

        val further = ManualLayoutMath.nudgeRadius(base, 5.0f)
        assertEquals(ManualLayoutMath.MAX_RADIUS_M, further.radiusM, 1e-4f)

        val bigger = ManualLayoutMath.nudgeScale(base, 2.0f)
        assertEquals(ManualLayoutMath.MAX_SCALE, bigger.scale, 1e-4f)

        val smaller = ManualLayoutMath.nudgeScale(base, 0.1f)
        assertEquals(ManualLayoutMath.MIN_SCALE, smaller.scale, 1e-4f)

        val turned = ManualLayoutMath.nudgeAngles(base, 20f, 20f)
        assertEquals(-165f, turned.azimuthDeg, 1e-3f)
        assertEquals(ManualLayoutMath.MAX_ELEV_DEG, turned.elevationDeg, 1e-3f)
    }

    @Test
    fun moveAlongRay_updatesAnglesWhilePreservingRadiusScaleAndOrder() {
        val t = ManualOrbTransform(azimuthDeg = 0f, elevationDeg = 0f, radiusM = 1.0f, scale = 1.4f, orderIndex = 7)
        val moved = ManualLayoutMath.moveAlongRay(t, origin = Vec3(0f, 0f, 0f), dir = Vec3(1f, 0f, 0f))
        assertEquals(90f, moved.azimuthDeg, 0.1f)
        assertEquals(0f, moved.elevationDeg, 0.1f)
        assertEquals(1.0f, moved.radiusM, 1e-4f)
        assertEquals(1.4f, moved.scale, 1e-4f)
        assertEquals(7, moved.orderIndex)
    }

    @Test
    fun swapOrbs_swapsPositionAndOrderPreservingScale() {
        val map = mapOf(
            "com.a" to ManualOrbTransform(0f, 0f, 0.72f, scale = 1.5f, orderIndex = 0),
            "com.b" to ManualOrbTransform(90f, 24f, 1.25f, scale = 0.8f, orderIndex = 1),
        )
        val swapped = ManualLayoutMath.swapOrbs(map, "com.a", "com.b")
        assertEquals(90f, swapped.getValue("com.a").azimuthDeg, 1e-4f)
        assertEquals(24f, swapped.getValue("com.a").elevationDeg, 1e-4f)
        assertEquals(1.25f, swapped.getValue("com.a").radiusM, 1e-4f)
        assertEquals(1, swapped.getValue("com.a").orderIndex)
        assertEquals(1.5f, swapped.getValue("com.a").scale, 1e-4f)

        assertEquals(0f, swapped.getValue("com.b").azimuthDeg, 1e-4f)
        assertEquals(0f, swapped.getValue("com.b").elevationDeg, 1e-4f)
        assertEquals(0.72f, swapped.getValue("com.b").radiusM, 1e-4f)
        assertEquals(0, swapped.getValue("com.b").orderIndex)
        assertEquals(0.8f, swapped.getValue("com.b").scale, 1e-4f)
    }

    @Test
    fun seedMissingApps_preservesCustomTransformsAndAddsNewApps() {
        val customA = ManualOrbTransform(-42f, 12f, 1.5f, scale = 1.6f, orderIndex = 0)
        val existing = mapOf("com.a" to customA)
        val seeded = ManualLayoutMath.seedMissingApps(existing, listOf("com.a", "com.b", "com.c"))

        assertEquals(3, seeded.size)
        assertEquals(customA, seeded["com.a"])
        assertEquals(1, seeded.getValue("com.b").orderIndex)
        assertEquals(2, seeded.getValue("com.c").orderIndex)
    }

    @Test
    fun serializeAndDeserialize_roundTripExactValues() {
        val original = mapOf(
            "com.example.one" to ManualOrbTransform(-35.5f, 18.25f, 1.42f, scale = 1.35f, orderIndex = 0),
            "com.example.two" to ManualOrbTransform(112.0f, -20.0f, 0.68f, scale = 0.75f, orderIndex = 4),
        )
        val raw = ManualLayoutMath.serialize(original)
        val parsed = ManualLayoutMath.deserialize(raw)
        assertEquals(original, parsed)
        assertTrue(ManualLayoutMath.deserialize("").isEmpty())
    }
}
