package com.moode.android.service

import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.PowerManager
import android.os.Process
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * Watches the screen state and the app in the foreground.
 * Needs the "Usage access" special permission; without it no other app is ever reported.
 */
class ForegroundAppMonitor @Inject constructor(
    private val context: Context
) {
    companion object {
        private const val POLL_INTERVAL_MS = 1_000L
        private const val INITIAL_LOOKBACK_MS = 6 * 60 * 60 * 1_000L
        private const val SYSTEM_UI_PACKAGE = "com.android.systemui"

        @Suppress("DEPRECATION")
        fun hasUsageAccess(context: Context): Boolean {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            val mode = appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName
            )
            return mode == AppOpsManager.MODE_ALLOWED
        }
    }

    private val usageStatsManager =
        context.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val keyguardManager =
        context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

    private val _otherAppInForeground = MutableStateFlow(false)
    val otherAppInForeground: StateFlow<Boolean> = _otherAppInForeground.asStateFlow()

    private val _screenOn = MutableStateFlow(powerManager.isInteractive)
    val screenOn: StateFlow<Boolean> = _screenOn.asStateFlow()

    private val tracker = ForegroundAppTracker()
    private var lastEventTime = System.currentTimeMillis() - INITIAL_LOOKBACK_MS
    @Volatile
    private var ignoredPackages: Set<String> = emptySet()
    private var scope: CoroutineScope? = null
    private var pollJob: Job? = null

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = onScreenStateChanged()
    }

    fun start(scope: CoroutineScope) {
        this.scope = scope
        context.registerReceiver(screenReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        })
        onScreenStateChanged()
    }

    fun stop() {
        context.unregisterReceiver(screenReceiver)
        pollJob?.cancel()
        scope = null
    }

    /** Updates [otherAppInForeground] right away and returns it. */
    @Synchronized
    fun refresh(): Boolean {
        val interactive = powerManager.isInteractive
        val locked = keyguardManager.isKeyguardLocked
        val canQuery = interactive && !locked && hasUsageAccess(context)
        if (canQuery) readNewEvents()
        return isOtherAppInForeground(
            interactive,
            locked,
            if (canQuery) tracker.foregroundPackage else null,
            ignoredPackages
        ).also { _otherAppInForeground.value = it }
    }

    private fun onScreenStateChanged() {
        val interactive = powerManager.isInteractive
        _screenOn.value = interactive
        pollJob?.cancel()
        if (!interactive) {
            _otherAppInForeground.value = false
            return
        }
        // The default launcher may have changed since last time
        ignoredPackages = setOfNotNull(context.packageName, SYSTEM_UI_PACKAGE, launcherPackage())
        pollJob = scope?.launch {
            while (isActive) {
                withContext(Dispatchers.Default) { refresh() }
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    private fun readNewEvents() {
        // Start from the last event seen rather than from the last query: events can be
        // reported slightly late. Replaying the last event is harmless.
        val events = usageStatsManager.queryEvents(lastEventTime, System.currentTimeMillis()) ?: return
        val event = UsageEvents.Event()
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            lastEventTime = maxOf(lastEventTime, event.timeStamp)
            event.packageName?.let { tracker.onEvent(event.eventType, it, event.className) }
        }
    }

    private fun launcherPackage(): String? {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        return context.packageManager
            .resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
    }
}
