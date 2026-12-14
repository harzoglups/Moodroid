package com.moode.android.data

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private val VOLUME_REGEX = Regex("\"volume\"\\s*:\\s*\"?(\\d+)\"?")

/**
 * Builds a Moode command URL: `<base>/command/?cmd=<command>`.
 * Returns null if [baseUrl] is not a valid http(s) URL.
 */
internal fun buildCommandUrl(baseUrl: String, command: String): String? =
    baseUrl.toHttpUrlOrNull()
        ?.newBuilder()
        ?.addPathSegments("command/")
        ?.addQueryParameter("cmd", command)
        ?.build()
        ?.toString()

/**
 * Parses the `get_volume` response, e.g. `{"volume":"44","muted":"no"}`.
 * Returns null if the server does not support the command.
 */
internal fun parseVolume(body: String): Int? =
    VOLUME_REGEX.find(body)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..100 }
