package com.moode.android.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ForegroundAppTest {
    private val ignored = setOf("com.moode.android", "launcher")

    private companion object {
        const val RESUMED = 1
        const val PAUSED = 2
    }

    @Test
    fun otherApp_ownsKeysOnlyWhenScreenIsOnAndUnlocked() {
        assertTrue(isOtherAppInForeground(true, false, "game", ignored))
        assertFalse(isOtherAppInForeground(false, false, "game", ignored))
        assertFalse(isOtherAppInForeground(true, true, "game", ignored))
    }

    @Test
    fun ignoredOrUnknownApp_neverOwnsKeys() {
        assertFalse(isOtherAppInForeground(true, false, "launcher", ignored))
        assertFalse(isOtherAppInForeground(true, false, "com.moode.android", ignored))
        assertFalse(isOtherAppInForeground(true, false, null, ignored))
    }

    @Test
    fun tracker_followsAppSwitches() {
        val tracker = ForegroundAppTracker()
        tracker.onEvent(RESUMED, "game", "Menu")
        assertEquals("game", tracker.foregroundPackage)
        // The new activity may resume before the old one reports its pause
        tracker.onEvent(RESUMED, "game", "Board")
        tracker.onEvent(PAUSED, "game", "Menu")
        assertEquals("game", tracker.foregroundPackage)
        tracker.onEvent(PAUSED, "game", "Board")
        assertNull(tracker.foregroundPackage)
        tracker.onEvent(RESUMED, "launcher", "Home")
        assertEquals("launcher", tracker.foregroundPackage)
    }
}
