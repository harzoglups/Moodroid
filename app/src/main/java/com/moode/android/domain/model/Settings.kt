package com.moode.android.domain.model

/**
 * Domain model representing user settings
 */
data class Settings(
    val url: String,
    val volumeStep: Int,
    /** Keep handling the hardware volume keys when the app is in the background. */
    val backgroundVolumeEnabled: Boolean = true
)
