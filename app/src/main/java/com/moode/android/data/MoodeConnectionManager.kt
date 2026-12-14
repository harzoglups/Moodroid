package com.moode.android.data

import android.os.SystemClock
import android.util.Log
import com.moode.android.di.ApplicationScope
import com.moode.android.domain.model.ConnectionState
import com.moode.android.domain.model.Result
import com.moode.android.domain.model.Settings
import com.moode.android.domain.model.VolumeDirection
import com.moode.android.domain.repository.MoodeRepository
import com.moode.android.domain.repository.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Single source of truth for the connection to the Moode server.
 *
 * Shared by the UI and the background volume service, which outlives the activity.
 * Must be used from the main thread.
 */
@Singleton
class MoodeConnectionManager @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val moodeRepository: MoodeRepository,
    @ApplicationScope private val scope: CoroutineScope
) {
    companion object {
        private const val TAG = "MoodeConnectionManager"
        private const val VOLUME_REPEAT_INTERVAL_MS = 200L
        private const val VOLUME_READ_BACK_DELAY_MS = 300L
    }

    /** Stored settings, null until they have been read from disk. */
    val settings: StateFlow<Settings?> = settingsRepository.getSettings()
        .stateIn(scope, SharingStarted.Eagerly, null)

    // Resolved URL (mDNS .local hostnames converted to IPs)
    private val _resolvedUrl = MutableStateFlow<String?>(null)
    val resolvedUrl: StateFlow<String?> = _resolvedUrl.asStateFlow()

    private val _connectionStatus = MutableStateFlow(ConnectionState.UNKNOWN)
    val connectionStatus: StateFlow<ConnectionState> = _connectionStatus.asStateFlow()

    /** Last known server volume (0-100), null if the server does not report it. */
    private val _volume = MutableStateFlow<Int?>(null)
    val volume: StateFlow<Int?> = _volume.asStateFlow()

    private var lastVolumeCommandAt = 0L
    private var volumeReadBackJob: Job? = null

    // NsdManager rejects concurrent resolutions on older Android versions
    private val resolveMutex = Mutex()

    init {
        scope.launch {
            settings.filterNotNull().map { it.url }.distinctUntilChanged().collectLatest { url ->
                if (url.isEmpty()) return@collectLatest
                val resolved = resolveMutex.withLock { moodeRepository.resolveUrl(url) }
                Log.i(TAG, "Settings URL resolved to: $resolved")
                _resolvedUrl.value = resolved
                testConnection(resolved)
            }
        }
    }

    suspend fun testConnection(url: String): Result<Unit> {
        val result = moodeRepository.testConnection(url)
        updateStatus(result)
        if (result is Result.Success) readBackVolume()
        return result
    }

    /** Resolves the server address again (it may have changed) and tests the connection. */
    suspend fun reconnect() {
        val url = settings.value?.url?.takeIf { it.isNotEmpty() } ?: return
        val resolved = resolveMutex.withLock { moodeRepository.resolveUrl(url) }
        // An unchanged URL means "not mDNS" or "resolution failed": keep a previously found address
        if (resolved != url || _resolvedUrl.value == null) {
            _resolvedUrl.value = resolved
        }
        testConnection(targetUrl() ?: return)
    }

    /**
     * Sends a relative volume command to the server.
     * @param isRepeat true when the key may be held down; such calls are throttled
     * @return null if nothing was sent
     */
    suspend fun sendVolumeCommand(
        direction: VolumeDirection,
        isRepeat: Boolean = false
    ): Result<Unit>? {
        val url = targetUrl() ?: return null
        val step = settings.value?.volumeStep ?: return null

        val now = SystemClock.elapsedRealtime()
        if (isRepeat && now - lastVolumeCommandAt < VOLUME_REPEAT_INTERVAL_MS) return null
        lastVolumeCommandAt = now

        val result = moodeRepository.sendVolumeCommand(url, direction, step)
        updateStatus(result)
        if (result is Result.Success) {
            val delta = if (direction == VolumeDirection.UP) step else -step
            _volume.value = _volume.value?.let { (it + delta).coerceIn(0, 100) }
            readBackVolume()
        }
        return result
    }

    /** Sets an absolute volume level (0-100). */
    suspend fun setVolume(level: Int) {
        val url = targetUrl() ?: return
        val result = moodeRepository.setVolume(url, level)
        updateStatus(result)
        if (result is Result.Success) {
            _volume.value = level
            readBackVolume()
        }
    }

    /** Reads the actual volume once a burst of commands has settled. */
    private fun readBackVolume() {
        volumeReadBackJob?.cancel()
        volumeReadBackJob = scope.launch {
            delay(VOLUME_READ_BACK_DELAY_MS)
            val url = targetUrl() ?: return@launch
            val result = moodeRepository.getVolume(url)
            if (result is Result.Success) _volume.value = result.data
        }
    }

    // Prefer the mDNS-resolved URL: the system DNS often cannot resolve .local hostnames
    private fun targetUrl(): String? =
        _resolvedUrl.value?.takeIf { it.isNotEmpty() }
            ?: settings.value?.url?.takeIf { it.isNotEmpty() }

    private fun updateStatus(result: Result<*>) {
        _connectionStatus.value = if (result is Result.Success) {
            ConnectionState.CONNECTED
        } else {
            ConnectionState.DISCONNECTED
        }
    }
}
