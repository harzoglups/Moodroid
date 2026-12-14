package com.moode.android.domain

import com.moode.android.domain.model.VolumeDirection
import com.moode.android.domain.model.VolumeDirection.DOWN
import com.moode.android.domain.model.VolumeDirection.UP
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VolumeKeyHandlerTest {
    private val steps = mutableListOf<VolumeDirection>()
    private var ramped = 0

    private fun TestScope.handler(releasesSeen: Boolean = true) = VolumeKeyHandler(
        scope = backgroundScope,
        now = { currentTime },
        onStep = { steps += it },
        onRamp = { direction, points -> ramped += if (direction == UP) points else -points }
    ).also { if (releasesSeen) it.onReleased() }

    @Test
    fun quickPresses_areAllCounted() = runTest {
        val handler = handler()
        repeat(5) {
            handler.onPressed(UP)
            advanceTimeBy(50)
            handler.onReleased()
            advanceTimeBy(30)
        }
        advanceTimeBy(5_000)
        assertEquals(List(5) { UP }, steps)
        assertEquals(0, ramped)
    }

    @Test
    fun hold_rampsWithoutRepeatsAndStopsOnRelease() = runTest {
        val handler = handler()
        handler.onPressed(DOWN)
        advanceTimeBy(2_000)
        handler.onReleased()
        val atRelease = ramped
        assertEquals(listOf(DOWN), steps)
        assertTrue("ramped $atRelease", atRelease in -25..-15)
        advanceTimeBy(5_000)
        assertEquals(atRelease, ramped)
    }

    @Test
    fun systemRepeats_doNotAddSteps() = runTest {
        val handler = handler()
        repeat(20) {
            handler.onPressed(UP)
            advanceTimeBy(50)
        }
        handler.onReleased()
        assertEquals(listOf(UP), steps)
        assertTrue("ramped $ramped", ramped in 5..7)
    }

    @Test
    fun lostRelease_isCapped() = runTest {
        val handler = handler()
        handler.onPressed(UP)
        advanceTimeBy(7_001)
        val atCap = ramped
        advanceTimeBy(60_000)
        assertEquals(atCap, ramped)
    }

    @Test
    fun withoutKnownReleases_singlePressNeverRamps() = runTest {
        val handler = handler(releasesSeen = false)
        handler.onPressed(UP)
        advanceTimeBy(10_000)
        handler.onPressed(UP)
        advanceTimeBy(10_000)
        assertEquals(listOf(UP, UP), steps)
        assertEquals(0, ramped)
    }

    @Test
    fun withoutKnownReleases_repeatsDriveTheRamp() = runTest {
        val handler = handler(releasesSeen = false)
        repeat(20) {
            handler.onPressed(UP)
            advanceTimeBy(50)
        }
        advanceTimeBy(300)
        val afterHold = ramped
        assertEquals(listOf(UP), steps)
        assertTrue("ramped $afterHold", afterHold in 5..9)
        advanceTimeBy(5_000)
        assertEquals(afterHold, ramped)
    }
}
