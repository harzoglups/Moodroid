package com.moode.android

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.moode.android.domain.model.ConnectionState
import com.moode.android.domain.model.VolumeDirection
import com.moode.android.service.VolumeControlService
import com.moode.android.ui.MainScreen
import com.moode.android.ui.SplashScreen
import com.moode.android.ui.theme.MoodeAndroidTheme
import com.moode.android.viewmodel.SettingsViewModel
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

/**
 * Main Activity of the application
 * Refactored following Clean Architecture principles
 */
@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    companion object {
        const val TAG = "MainActivity"
    }

    private val settingsViewModel: SettingsViewModel by viewModels()

    // The volume service works without it: only its notification stays hidden
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    private var notificationPermissionRequested = false

    // True between a volume key press handled here and its release
    private var volumeKeyCaptured = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        observeBackgroundVolumeSetting()

        setContent {
            MoodeAndroidTheme {
                var showSplash by rememberSaveable { mutableStateOf(true) }
                
                if (showSplash) {
                    SplashScreen(
                        onSplashFinished = { showSplash = false }
                    )
                } else {
                    val settings by settingsViewModel.settings.collectAsStateWithLifecycle()
                    val resolvedUrl by settingsViewModel.resolvedUrl.collectAsStateWithLifecycle()
                    val error by settingsViewModel.error.collectAsStateWithLifecycle()
                    
                    // Test connection when resolved URL changes
                    LaunchedEffect(resolvedUrl) {
                        resolvedUrl?.let { url ->
                            if (url.isNotEmpty()) {
                                Log.i(TAG, "Resolved URL changed to: $url")
                                settingsViewModel.testConnection(url)
                            }
                        }
                    }
                    
                    // Show error toast when error occurs
                    LaunchedEffect(error) {
                        error?.let { errorMessage ->
                            Toast.makeText(
                                this@MainActivity,
                                errorMessage,
                                Toast.LENGTH_SHORT
                            ).show()
                            settingsViewModel.clearError()
                        }
                    }
                    
                    MainScreen(settingsViewModel = settingsViewModel)
                }
            }
        }
    }

    /** Runs the volume service according to the setting, each time the app becomes visible. */
    private fun observeBackgroundVolumeSetting() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                settingsViewModel.backgroundVolumeEnabled.collect { enabled ->
                    if (enabled) {
                        requestNotificationPermission()
                        VolumeControlService.start(this@MainActivity)
                    } else {
                        VolumeControlService.stop(this@MainActivity)
                    }
                }
            }
        }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || notificationPermissionRequested) {
            return
        }
        notificationPermissionRequested = true
        val permission = Manifest.permission.POST_NOTIFICATIONS
        if (ContextCompat.checkSelfPermission(this, permission) != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(permission)
        }
    }

    override fun onResume() {
        super.onResume()
        // Test connection with resolved URL when returning to the main screen
        val resolvedUrl = settingsViewModel.resolvedUrl.value
        if (resolvedUrl != null && resolvedUrl.isNotEmpty()) {
            Log.i(TAG, "onResume: testing connection for resolved URL: $resolvedUrl")
            settingsViewModel.testConnection(resolvedUrl)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        val direction = when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> VolumeDirection.DOWN
            KeyEvent.KEYCODE_VOLUME_UP -> VolumeDirection.UP
            else -> return super.onKeyDown(keyCode, event)
        }

        // Server unreachable: let Android handle the keys (phone volume) instead of swallowing them
        if (settingsViewModel.connectionStatus.value == ConnectionState.DISCONNECTED) {
            return super.onKeyDown(keyCode, event)
        }

        settingsViewModel.onVolumeKeyPressed(direction)
        volumeKeyCaptured = true
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        val isVolumeKey = keyCode == KeyEvent.KEYCODE_VOLUME_DOWN ||
            keyCode == KeyEvent.KEYCODE_VOLUME_UP
        if (!isVolumeKey || !volumeKeyCaptured) return super.onKeyUp(keyCode, event)

        volumeKeyCaptured = false
        settingsViewModel.onVolumeKeyReleased()
        return true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) {
            volumeKeyCaptured = false
            settingsViewModel.cancelVolumeKey()
        }
    }
}
