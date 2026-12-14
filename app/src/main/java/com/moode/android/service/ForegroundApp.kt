package com.moode.android.service

import android.app.usage.UsageEvents

/**
 * Tracks which app is in the foreground from a stream of usage events.
 */
internal class ForegroundAppTracker {
    private var current: Pair<String, String?>? = null

    val foregroundPackage: String?
        get() = current?.first

    // MOVE_TO_FOREGROUND / MOVE_TO_BACKGROUND share their values with
    // ACTIVITY_RESUMED / ACTIVITY_PAUSED, which replace them from API 29
    @Suppress("DEPRECATION")
    fun onEvent(type: Int, packageName: String, className: String?) {
        val activity = packageName to className
        when (type) {
            UsageEvents.Event.MOVE_TO_FOREGROUND -> current = activity
            // Ignore late events from an activity that has already been replaced
            UsageEvents.Event.MOVE_TO_BACKGROUND -> if (current == activity) current = null
        }
    }
}

/**
 * Tells whether the volume keys belong to another app.
 * When the screen is off or locked nobody is using that app, so Moode keeps the keys.
 */
internal fun isOtherAppInForeground(
    interactive: Boolean,
    locked: Boolean,
    foregroundPackage: String?,
    ignoredPackages: Set<String>
): Boolean = interactive && !locked &&
    foregroundPackage != null && foregroundPackage !in ignoredPackages
