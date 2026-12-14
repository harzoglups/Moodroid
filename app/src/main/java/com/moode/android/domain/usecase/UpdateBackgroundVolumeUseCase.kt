package com.moode.android.domain.usecase

import com.moode.android.domain.repository.SettingsRepository
import javax.inject.Inject

/**
 * Use case for enabling or disabling volume key handling in the background
 */
class UpdateBackgroundVolumeUseCase @Inject constructor(
    private val settingsRepository: SettingsRepository
) {
    suspend operator fun invoke(enabled: Boolean) {
        settingsRepository.setBackgroundVolumeEnabled(enabled)
    }
}
