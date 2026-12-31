package com.charli.auraxrlauncher.immersive.spatial

enum class BubbleGrabState {
    IDLE,
    HOVERED,
    GRABBED,
    ARMED_TO_LAUNCH,
}

data class GrabTransition(
    val state: BubbleGrabState,
    val shouldLaunch: Boolean = false,
    val shouldSnapBack: Boolean = false,
)

/**
 * Pure state machine implementing reach-out-and-grab holographic bubble launch physics:
 * - Pulling a grabbed bubble >= 0.08 m toward the user (+Z) OR >= 0.12 m total from its home slot
 *   arms it (`ARMED_TO_LAUNCH`); releasing launches the app.
 * - A quick pinch-tap (held < 450 ms and moved < 0.04 m) also launches the app.
 * - Small accidental drags cancel cleanly on release and snap the bubble back home.
 */
class GrabLaunchDetector(
    private val pullTowardUserThresholdM: Float = 0.08f,
    private val dragDistanceThresholdM: Float = 0.12f,
    private val quickTapMaxMs: Long = 450L,
    private val quickTapMaxMoveM: Float = 0.04f,
) {
    var state: BubbleGrabState = BubbleGrabState.IDLE
        private set

    private var homePos: Vec3 = Vec3(0f, 0f, 0f)
    private var grabStartMs: Long = 0L
    private var maxDisplacementM: Float = 0f

    fun onHoverEnter(): GrabTransition {
        if (state == BubbleGrabState.IDLE) {
            state = BubbleGrabState.HOVERED
        }
        return GrabTransition(state)
    }

    fun onHoverExit(): GrabTransition {
        if (state == BubbleGrabState.HOVERED) {
            state = BubbleGrabState.IDLE
        }
        return GrabTransition(state)
    }

    fun onGrabStart(homePosition: Vec3, nowMs: Long): GrabTransition {
        homePos = homePosition
        grabStartMs = nowMs
        maxDisplacementM = 0f
        state = BubbleGrabState.GRABBED
        return GrabTransition(state)
    }

    fun onMove(currentPosition: Vec3): GrabTransition {
        if (state != BubbleGrabState.GRABBED && state != BubbleGrabState.ARMED_TO_LAUNCH) {
            return GrabTransition(state)
        }
        val pulledTowardUser = currentPosition.z - homePos.z
        val totalDistance = currentPosition.distanceTo(homePos)
        if (totalDistance > maxDisplacementM) {
            maxDisplacementM = totalDistance
        }
        state = if (pulledTowardUser >= pullTowardUserThresholdM || totalDistance >= dragDistanceThresholdM) {
            BubbleGrabState.ARMED_TO_LAUNCH
        } else {
            BubbleGrabState.GRABBED
        }
        return GrabTransition(state)
    }

    fun onRelease(currentPosition: Vec3, nowMs: Long): GrabTransition {
        if (state != BubbleGrabState.GRABBED && state != BubbleGrabState.ARMED_TO_LAUNCH) {
            state = BubbleGrabState.IDLE
            return GrabTransition(state)
        }
        onMove(currentPosition)
        val heldMs = (nowMs - grabStartMs).coerceAtLeast(0L)
        val isArmed = state == BubbleGrabState.ARMED_TO_LAUNCH
        val isQuickTap = heldMs < quickTapMaxMs && maxDisplacementM < quickTapMaxMoveM
        val launch = isArmed || isQuickTap
        state = BubbleGrabState.IDLE
        return GrabTransition(
            state = state,
            shouldLaunch = launch,
            shouldSnapBack = !launch,
        )
    }

    fun reset(): GrabTransition {
        state = BubbleGrabState.IDLE
        maxDisplacementM = 0f
        return GrabTransition(state, shouldSnapBack = true)
    }
}
