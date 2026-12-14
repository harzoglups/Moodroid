package com.moode.android.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.moode.android.MainActivity
import com.moode.android.R
import com.moode.android.data.MoodeConnectionManager
import com.moode.android.domain.VolumeKeyHandler
import com.moode.android.domain.model.ConnectionState
import com.moode.android.domain.model.VolumeDirection
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Routes the hardware volume keys to the Moode server while the app is in the background
 * or the screen is off.
 *
 * It holds a "remote playback" [MediaSession]: while the session is active, Android sends the
 * volume keys to its [VolumeProvider]. The session is deactivated, which gives the keys back to
 * Android, while another app is in the foreground or the server is unreachable.
 */
@AndroidEntryPoint
class VolumeControlService : Service() {
    companion object {
        private const val TAG = "VolumeControlService"
        private const val CHANNEL_ID = "volume_control"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "com.moode.android.action.STOP_VOLUME_CONTROL"
        private const val MAX_VOLUME = 100
        private const val RECONNECT_MIN_DELAY_MS = 5_000L
        private const val RECONNECT_MAX_DELAY_MS = 60_000L

        /** Must be called while the app is visible (background starts are restricted). */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(
                    context, Intent(context, VolumeControlService::class.java)
                )
            } catch (e: IllegalStateException) {
                Log.e(TAG, "Cannot start the volume service: ${e.message}")
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, VolumeControlService::class.java))
        }
    }

    @Inject
    lateinit var connectionManager: MoodeConnectionManager

    @Inject
    lateinit var foregroundAppMonitor: ForegroundAppMonitor

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val volumeTargets = Channel<Int>(Channel.CONFLATED)
    private val networkChanges = MutableStateFlow(0)

    private val volumeKeyHandler = VolumeKeyHandler(
        scope = scope,
        now = SystemClock::elapsedRealtime,
        onStep = { connectionManager.stepVolume(it) },
        onRamp = { direction, points -> connectionManager.rampVolume(direction, points) }
    )

    private lateinit var session: MediaSession
    private lateinit var volumeProvider: VolumeProvider
    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var wifiLock: WifiManager.WifiLock

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            networkChanges.update { it + 1 }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createLocks()
        createSession()
        foregroundAppMonitor.start(scope)
        connectivityManager().registerDefaultNetworkCallback(networkCallback)
        observeState()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } catch (e: IllegalStateException) {
            // Android 12+ may refuse to bring a restarted service back to the foreground
            Log.e(TAG, "Cannot run in the foreground: ${e.message}")
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    /** Swiping the app away from the recent apps is an explicit way to quit it. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        stopSelf()
    }

    override fun onDestroy() {
        connectivityManager().unregisterNetworkCallback(networkCallback)
        foregroundAppMonitor.stop()
        scope.cancel()
        session.release()
        updateLocks(false)
        super.onDestroy()
    }

    private fun observeState() {
        scope.launch {
            combine(
                connectionManager.connectionStatus,
                foregroundAppMonitor.otherAppInForeground,
                foregroundAppMonitor.screenOn
            ) { status, otherApp, screenOn ->
                val ownsKeys = status == ConnectionState.CONNECTED && !otherApp
                ownsKeys to screenOn
            }.collect { (ownsKeys, screenOn) ->
                if (session.isActive != ownsKeys) {
                    Log.i(TAG, if (ownsKeys) "Taking the volume keys" else "Releasing the volume keys")
                    session.isActive = ownsKeys
                    if (!ownsKeys) volumeKeyHandler.cancel()
                }
                // With the screen off, the CPU and Wi-Fi must stay up to react to a key press
                updateLocks(ownsKeys && !screenOn)
            }
        }
        scope.launch {
            var handledNetworkChange = 0
            combine(connectionManager.connectionStatus, networkChanges, ::Pair)
                .collectLatest { (status, networkChange) ->
                    // A new network is tried at once and restarts the retry delays
                    if (networkChange != handledNetworkChange) {
                        handledNetworkChange = networkChange
                        connectionManager.reconnect()
                    }
                    if (status == ConnectionState.DISCONNECTED) reconnectUntilCancelled()
                }
        }
        scope.launch {
            connectionManager.volume.filterNotNull().collect(::onServerVolume)
        }
        scope.launch {
            for (level in volumeTargets) connectionManager.setVolume(level)
        }
    }

    /** Cancelled by the collector as soon as the status or the network changes. */
    private suspend fun reconnectUntilCancelled() {
        var retryDelay = RECONNECT_MIN_DELAY_MS
        while (true) {
            delay(retryDelay)
            connectionManager.reconnect()
            retryDelay = (retryDelay * 2).coerceAtMost(RECONNECT_MAX_DELAY_MS)
        }
    }

    private fun createSession() {
        session = MediaSession(this, TAG)
        // Volume events are only delivered to sessions that have a callback
        session.setCallback(object : MediaSession.Callback() {})
        session.setPlaybackState(
            PlaybackState.Builder()
                .setState(PlaybackState.STATE_PLAYING, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build()
        )
        // Relative until the server has reported its volume (old Moode versions never do)
        useVolumeProvider(VolumeProvider.VOLUME_CONTROL_RELATIVE, MAX_VOLUME / 2)
    }

    private fun onServerVolume(volume: Int) {
        if (volumeProvider.volumeControl == VolumeProvider.VOLUME_CONTROL_ABSOLUTE) {
            volumeProvider.currentVolume = volume
        } else {
            useVolumeProvider(VolumeProvider.VOLUME_CONTROL_ABSOLUTE, volume)
        }
    }

    private fun useVolumeProvider(controlType: Int, volume: Int) {
        volumeProvider = object : VolumeProvider(controlType, MAX_VOLUME, volume) {
            override fun onAdjustVolume(direction: Int) = adjustVolume(direction)

            override fun onSetVolumeTo(volume: Int) {
                currentVolume = volume
                volumeTargets.trySend(volume)
            }
        }
        session.setPlaybackToRemote(volumeProvider)
    }

    private fun adjustVolume(direction: Int) {
        val volumeDirection = when (direction) {
            AudioManager.ADJUST_RAISE -> VolumeDirection.UP
            AudioManager.ADJUST_LOWER -> VolumeDirection.DOWN
            // Sent when the key is released
            AudioManager.ADJUST_SAME -> return volumeKeyHandler.onReleased()
            // Mute actions
            else -> return
        }
        // The other app may have been opened since the last poll
        if (foregroundAppMonitor.refresh()) {
            volumeKeyHandler.cancel()
            val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager.adjustStreamVolume(
                AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI
            )
            return
        }
        volumeKeyHandler.onPressed(volumeDirection)
    }

    @Suppress("DEPRECATION") // The low-latency replacement only works with the screen on
    private fun createLocks() {
        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Moodroid:volume")
        wakeLock.setReferenceCounted(false)
        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        wifiLock = wifiManager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "Moodroid:volume")
        wifiLock.setReferenceCounted(false)
    }

    private fun updateLocks(hold: Boolean) {
        if (hold) {
            if (!wakeLock.isHeld) wakeLock.acquire()
            if (!wifiLock.isHeld) wifiLock.acquire()
        } else {
            if (wakeLock.isHeld) wakeLock.release()
            if (wifiLock.isHeld) wifiLock.release()
        }
    }

    private fun connectivityManager() =
        getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private fun buildNotification() = NotificationCompat.Builder(this, CHANNEL_ID)
        .also { createNotificationChannel() }
        .setSmallIcon(R.drawable.ic_volume)
        .setContentTitle(getString(R.string.background_volume_title))
        .setContentText(getString(R.string.background_volume_notification_text))
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                0,
                // Same intent as the launcher, so that the existing task is brought back
                Intent(this, MainActivity::class.java)
                    .setAction(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE
            )
        )
        .addAction(
            0,
            getString(R.string.background_volume_stop),
            PendingIntent.getService(
                this,
                0,
                Intent(this, VolumeControlService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE
            )
        )
        .setOngoing(true)
        .setShowWhen(false)
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .build()

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.background_volume_title),
            NotificationManager.IMPORTANCE_LOW
        )
        channel.setShowBadge(false)
        (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
            .createNotificationChannel(channel)
    }
}
