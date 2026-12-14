package com.moode.android.viewmodel

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.moode.android.data.MoodeConnectionManager
import com.moode.android.domain.VolumeKeyHandler
import com.moode.android.domain.model.ConnectionState
import com.moode.android.domain.model.Result
import com.moode.android.domain.model.Settings
import com.moode.android.domain.model.VolumeDirection
import com.moode.android.domain.usecase.AddUrlToHistoryUseCase
import com.moode.android.domain.usecase.ClearUrlHistoryUseCase
import com.moode.android.domain.usecase.GetSettingsUseCase
import com.moode.android.domain.usecase.GetUrlHistoryUseCase
import com.moode.android.domain.usecase.UpdateBackgroundVolumeUseCase
import com.moode.android.domain.usecase.UpdateUrlUseCase
import com.moode.android.domain.usecase.UpdateVolumeStepUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * ViewModel for managing settings and Moode server interactions
 * Following Clean Architecture principles with use cases
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val getSettingsUseCase: GetSettingsUseCase,
    private val updateUrlUseCase: UpdateUrlUseCase,
    private val updateVolumeStepUseCase: UpdateVolumeStepUseCase,
    private val getUrlHistoryUseCase: GetUrlHistoryUseCase,
    private val addUrlToHistoryUseCase: AddUrlToHistoryUseCase,
    private val clearUrlHistoryUseCase: ClearUrlHistoryUseCase,
    private val updateBackgroundVolumeUseCase: UpdateBackgroundVolumeUseCase,
    private val connectionManager: MoodeConnectionManager
) : ViewModel() {
    
    companion object {
        private const val TAG = "SettingsViewModel"
    }

    // Settings state
    val settings: StateFlow<Settings> = getSettingsUseCase()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = Settings(url = "", volumeStep = 10)
        )
    
    /** Emits the stored value only, never a default, so that it can drive the service. */
    val backgroundVolumeEnabled: Flow<Boolean> = connectionManager.settings
        .filterNotNull()
        .map { it.backgroundVolumeEnabled }
        .distinctUntilChanged()
    
    // Resolved URL state (mDNS .local hostnames converted to IPs)
    val resolvedUrl: StateFlow<String?> = connectionManager.resolvedUrl
    
    // URL history state
    val urlHistory: StateFlow<List<String>> = getUrlHistoryUseCase()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )
    
    // Connection status state
    val connectionStatus: StateFlow<ConnectionState> = connectionManager.connectionStatus
    
    // Error state
    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()
    
    fun setUrl(url: String) {
        viewModelScope.launch {
            updateUrlUseCase(url)
        }
    }
    
    fun addUrlToHistory(url: String) {
        viewModelScope.launch {
            addUrlToHistoryUseCase(url)
        }
    }
    
    fun setVolumeStep(volumeStep: Int) {
        viewModelScope.launch {
            updateVolumeStepUseCase(volumeStep)
        }
    }
    
    fun setBackgroundVolumeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            updateBackgroundVolumeUseCase(enabled)
        }
    }
    
    fun clearUrlHistory() {
        viewModelScope.launch {
            clearUrlHistoryUseCase()
        }
    }
    
    fun testConnection(url: String) {
        if (url.isEmpty()) {
            Log.w(TAG, "testConnection called with empty URL")
            return
        }
        
        viewModelScope.launch {
            reportError(connectionManager.testConnection(url))
        }
    }
    
    private val volumeKeyHandler = VolumeKeyHandler(
        scope = viewModelScope,
        now = SystemClock::elapsedRealtime,
        onStep = { connectionManager.stepVolume(it, ::reportVolumeError) },
        onRamp = { direction, points ->
            connectionManager.rampVolume(direction, points, ::reportVolumeError)
        }
    )
    
    fun onVolumeKeyPressed(direction: VolumeDirection) = volumeKeyHandler.onPressed(direction)
    
    fun onVolumeKeyReleased() = volumeKeyHandler.onReleased()
    
    /** To be called when the key events go elsewhere, as the release will not be received. */
    fun cancelVolumeKey() = volumeKeyHandler.cancel()
    
    private fun reportVolumeError(exception: Exception) {
        volumeKeyHandler.cancel()
        _error.value = exception.message
    }
    
    private fun reportError(result: Result<Unit>) {
        _error.value = (result as? Result.Error)?.exception?.message
    }
    
    fun clearError() {
        _error.value = null
    }
}
