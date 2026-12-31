package com.charli.auraxrlauncher.immersive.spatial

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

data class LaserTarget(
    val id: String,
    val center: Vec3,
    val radius: Float = 0.088f,
)

data class LaserHit(
    val targetId: String,
    val distanceM: Float,
    val hitPoint: Vec3,
)

/**
 * Pure Kotlin math for MiruXR-style puck IMU laser aiming in 3D right-handed XR space.
 *
 * Android `TYPE_GAME_ROTATION_VECTOR` uses ENU world coordinates (+X East, +Y North, +Z Up),
 * with the puck's top edge pointing along local +Y `(0, 1, 0)`.
 *
 * Output directions are in `rootEntity` space (+X Right, +Y Up, -Z Forward),
 * gravity-aligned with zero roll coupling across the full 360-degree sphere.
 */
object PuckLaserMath {
    const val MAX_PITCH_TRIM_RAD = 0.35f
    const val DEFAULT_HIT_RADIUS_M = 0.088f
    const val DEFAULT_SMOOTH_ALPHA = 0.35f

    /** Forward pointing vector `(0, 1, 0)` transformed into Android ENU world coordinates. */
    fun puckForwardEnu(sensorQuat: Quat): Vec3 = sensorQuat.rotate(Vec3(0f, 1f, 0f)).normalized()

    /**
     * Converts an ENU forward direction and calibrated zero yaw/pitch trim into a unit
     * direction vector in right-handed XR space (`-Z` ahead, `+X` right, `+Y` up).
     */
    fun enuToXrDirection(
        fwdEnu: Vec3,
        zeroAzimuthRad: Float,
        pitchTrimRad: Float,
    ): Vec3 {
        val norm = fwdEnu.normalized()
        if (norm.length() < 1e-5f) return Vec3(0f, 0f, -1f)

        val rawAz = atan2(norm.x, norm.y)
        val rawEl = asin(norm.z.coerceIn(-1f, 1f))

        val relAz = rawAz - zeroAzimuthRad
        val relEl = (rawEl - pitchTrimRad).coerceIn(-1.45f, 1.45f)

        val cosEl = cos(relEl)
        return Vec3(
            x = cosEl * sin(relAz),
            y = sin(relEl),
            z = -cosEl * cos(relAz),
        ).normalized()
    }

    /**
     * Returns the quaternion rotating local `-Z = (0, 0, -1)` onto unit direction [dir].
     * Safely handles antiparallel `(0, 0, +1)` with a 180-degree Y rotation.
     */
    fun orientationFromMinusZ(dir: Vec3): Quat {
        val target = dir.normalized()
        if (target.length() < 1e-5f) return Quat(0f, 0f, 0f, 1f)

        val from = Vec3(0f, 0f, -1f)
        val dot = from.dot(target).coerceIn(-1f, 1f)
        if (dot > 0.9999f) return Quat(0f, 0f, 0f, 1f)
        if (dot < -0.9999f) return Quat(0f, 1f, 0f, 0f)

        val cx = from.y * target.z - from.z * target.y
        val cy = from.z * target.x - from.x * target.z
        val cz = from.x * target.y - from.y * target.x
        val w = 1f + dot
        val len = sqrt(cx * cx + cy * cy + cz * cz + w * w)
        return Quat(cx / len, cy / len, cz / len, w / len)
    }

    /** Distance `t >= 0` of nearest intersection along `origin + t * dir`, or `null` on miss. */
    fun raySphereHit(origin: Vec3, dir: Vec3, center: Vec3, radius: Float): Float? {
        val d = dir.normalized()
        if (d.length() < 1e-5f || radius <= 0f) return null

        val oc = origin - center
        val b = oc.dot(d)
        val c = oc.dot(oc) - radius * radius
        val disc = b * b - c
        if (disc < 0f) return null

        val sqrtDisc = sqrt(disc)
        val tNear = -b - sqrtDisc
        if (tNear >= 0f) return tNear
        val tFar = -b + sqrtDisc
        return if (tFar >= 0f) tFar else null
    }

    fun findClosestOrbHit(
        origin: Vec3,
        dir: Vec3,
        targets: List<LaserTarget>,
        hitRadiusOverrideM: Float? = null,
    ): LaserHit? {
        val unitDir = dir.normalized()
        var best: LaserHit? = null
        for (target in targets) {
            val r = hitRadiusOverrideM ?: target.radius
            val t = raySphereHit(origin, unitDir, target.center, r) ?: continue
            if (best == null || t < best.distanceM) {
                best = LaserHit(
                    targetId = target.id,
                    distanceM = t,
                    hitPoint = origin + unitDir * t,
                )
            }
        }
        return best
    }
}

class PuckLaserCalibration(
    private val smoothAlpha: Float = PuckLaserMath.DEFAULT_SMOOTH_ALPHA,
) {
    var isCalibrated: Boolean = false
        private set

    private var zeroAzimuthRad: Float = 0f
    private var pitchTrimRad: Float = 0f
    private var smoothedDir: Vec3 = Vec3(0f, 0f, -1f)
    private var hasSample: Boolean = false

    fun calibrate(sensorQuat: Quat) {
        val fwd = PuckLaserMath.puckForwardEnu(sensorQuat)
        zeroAzimuthRad = atan2(fwd.x, fwd.y)
        pitchTrimRad = asin(fwd.z.coerceIn(-1f, 1f))
            .coerceIn(-PuckLaserMath.MAX_PITCH_TRIM_RAD, PuckLaserMath.MAX_PITCH_TRIM_RAD)
        isCalibrated = true
        smoothedDir = Vec3(0f, 0f, -1f)
        hasSample = false
    }

    fun resetCalibration() {
        isCalibrated = false
        hasSample = false
    }

    fun update(sensorQuat: Quat): Vec3 {
        if (!isCalibrated) {
            calibrate(sensorQuat)
        }
        val raw = PuckLaserMath.enuToXrDirection(
            fwdEnu = PuckLaserMath.puckForwardEnu(sensorQuat),
            zeroAzimuthRad = zeroAzimuthRad,
            pitchTrimRad = pitchTrimRad,
        )
        smoothedDir = if (!hasSample) {
            hasSample = true
            raw
        } else {
            (smoothedDir * (1f - smoothAlpha) + raw * smoothAlpha).normalized()
        }
        return smoothedDir
    }
}
