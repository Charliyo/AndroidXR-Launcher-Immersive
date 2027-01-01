package com.charli.auraxrlauncher.immersive.spatial

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)
    operator fun times(scalar: Float): Vec3 = Vec3(x * scalar, y * scalar, z * scalar)
    fun length(): Float = sqrt(x * x + y * y + z * z)
    fun distanceTo(other: Vec3): Float = (this - other).length()
    fun normalized(): Vec3 {
        val len = length()
        return if (len < 1e-6f) Vec3(0f, 0f, 0f) else Vec3(x / len, y / len, z / len)
    }
    fun dot(other: Vec3): Float = x * other.x + y * other.y + z * other.z
}

data class Quat(val x: Float, val y: Float, val z: Float, val w: Float) {
    /** Rotates vector [v] by this quaternion. */
    fun rotate(v: Vec3): Vec3 {
        val qx = x; val qy = y; val qz = z; val qw = w
        val ix = qw * v.x + qy * v.z - qz * v.y
        val iy = qw * v.y + qz * v.x - qx * v.z
        val iz = qw * v.z + qx * v.y - qy * v.x
        val iw = -qx * v.x - qy * v.y - qz * v.z
        return Vec3(
            ix * qw + iw * -qx + iy * -qz - iz * -qy,
            iy * qw + iw * -qy + iz * -qx - ix * -qz,
            iz * qw + iw * -qz + ix * -qy - iy * -qx,
        )
    }
}

data class SpatialPose(val position: Vec3, val rotation: Quat)

data class ConstellationSlot(
    val indexInPage: Int,
    val ringIndex: Int,
    val slotInRing: Int,
    val azimuthDeg: Float,
    val elevationDeg: Float,
    val isUtilityOrb: Boolean,
    val pose: SpatialPose,
)

/**
 * Pure-Kotlin 360-degree room-scale geodesic bubble layout surrounding the user at arm's reach.
 *
 * Right-handed Android XR coordinates (origin at user head/reference):
 * - `-Z` is straight ahead (`azimuthDeg = 0`)
 * - `+X` is right (`azimuthDeg = +90`)
 * - `+Z` is directly behind (`azimuthDeg = 180`)
 * - `+Y` is up (`elevationDeg > 0`)
 *
 * Staggered latitude rings give 32 surrounding app bubbles per layer:
 * - Equator (`0 deg`, `r = 0.72 m`): 12 orbs every `30 deg` (`0, 30, ..., 330`).
 * - Upper (`+24 deg`, `r = 0.76 m`): 10 orbs every `36 deg`, staggered `+18 deg`.
 * - Lower (`-22 deg`, `r = 0.76 m`): 10 orbs every `36 deg`, staggered `+18 deg`.
 * Plus 6 pokeable 3D utility orbs (`VR/MR`, `Recenter`, `Layer`, `Sort`, `Quick Set`, `Close All`) at `-40 deg`, `r = 0.64 m`.
 */
object ConstellationLayout {
    const val EQUATOR_COUNT = 12
    const val EQUATOR_RADIUS_M = 0.72f
    const val EQUATOR_ELEV_DEG = 0f

    const val UPPER_COUNT = 10
    const val UPPER_RADIUS_M = 0.76f
    const val UPPER_ELEV_DEG = 24f
    const val UPPER_STAGGER_DEG = 18f

    const val LOWER_COUNT = 10
    const val LOWER_RADIUS_M = 0.76f
    const val LOWER_ELEV_DEG = -22f
    const val LOWER_STAGGER_DEG = 18f

    const val ITEMS_PER_PAGE = EQUATOR_COUNT + UPPER_COUNT + LOWER_COUNT // 32

    const val UTILITY_RADIUS_M = 0.64f
    const val UTILITY_ELEV_DEG = -40f
    val UTILITY_AZIMUTHS_DEG = floatArrayOf(-60f, -36f, -12f, 12f, 36f, 60f)

    /**
     * Generates slots ordered front-first around `0 deg` azimuth, alternating outward
     * left/right around the full 360-degree sphere so active/open apps always appear
     * in front of gaze while all 360 degrees fill naturally.
     */
    fun surroundSlots(count: Int): List<ConstellationSlot> {
        val clamped = count.coerceIn(0, ITEMS_PER_PAGE)
        if (clamped == 0) return emptyList()

        val orderedAzimuths = buildFrontFirstAzimuths()
        val slots = ArrayList<ConstellationSlot>(clamped)
        for (i in 0 until clamped) {
            val (ringIndex, slotInRing, radius, azDeg, elDeg) = orderedAzimuths[i]
            slots.add(
                ConstellationSlot(
                    indexInPage = i,
                    ringIndex = ringIndex,
                    slotInRing = slotInRing,
                    azimuthDeg = azDeg,
                    elevationDeg = elDeg,
                    isUtilityOrb = false,
                    pose = sphericalPose(radius, azDeg, elDeg),
                ),
            )
        }
        return slots
    }

    /** Utility orbs arranged in a compact low-front arc (`-60, -36, -12, +12, +36, +60 deg` at `-40 deg`). */
    fun utilityOrbSlots(count: Int = UTILITY_AZIMUTHS_DEG.size): List<ConstellationSlot> {
        val clamped = count.coerceIn(0, UTILITY_AZIMUTHS_DEG.size)
        val slots = ArrayList<ConstellationSlot>(clamped)
        for (i in 0 until clamped) {
            val az = if (clamped == UTILITY_AZIMUTHS_DEG.size) {
                UTILITY_AZIMUTHS_DEG[i]
            } else if (clamped == 1) {
                0f
            } else {
                val frac = (i.toFloat() / (clamped - 1).toFloat()) * 2f - 1f
                frac * 60f
            }
            slots.add(
                ConstellationSlot(
                    indexInPage = i,
                    ringIndex = 3,
                    slotInRing = i,
                    azimuthDeg = az,
                    elevationDeg = UTILITY_ELEV_DEG,
                    isUtilityOrb = true,
                    pose = sphericalPose(UTILITY_RADIUS_M, az, UTILITY_ELEV_DEG),
                ),
            )
        }
        return slots
    }

    private data class RingEntry(
        val ringIndex: Int,
        val slotInRing: Int,
        val radius: Float,
        val azimuthDeg: Float,
        val elevationDeg: Float,
    )

    private fun buildFrontFirstAzimuths(): List<RingEntry> {
        val eq = (0 until EQUATOR_COUNT).map { k ->
            val az = wrapSigned180(k * (360f / EQUATOR_COUNT))
            RingEntry(0, k, EQUATOR_RADIUS_M, az, EQUATOR_ELEV_DEG)
        }.sortedBy { kotlin.math.abs(it.azimuthDeg) }

        val up = (0 until UPPER_COUNT).map { k ->
            val az = wrapSigned180(k * (360f / UPPER_COUNT) + UPPER_STAGGER_DEG)
            RingEntry(1, k, UPPER_RADIUS_M, az, UPPER_ELEV_DEG)
        }.sortedBy { kotlin.math.abs(it.azimuthDeg) }

        val low = (0 until LOWER_COUNT).map { k ->
            val az = wrapSigned180(k * (360f / LOWER_COUNT) + LOWER_STAGGER_DEG)
            RingEntry(2, k, LOWER_RADIUS_M, az, LOWER_ELEV_DEG)
        }.sortedBy { kotlin.math.abs(it.azimuthDeg) }

        // Interleave front-facing slots across equator/upper/lower so even small app sets
        // wrap gracefully in front and around 360 degrees as count grows.
        val result = ArrayList<RingEntry>(ITEMS_PER_PAGE)
        val maxLen = maxOf(eq.size, up.size, low.size)
        for (idx in 0 until maxLen) {
            if (idx < eq.size) result.add(eq[idx])
            if (idx < up.size) result.add(up[idx])
            if (idx < low.size) result.add(low[idx])
        }
        return result
    }

    private fun wrapSigned180(deg: Float): Float {
        var d = deg % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    fun pageCount(totalItems: Int): Int {
        if (totalItems <= 0) return 1
        return (totalItems + ITEMS_PER_PAGE - 1) / ITEMS_PER_PAGE
    }

    fun <T> pageSlice(items: List<T>, page: Int): List<T> {
        if (items.isEmpty()) return emptyList()
        val maxPage = pageCount(items.size) - 1
        val safePage = page.coerceIn(0, maxPage)
        val from = safePage * ITEMS_PER_PAGE
        val to = minOf(items.size, from + ITEMS_PER_PAGE)
        return items.subList(from, to)
    }

    /**
     * Converts spherical coordinates into a 3D pose whose local `+Z` points directly inward
     * toward the origin `(0, 0, 0)` across the full 360-degree sphere.
     *
     * Derivation:
     * - Position unit vector: `(cos(el) sin(az), sin(el), -cos(el) cos(az))`
     * - Inward unit vector: `(-cos(el) sin(az), -sin(el), +cos(el) cos(az))`
     * - Applying `qYaw(-az)` then `qPitch(+el)` maps local `+Z = (0,0,1)` to:
     *   - After `qPitch(+el)` around `+X`: `(0, -sin(el), cos(el))`
     *   - After `qYaw(-az)` around `+Y`: `(-sin(az) cos(el), -sin(el), cos(az) cos(el))`
     *   which matches the inward vector exactly!
     */
    fun sphericalPose(radius: Float, azimuthDeg: Float, elevationDeg: Float): SpatialPose {
        val az = azimuthDeg * (PI / 180.0)
        val el = elevationDeg * (PI / 180.0)
        val cosEl = cos(el)
        val x = (radius * cosEl * sin(az)).toFloat()
        val y = (radius * sin(el)).toFloat()
        val z = (-radius * cosEl * cos(az)).toFloat()

        val yaw = (-az).toFloat()
        val pitch = (+el).toFloat()
        val q = eulerYX(yaw, pitch)
        return SpatialPose(Vec3(x, y, z), q)
    }

    private fun eulerYX(yawRad: Float, pitchRad: Float): Quat {
        val hy = yawRad * 0.5f
        val hp = pitchRad * 0.5f
        val cy = cos(hy.toDouble()).toFloat()
        val sy = sin(hy.toDouble()).toFloat()
        val cp = cos(hp.toDouble()).toFloat()
        val sp = sin(hp.toDouble()).toFloat()
        // q = qYaw(Y) * qPitch(X)
        return Quat(
            x = cy * sp,
            y = sy * cp,
            z = -sy * sp,
            w = cy * cp,
        )
    }
}
