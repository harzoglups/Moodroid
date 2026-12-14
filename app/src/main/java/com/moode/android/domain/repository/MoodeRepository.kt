package com.moode.android.domain.repository

import com.moode.android.domain.model.Result
import com.moode.android.domain.model.VolumeDirection

/**
 * Repository interface for Moode server network operations
 */
interface MoodeRepository {
    suspend fun testConnection(url: String): Result<Unit>
    suspend fun sendVolumeCommand(url: String, direction: VolumeDirection, step: Int): Result<Unit>
    suspend fun setVolume(url: String, level: Int): Result<Unit>
    /** Current volume (0-100), or an error if the server does not report it. */
    suspend fun getVolume(url: String): Result<Int>
    suspend fun resolveUrl(url: String): String
}
