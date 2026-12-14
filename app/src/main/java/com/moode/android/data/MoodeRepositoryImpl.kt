package com.moode.android.data

import com.moode.android.data.source.remote.MoodeRemoteDataSource
import com.moode.android.domain.model.Result
import com.moode.android.domain.model.VolumeDirection
import com.moode.android.domain.repository.MoodeRepository
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Implementation of MoodeRepository
 */
@Singleton
class MoodeRepositoryImpl @Inject constructor(
    private val moodeRemoteDataSource: MoodeRemoteDataSource
) : MoodeRepository {
    
    override suspend fun testConnection(url: String): Result<Unit> {
        return moodeRemoteDataSource.testConnection(url)
    }
    
    override suspend fun sendVolumeCommand(
        url: String,
        direction: VolumeDirection,
        step: Int
    ): Result<Unit> {
        val token = when (direction) {
            VolumeDirection.UP -> "up"
            VolumeDirection.DOWN -> "dn"
        }
        return sendCommand(url, "set_volume -$token $step") { Result.Success(Unit) }
    }
    
    override suspend fun setVolume(url: String, level: Int): Result<Unit> {
        return sendCommand(url, "set_volume $level") { Result.Success(Unit) }
    }
    
    override suspend fun getVolume(url: String): Result<Int> {
        return sendCommand(url, "get_volume") { body ->
            parseVolume(body)?.let { Result.Success(it) }
                ?: Result.Error(IOException("Unexpected get_volume response"))
        }
    }
    
    override suspend fun resolveUrl(url: String): String {
        return moodeRemoteDataSource.resolveUrl(url)
    }
    
    private suspend fun <T> sendCommand(
        url: String,
        command: String,
        onSuccess: (String) -> Result<T>
    ): Result<T> {
        val commandUrl = buildCommandUrl(url, command)
            ?: return Result.Error(IllegalArgumentException("Invalid server URL: $url"))
        return when (val result = moodeRemoteDataSource.sendCommand(commandUrl)) {
            is Result.Success -> onSuccess(result.data)
            is Result.Error -> result
            is Result.Loading -> result
        }
    }
}
