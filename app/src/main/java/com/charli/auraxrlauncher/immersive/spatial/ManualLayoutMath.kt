package com.charli.auraxrlauncher.immersive.spatial

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sqrt

data class ManualOrbTransform(
    val azimuthDeg: Float,
    val elevationDeg: Float,
    val radiusM: Float,
    val scale: Float = 1.0f,
    val orderIndex: Int = 0,
)

/**
 * Pure Kotlin math and serialization for custom 3D home screen orb placement.
 *
 * Inverse/forward matches [ConstellationLayout.sphericalPose]:
 * - `-Z` is straight ahead (`azimuthDeg = 0`)
 * - `+X` is right (`azimuthDeg = +90`)
 * - `+Z` is behind (`azimuthDeg = 180`)
 * - `+Y` is up (`elevationDeg > 0`)
 */
object ManualLayoutMath {
    const val MIN_RADIUS_M = 0.38f
    const val MAX_RADIUS_M = 2.20f
    const val MIN_SCALE = 0.55f
    const val MAX_SCALE = 2.40f
    const val MIN_ELEV_DEG = -65f
    const val MAX_ELEV_DEG = 65f

    fun wrapSigned180(deg: Float): Float {
        var d = deg % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    fun clamp(t: ManualOrbTransform): ManualOrbTransform = ManualOrbTransform(
        azimuthDeg = wrapSigned180(t.azimuthDeg),
        elevationDeg = t.elevationDeg.coerceIn(MIN_ELEV_DEG, MAX_ELEV_DEG),
        radiusM = t.radiusM.coerceIn(MIN_RADIUS_M, MAX_RADIUS_M),
        scale = t.scale.coerceIn(MIN_SCALE, MAX_SCALE),
        orderIndex = t.orderIndex.coerceAtLeast(0),
    )

    /**
     * Inverse of [ConstellationLayout.sphericalPose].
     * Returns `Triple(azimuthDeg, elevationDeg, radiusM)`.
     */
    fun positionToSpherical(pos: Vec3): Triple<Float, Float, Float> {
        val r = sqrt(pos.x * pos.x + pos.y * pos.y + pos.z * pos.z)
        if (r < 1e-5f) return Triple(0f, 0f, ConstellationLayout.EQUATOR_RADIUS_M)
        val elRad = asin((pos.y / r).coerceIn(-1f, 1f))
        val azRad = atan2(pos.x, -pos.z)
        val azDeg = wrapSigned180((azRad * (180.0 / PI)).toFloat())
        val elDeg = (elRad * (180.0 / PI)).toFloat()
        return Triple(azDeg, elDeg, r)
    }

    fun nudgeRadius(t: ManualOrbTransform, deltaM: Float): ManualOrbTransform =
        clamp(t.copy(radiusM = t.radiusM + deltaM))

    fun nudgeScale(t: ManualOrbTransform, factor: Float): ManualOrbTransform =
        clamp(t.copy(scale = t.scale * factor))

    fun nudgeAngles(t: ManualOrbTransform, deltaAzDeg: Float, deltaElDeg: Float): ManualOrbTransform =
        clamp(t.copy(azimuthDeg = t.azimuthDeg + deltaAzDeg, elevationDeg = t.elevationDeg + deltaElDeg))

    fun moveAlongRay(t: ManualOrbTransform, origin: Vec3, dir: Vec3): ManualOrbTransform {
        val unitDir = dir.normalized()
        if (unitDir.length() < 1e-5f) return t
        val targetPos = origin + unitDir * t.radiusM.coerceIn(MIN_RADIUS_M, MAX_RADIUS_M)
        val (az, el, _) = positionToSpherical(targetPos)
        return clamp(t.copy(azimuthDeg = az, elevationDeg = el))
    }

    /**
     * Swaps the 3D position (`azimuthDeg`, `elevationDeg`, `radiusM`) and `orderIndex`
     * of [pkgA] and [pkgB] while keeping each app's own custom `scale`.
     */
    fun swapOrbs(
        map: Map<String, ManualOrbTransform>,
        pkgA: String,
        pkgB: String,
    ): Map<String, ManualOrbTransform> {
        if (pkgA == pkgB) return map
        val a = map[pkgA] ?: return map
        val b = map[pkgB] ?: return map
        val next = map.toMutableMap()
        next[pkgA] = a.copy(
            azimuthDeg = b.azimuthDeg,
            elevationDeg = b.elevationDeg,
            radiusM = b.radiusM,
            orderIndex = b.orderIndex,
        )
        next[pkgB] = b.copy(
            azimuthDeg = a.azimuthDeg,
            elevationDeg = a.elevationDeg,
            radiusM = a.radiusM,
            orderIndex = a.orderIndex,
        )
        return next
    }

    /** Default transform for an app slot index in the constellation layout. */
    fun defaultTransformForIndex(orderIndex: Int): ManualOrbTransform {
        val slotInPage = orderIndex % ConstellationLayout.ITEMS_PER_PAGE
        val slots = ConstellationLayout.surroundSlots(slotInPage + 1)
        val slot = slots[slotInPage]
        val radius = when (slot.ringIndex) {
            0 -> ConstellationLayout.EQUATOR_RADIUS_M
            else -> ConstellationLayout.UPPER_RADIUS_M
        }
        return clamp(
            ManualOrbTransform(
                azimuthDeg = slot.azimuthDeg,
                elevationDeg = slot.elevationDeg,
                radiusM = radius,
                scale = 1.0f,
                orderIndex = orderIndex,
            ),
        )
    }

    /**
     * Seeds any package missing from [existing] with its default constellation slot and
     * orderIndex while preserving all existing user customizations untouched.
     */
    fun seedMissingApps(
        existing: Map<String, ManualOrbTransform>,
        appsInDefaultOrder: List<String>,
    ): Map<String, ManualOrbTransform> {
        val next = existing.toMutableMap()
        var nextOrder = (existing.values.maxOfOrNull { it.orderIndex } ?: -1) + 1
        val usedIndices = existing.values.map { it.orderIndex }.toMutableSet()

        for ((defaultIdx, pkg) in appsInDefaultOrder.withIndex()) {
            if (pkg in next) continue
            val assignedOrder = if (defaultIdx !in usedIndices && existing.isEmpty()) {
                defaultIdx
            } else {
                while (nextOrder in usedIndices) nextOrder++
                nextOrder++
            }
            usedIndices.add(assignedOrder)
            next[pkg] = defaultTransformForIndex(assignedOrder)
        }
        return next
    }

    /** Line-oriented TSV serializer (`pkg\taz\tel\tr\tscale\torderIndex`), zero external deps. */
    fun serialize(map: Map<String, ManualOrbTransform>): String = buildString {
        for ((pkg, t) in map.entries.sortedBy { it.value.orderIndex }) {
            val safePkg = pkg.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
            if (safePkg.isBlank()) continue
            val c = clamp(t)
            append(safePkg).append('\t')
            append(c.azimuthDeg).append('\t')
            append(c.elevationDeg).append('\t')
            append(c.radiusM).append('\t')
            append(c.scale).append('\t')
            append(c.orderIndex).append('\n')
        }
    }

    fun deserialize(raw: String?): Map<String, ManualOrbTransform> {
        if (raw.isNullOrBlank()) return emptyMap()
        val result = LinkedHashMap<String, ManualOrbTransform>()
        for (line in raw.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) continue
            val parts = trimmed.split('\t')
            if (parts.size < 6) continue
            val pkg = parts[0]
            if (pkg.isBlank()) continue
            val az = parts[1].toFloatOrNull() ?: continue
            val el = parts[2].toFloatOrNull() ?: continue
            val r = parts[3].toFloatOrNull() ?: continue
            val scale = parts[4].toFloatOrNull() ?: continue
            val order = parts[5].toIntOrNull() ?: continue
            result[pkg] = clamp(ManualOrbTransform(az, el, r, scale, order))
        }
        return result
    }
}
