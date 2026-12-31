package com.charli.auraxrlauncher.immersive

import com.charli.auraxrlauncher.immersive.spatial.BubbleGrabState
import com.charli.auraxrlauncher.immersive.spatial.GrabLaunchDetector
import com.charli.auraxrlauncher.immersive.spatial.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GrabLaunchDetectorTest {

    private val home = Vec3(0f, 0f, -1.05f)

    @Test
    fun hoverEnterAndExit() {
        val d = GrabLaunchDetector()
        assertEquals(BubbleGrabState.IDLE, d.state)
        assertEquals(BubbleGrabState.HOVERED, d.onHoverEnter().state)
        assertEquals(BubbleGrabState.IDLE, d.onHoverExit().state)
    }

    @Test
    fun pullTowardUserArmsAndLaunchesOnRelease() {
        val d = GrabLaunchDetector()
        d.onGrabStart(home, 1000L)
        val move = d.onMove(Vec3(0f, 0f, -0.95f)) // pulled +0.10 m toward user
        assertEquals(BubbleGrabState.ARMED_TO_LAUNCH, move.state)
        val rel = d.onRelease(Vec3(0f, 0f, -0.95f), 1900L)
        assertTrue(rel.shouldLaunch)
        assertFalse(rel.shouldSnapBack)
        assertEquals(BubbleGrabState.IDLE, rel.state)
    }

    @Test
    fun lateralDragPastThresholdArmsAndLaunches() {
        val d = GrabLaunchDetector()
        d.onGrabStart(home, 1000L)
        val move = d.onMove(Vec3(0.15f, 0f, -1.05f)) // 0.15 m lateral >= 0.12 m
        assertEquals(BubbleGrabState.ARMED_TO_LAUNCH, move.state)
        val rel = d.onRelease(Vec3(0.15f, 0f, -1.05f), 2000L)
        assertTrue(rel.shouldLaunch)
    }

    @Test
    fun shortSlowDragCancelsAndSnapsBack() {
        val d = GrabLaunchDetector()
        d.onGrabStart(home, 1000L)
        val move = d.onMove(Vec3(0.05f, 0f, -1.05f))
        assertEquals(BubbleGrabState.GRABBED, move.state)
        val rel = d.onRelease(Vec3(0.05f, 0f, -1.05f), 1700L) // held 700ms, moved 0.05m
        assertFalse(rel.shouldLaunch)
        assertTrue(rel.shouldSnapBack)
    }

    @Test
    fun quickPinchTapLaunches() {
        val d = GrabLaunchDetector()
        d.onGrabStart(home, 1000L)
        val rel = d.onRelease(Vec3(0.01f, 0f, -1.04f), 1200L) // held 200ms, moved 0.014m
        assertTrue(rel.shouldLaunch)
        assertFalse(rel.shouldSnapBack)
    }
}
