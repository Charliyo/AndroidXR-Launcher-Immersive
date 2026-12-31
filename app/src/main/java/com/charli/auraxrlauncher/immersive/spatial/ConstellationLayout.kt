package com.charli.auraxrlauncher.immersive.spatial

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)
    fun length(): Float = sqrt(x * x + y * y + z * z)
    fun distanceTo(other: Vec3): Float = (this - other).length()
}

data class Quat(val x: Float, val y: Float, val z: Float, val w: Float)

data class SpatialPose(val position: Vec3, val rotation: Quat)

data class ConstellationSlot(
    val indexInPage: Int,
    val row: Int,
    val col: Int,
    val isActiveHalo: Boolean,
    val pose: SpatialPose,
)

/**
 * Pure-Kotlin 3D spherical-arc layout for holographic app bubbles.
 *
 * Right-handed Android XR coordinates (origin at user head/reference):
 * - `-Z` is straight ahead
 * - `+X` is right
 * - `+Y` is up
 */
object ConstellationLayout {
    const val MAIN_COLS = 6
    const val MAIN_ROWS = 3
    const val ITEMS_PER_PAGE = MAIN_COLS * MAIN_ROWS

    const val MAIN_RADIUS_M = 1.05f
    const val MAIN_MAX_AZIMUTH_DEG = 46f
    const val MAIN_ELEV_BOTTOM_DEG = -16f
    const val MAIN_ELEV_TOP_DEG = 14f

    const val HALO_MAX_ITEMS = 6
    const val HALO_RADIUS_M = 0.94f
    const val HALO_MAX_AZIMUTH_DEG = 34f
    const val HALO_ELEV_DEG = 24f

    const val CONTROL_PILL_DISTANCE_M = 0.86f
    const val CONTROL_PILL_ELEV_DEG = -28f

    fun mainGridSlots(count: Int): List<ConstellationSlot> {
        val clamped = count.coerceIn(0, ITEMS_PER_PAGE)
        if (clamped == 0) return emptyList()
        val slots = ArrayList<ConstellationSlot>(clamped)
        for (i in 0 until clamped) {
            val row = i / MAIN_COLS
            val col = i % MAIN_COLS
            val rowItems = minOf(MAIN_COLS, clamped - row * MAIN_COLS)
            val colFrac = if (rowItems <= 1) {
                0f
            } else {
                (col.toFloat() / (rowItems - 1).toFloat()) * 2f - 1f
            }
            val azimuthDeg = colFrac * MAIN_MAX_AZIMUTH_DEG
            val rowFrac = if (MAIN_ROWS <= 1) {
                0.5f
            } else {
                1f - row.toFloat() / (MAIN_ROWS - 1).toFloat()
            }
            val elevDeg = MAIN_ELEV_BOTTOM_DEG + rowFrac * (MAIN_ELEV_TOP_DEG - MAIN_ELEV_BOTTOM_DEG)
            slots.add(
                ConstellationSlot(
                    indexInPage = i,
                    row = row,
                    col = col,
                    isActiveHalo = false,
                    pose = sphericalPose(MAIN_RADIUS_M, azimuthDeg, elevDeg),
                ),
            )
        }
        return slots
    }

    fun activeHaloSlots(count: Int): List<ConstellationSlot> {
        val clamped = count.coerceIn(0, HALO_MAX_ITEMS)
        if (clamped == 0) return emptyList()
        val slots = ArrayList<ConstellationSlot>(clamped)
        for (i in 0 until clamped) {
            val frac = if (clamped <= 1) {
                0f
            } else {
                (i.toFloat() / (clamped - 1).toFloat()) * 2f - 1f
            }
            val azimuthDeg = frac * HALO_MAX_AZIMUTH_DEG
            slots.add(
                ConstellationSlot(
                    indexInPage = i,
                    row = -1,
                    col = i,
                    isActiveHalo = true,
                    pose = sphericalPose(HALO_RADIUS_M, azimuthDeg, HALO_ELEV_DEG),
                ),
            )
        }
        return slots
    }

    fun controlPillPose(): SpatialPose = sphericalPose(
        radius = CONTROL_PILL_DISTANCE_M,
        azimuthDeg = 0f,
        elevationDeg = CONTROL_PILL_ELEV_DEG,
    )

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
     * Converts spherical coordinates into a 3D pose oriented inward toward the origin (0,0,0).
     * `azimuthDeg > 0` places the bubble to the user's right (`+X`), yawed inward.
     * `elevationDeg > 0` places the bubble above eye level (`+Y`), tilted downward toward origin.
     */
    fun sphericalPose(radius: Float, azimuthDeg: Float, elevationDeg: Float): SpatialPose {
        val az = azimuthDeg * (PI / 180.0)
        val el = elevationDeg * (PI / 180.0)
        val cosEl = cos(el)
        val x = (radius * cosEl * sin(az)).toFloat()
        val y = (radius * sin(el)).toFloat()
        val z = (-radius * cosEl * cos(az)).toFloat()

        // Inward-facing rotation: yaw around Y by -az, then pitch around local X by -el.
        val yaw = (-az).toFloat()
        val pitch = (-el).toFloat()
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
