package com.charli.auraxrlauncher.immersive.spatial

enum class PokeState {
    IDLE,
    PROXIMITY,
    POKING,
}

data class PokeUpdate(
    val state: PokeState,
    val shouldLaunch: Boolean = false,
    val pressDepth01: Float = 0f,
)

/**
 * Pure state machine for reaching out and poking a holographic orb in 3D space.
 *
 * - Outside [proximityRadiusM]: [PokeState.IDLE]
 * - Between [pokeRadiusM] and [proximityRadiusM]: [PokeState.PROXIMITY] (glow/scale up)
 * - Inside [pokeRadiusM]: [PokeState.POKING]; launches once either held for [pokeDwellMs]
 *   OR pushed deep inside [deepPokeRadiusM], respecting [launchCooldownMs] and requiring
 *   the fingertip to exit [pokeRadiusM] before re-arming.
 */
class PokeLaunchDetector(
    val proximityRadiusM: Float = 0.13f,
    val pokeRadiusM: Float = 0.068f,
    val deepPokeRadiusM: Float = 0.048f,
    val pokeDwellMs: Long = 75L,
    val launchCooldownMs: Long = 900L,
) {
    var state: PokeState = PokeState.IDLE
        private set

    private var pokeStartMs: Long = -1L
    private var cooldownUntilMs: Long = Long.MIN_VALUE
    private var needsExitBeforeRearm: Boolean = false

    fun update(distanceM: Float, nowMs: Long): PokeUpdate {
        if (distanceM > proximityRadiusM) {
            state = PokeState.IDLE
            pokeStartMs = -1L
            needsExitBeforeRearm = false
            return PokeUpdate(state = PokeState.IDLE, shouldLaunch = false, pressDepth01 = 0f)
        }

        if (distanceM > pokeRadiusM) {
            state = PokeState.PROXIMITY
            pokeStartMs = -1L
            needsExitBeforeRearm = false
            return PokeUpdate(state = PokeState.PROXIMITY, shouldLaunch = false, pressDepth01 = 0f)
        }

        // Inside poke radius.
        val depthSpan = (pokeRadiusM - deepPokeRadiusM).coerceAtLeast(0.001f)
        val depth = ((pokeRadiusM - distanceM) / depthSpan).coerceIn(0f, 1f)

        if (state != PokeState.POKING) {
            state = PokeState.POKING
            pokeStartMs = nowMs
        }

        val heldMs = if (pokeStartMs >= 0L) (nowMs - pokeStartMs).coerceAtLeast(0L) else 0L
        val triggered = heldMs >= pokeDwellMs || distanceM <= deepPokeRadiusM
        val canLaunch = triggered && !needsExitBeforeRearm && nowMs >= cooldownUntilMs

        if (canLaunch) {
            needsExitBeforeRearm = true
            cooldownUntilMs = nowMs + launchCooldownMs
            return PokeUpdate(state = PokeState.POKING, shouldLaunch = true, pressDepth01 = depth)
        }

        return PokeUpdate(state = PokeState.POKING, shouldLaunch = false, pressDepth01 = depth)
    }

    fun reset(): PokeUpdate {
        state = PokeState.IDLE
        pokeStartMs = -1L
        needsExitBeforeRearm = false
        return PokeUpdate(state = PokeState.IDLE, shouldLaunch = false, pressDepth01 = 0f)
    }
}
