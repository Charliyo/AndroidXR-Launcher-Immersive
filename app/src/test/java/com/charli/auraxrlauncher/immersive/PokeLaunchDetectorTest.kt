package com.charli.auraxrlauncher.immersive

import com.charli.auraxrlauncher.immersive.spatial.PokeLaunchDetector
import com.charli.auraxrlauncher.immersive.spatial.PokeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PokeLaunchDetectorTest {

    @Test
    fun proximityHoverWithoutPokeDoesNotLaunch() {
        val detector = PokeLaunchDetector()
        assertEquals(PokeState.IDLE, detector.update(0.20f, 1000L).state)

        val hover = detector.update(0.10f, 1050L)
        assertEquals(PokeState.PROXIMITY, hover.state)
        assertFalse(hover.shouldLaunch)
        assertEquals(0f, hover.pressDepth01, 0.001f)
    }

    @Test
    fun shallowGrazeShorterThanDwellDoesNotLaunch() {
        val detector = PokeLaunchDetector()
        val enter = detector.update(0.062f, 1000L)
        assertEquals(PokeState.POKING, enter.state)
        assertFalse(enter.shouldLaunch)
        assertTrue(enter.pressDepth01 > 0f && enter.pressDepth01 < 1f)

        val exit = detector.update(0.090f, 1040L)
        assertEquals(PokeState.PROXIMITY, exit.state)
        assertFalse(exit.shouldLaunch)
    }

    @Test
    fun steadyPokeLaunchesOnceDwellReached() {
        val detector = PokeLaunchDetector()
        assertFalse(detector.update(0.060f, 1000L).shouldLaunch)
        assertFalse(detector.update(0.060f, 1060L).shouldLaunch)
        val launch = detector.update(0.060f, 1075L)
        assertEquals(PokeState.POKING, launch.state)
        assertTrue(launch.shouldLaunch)

        // Staying inside must NOT double-fire even after dwell/cooldown.
        assertFalse(detector.update(0.055f, 1200L).shouldLaunch)
        assertFalse(detector.update(0.040f, 2500L).shouldLaunch)
    }

    @Test
    fun deepPokeLaunchesImmediately() {
        val detector = PokeLaunchDetector()
        val deep = detector.update(0.045f, 1000L)
        assertEquals(PokeState.POKING, deep.state)
        assertTrue(deep.shouldLaunch)
        assertEquals(1f, deep.pressDepth01, 0.001f)
    }

    @Test
    fun rearmRequiresExitingPokeRadiusAndRespectsCooldown() {
        val detector = PokeLaunchDetector()
        assertTrue(detector.update(0.045f, 1000L).shouldLaunch)

        // Exit poke radius immediately, re-enter before cooldown finishes (900ms).
        assertEquals(PokeState.PROXIMITY, detector.update(0.10f, 1100L).state)
        assertFalse(detector.update(0.045f, 1500L).shouldLaunch)

        // After exiting again and passing cooldown, next poke launches.
        assertEquals(PokeState.IDLE, detector.update(0.20f, 1950L).state)
        assertTrue(detector.update(0.045f, 2000L).shouldLaunch)
    }

    @Test
    fun resetClearsPokeState() {
        val detector = PokeLaunchDetector()
        assertEquals(PokeState.POKING, detector.update(0.060f, 1000L).state)
        val r = detector.reset()
        assertEquals(PokeState.IDLE, r.state)
        assertFalse(r.shouldLaunch)
        assertEquals(0f, r.pressDepth01, 0.001f)
    }
}
